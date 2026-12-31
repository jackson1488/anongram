package com.anongram.app.features.chats.group.crypto

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.anongram.app.core.crypto.NativeCryptoBridge
import com.anongram.app.core.db.AnonGramGroupsDb
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.core.SecureKvDao
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.chats.group.data.GroupRemoteApi
import com.anongram.app.features.chats.group.data.DbGroupRepository
import com.anongram.app.features.chats.group.domain.GroupDetailsUi
import com.anongram.app.features.chats.group.domain.GroupMemberRole
import com.anongram.app.features.transfer.MultiDeviceChatSyncManager
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal object GroupRosterTrust {
    private val accountPattern = Regex("[0-9a-f]{64}")
    private val devicePattern = Regex("[0-9a-f]{32}")
    private val _revision = MutableStateFlow(0L)
    val revision = _revision.asStateFlow()

    data class Head(val ownerId: String, val epoch: Int, val digest: String, val rawBody: String?) {
        val body: JSONObject? get() = rawBody?.let(::JSONObject)
    }

    data class Review internal constructor(val body: JSONObject, val encoded: String, val digest: String)

    data class VerifiedRoster(val epoch: Int, val digest: String, val body: JSONObject) {
        fun memberIds(): List<String> {
            val members = body.getJSONArray("members")
            return (0 until members.length()).map { members.getJSONObject(it).getString("publicId") }
        }
        fun devices(publicId: String): JSONArray? {
            val members = body.getJSONArray("members")
            return (0 until members.length()).asSequence().map(members::getJSONObject)
                .firstOrNull { it.getString("publicId") == publicId }?.getJSONArray("devices")
        }

        fun key(publicId: String, deviceId: String): String? {
            val devices = devices(publicId) ?: return null
            return (0 until devices.length()).asSequence().map(devices::getJSONObject)
                .firstOrNull { it.getString("deviceId") == deviceId }?.getString("key")
        }
    }

    fun deviceTranscript(group: String, account: String, device: String, roster: VerifiedRoster, level: String, ct: String): ByteArray =
        "ANONGRAM_GROUP_DEVICE_V1|$group|$account|$device|${roster.epoch}|${roster.digest}|$level|$ct".toByteArray(Charsets.UTF_8)

    fun head(groupId: String): Head? = AnonGramGroupsDb.getDbOrNull()?.let { readHead(it, groupId) }

    private fun readHead(db: androidx.sqlite.db.SupportSQLiteDatabase, groupId: String): Head? = db.query(
        "SELECT owner_id, checkpoint_epoch, checkpoint_digest, checkpoint_json FROM group_roster_trust WHERE group_id = ?",
        arrayOf(groupId)
    ).use { row ->
        if (!row.moveToFirst()) return@use null
        Head(row.getString(0), row.getInt(1), row.getString(2), row.getString(3).takeIf(String::isNotBlank))
    }

    private fun digest(bytes: ByteArray): String = KeyGenerator.bytesToHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun grants(role: String, rights: JSONObject?, canInvite: Boolean): Int = when (role) {
        "OWNER" -> 0
        "ADMIN" -> listOf("addMembers", "removeMembers", "manageGroupBans", "appointGroupAdmins")
            .foldIndexed(0) { bit, mask, name -> if (rights?.optBoolean(name) == true) mask or (1 shl bit) else mask }
        else -> if (canInvite) 1 else 0
    }

    private data class PassportDevices(val devices: JSONArray, val version: Long)

    private suspend fun devicesFor(context: Context, account: String, policy: String): PassportDevices? {
        val keys = MultiDeviceChatSyncManager.verifiedDeviceKeys(context, account) ?: return null
        val masterKey = keys.optString("_master").lowercase()
        val devices = JSONArray()
        for (deviceId in keys.keys().asSequence().filter(devicePattern::matches).sorted()) {
            val key = keys.getString(deviceId).lowercase()
            if (!accountPattern.matches(key)) return null
            val master = key == masterKey
            if (policy == "MASTER_ONLY" && !master) continue
            devices.put(JSONObject().put("deviceId", deviceId).put("key", key).put("master", master))
        }
        return PassportDevices(devices, keys.getLong("_version"))
    }

    private suspend fun transition(context: Context, groupId: String, change: suspend (JSONObject) -> Unit): JSONObject? {
        val previous = head(groupId) ?: return null
        val raw = previous.rawBody ?: return null
        val vault = KeystoreVault(context)
        val publicId = vault.loadIdentity()?.publicId ?: return null
        val deviceId = vault.loadDeviceIdHex()?.lowercase() ?: return null
        val body = JSONObject(raw)
        change(body)
        if (body.toString() == JSONObject(raw).toString()) return null
        check(previous.epoch < Int.MAX_VALUE)
        body.put("previousDigest", previous.digest).put("epoch", previous.epoch + 1)
        val encoded = Base64.getEncoder().encodeToString(body.toString().toByteArray(Charsets.UTF_8))
        val message = "ANONGRAM_GROUP_TRANSITION_V1|$groupId|$publicId|$deviceId|$encoded"
        val seed = MultiDeviceChatSyncManager.loadMyEd25519Seed(context) ?: error("group_roster_device_missing")
        val sig = try { NativeCryptoBridge.signGroupDevice(seed, message.toByteArray(Charsets.UTF_8)) } finally { seed.fill(0) }
            ?: error("group_roster_sign_failed")
        val proof = JSONObject().put("actorId", publicId).put("deviceId", deviceId).put("body", encoded)
            .put("signature", Base64.getEncoder().encodeToString(sig))
        check(NativeCryptoBridge.verifyGroupTransition(raw.toByteArray(Charsets.UTF_8), proof.toString().toByteArray(Charsets.UTF_8)) != null) {
            "group_roster_change_not_authorized"
        }
        return proof
    }

    suspend fun memberTransition(context: Context, groupId: String, action: String, id: String,
                                 role: String? = null, adminRights: String? = null,
                                 restrictedRights: String? = null): JSONObject? = transition(context, groupId) { body ->
        val target = id.trim().lowercase().removePrefix("dm_").removePrefix("p2p_")
        val array = body.getJSONArray("members")
        val members = (0 until array.length()).map(array::getJSONObject).associateBy { it.getString("publicId") }.toMutableMap()
        val member = members[target]
        val liveGroup = DbGroupRepository.groupsFlow.value[groupId]
        val customInvite = liveGroup?.members?.firstOrNull { it.id == target }?.customPermissions?.addMembers
        val defaultInvite = liveGroup?.permissions?.addMembers ?: true
        when (action) {
            "leave", "remove", "ban" -> members.remove(target)
            "add", "unban" -> if (member == null) {
                val devices = devicesFor(context, target, body.getString("deliveryDevices")) ?: error("group_roster_passport_missing")
                members[target] = JSONObject().put("publicId", target).put("role", "MEMBER")
                    .put("grants", grants("MEMBER", null, customInvite ?: defaultInvite)).put("devices", devices.devices)
                    .put("passportVersion", devices.version)
            }
            "promote", "demote", "update", "restrict" -> if (member != null && (role != null ||
                action == "promote" || action == "demote" || adminRights != null || restrictedRights != null)) {
                val previousRole = member.getString("role")
                val nextRole = role ?: when (action) { "promote" -> "ADMIN"; "demote" -> "MEMBER"; else -> previousRole }
                val invites = restrictedRights?.let { JSONObject(it).optBoolean("addMembers", defaultInvite) } ?: customInvite ?: defaultInvite
                val mask = if (nextRole == "ADMIN" && previousRole == nextRole && adminRights == null) member.optInt("grants")
                    else grants(nextRole, adminRights?.let(::JSONObject), invites)
                member.put("role", nextRole).put("grants", mask)
            }
            "transfer" -> if (member != null && target != body.getString("ownerId")) {
                val owner = members.getValue(body.getString("ownerId"))
                owner.put("role", "ADMIN").put("grants", 0)
                member.put("role", "OWNER").put("grants", 0)
                body.put("ownerId", target)
            }
        }
        body.put("members", JSONArray(members.toSortedMap().values.toList()))
    }

    suspend fun settingsTransition(context: Context, groupId: String, mode: String?, policy: String?, permissions: String?): JSONObject? =
        transition(context, groupId) { body ->
            val oldPolicy = body.getString("deliveryDevices")
            val members = body.getJSONArray("members")
            for (index in 0 until members.length()) {
                val member = members.getJSONObject(index)
                val id = member.getString("publicId")
                if (policy != null && policy != oldPolicy) {
                    val devices = devicesFor(context, id, policy) ?: error("group_roster_passport_missing")
                    member.put("devices", devices.devices)
                }
                if (permissions != null && member.getString("role") == "MEMBER") {
                    val custom = DbGroupRepository.groupsFlow.value[groupId]?.members?.firstOrNull { it.id == id }?.customPermissions
                    val allowed = custom?.addMembers ?: JSONObject(permissions).optBoolean("addMembers", true)
                    member.put("grants", grants("MEMBER", null, allowed))
                }
            }
            mode?.let { body.put("encryptionMode", it) }
            policy?.let { body.put("deliveryDevices", it) }
        }

    private const val ENTRY_CODE_PREFIX = "group_entry_code."

    private fun codeKey(groupId: String): String? {
        val context = AnonGramEncryptedDb.getAppContextOrNull() ?: return null
        val device = KeystoreVault(context).loadDeviceIdHex().trim().lowercase().takeIf(devicePattern::matches) ?: return null
        return "$ENTRY_CODE_PREFIX$device.$groupId"
    }

    fun requiresCode(group: GroupDetailsUi): Boolean {
        val codeEpoch = head(group.groupId)?.body?.optInt("codeEpoch") ?: return false
        val verifiedEpoch = codeKey(group.groupId)?.let(SecureKvDao::get)?.toIntOrNull()
        return codeEpoch > 0 && verifiedEpoch != codeEpoch
    }

    fun current(group: GroupDetailsUi): VerifiedRoster? =
        verified(group)?.takeUnless { requiresCode(group) }

    fun verified(group: GroupDetailsUi): VerifiedRoster? {
        val head = head(group.groupId) ?: return null
        val body = head.body ?: return null
        if (head.epoch != group.epoch || body.getString("deliveryDevices") != group.deliveryDevices ||
            body.getString("encryptionMode") != group.encryptionMode || group.viewerBanned
        ) return null
        return VerifiedRoster(head.epoch, head.digest, body)
    }

    fun forDelivery(group: GroupDetailsUi, epoch: Int, account: String, device: String): VerifiedRoster? = runCatching {
        val current = current(group) ?: return null
        val key = current.key(account, device) ?: return null
        if (epoch == current.epoch) return current
        if (epoch >= current.epoch) return null
        val db = AnonGramGroupsDb.getDbOrNull() ?: return null
        db.query("""SELECT epoch, digest, body_json FROM group_verified_epochs
                WHERE group_id = ? AND epoch BETWEEN ? AND ? ORDER BY epoch""".trimIndent(),
            arrayOf(group.groupId, epoch.toString(), current.epoch.toString())
        ).use { rows ->
            var old: VerifiedRoster? = null
            var previousDigest: String? = null
            var previousEpoch = 0
            while (rows.moveToNext()) {
                val record = VerifiedRoster(rows.getInt(0), rows.getString(1), JSONObject(rows.getString(2)))
                if (record.key(account, device) != key) return null
                if (old == null) {
                    if (record.epoch != epoch) return null
                    old = record
                } else if (record.epoch != previousEpoch + 1 || record.body.getString("previousDigest") != previousDigest) return null
                previousDigest = record.digest
                previousEpoch = record.epoch
            }
            old?.takeIf { previousDigest == current.digest }
        }
    }.getOrNull()

    suspend fun prepare(context: Context, group: GroupDetailsUi, policy: String,
                        requireEntryCode: Boolean? = null): Review? {
        val vault = KeystoreVault(context)
        val owner = vault.loadIdentity()?.publicId ?: return null
        if (!vault.isMasterDevice() || !accountPattern.matches(owner) || group.epoch !in 1 until Int.MAX_VALUE) return null
        if (group.members.count { it.role == GroupMemberRole.OWNER } != 1 ||
            group.members.none { it.id == owner && it.role == GroupMemberRole.OWNER } ||
            policy !in setOf("MASTER_ONLY", "ALL")
        ) return null
        val previous = head(group.groupId)
        if (previous != null && previous.ownerId != owner) return null

        val members = JSONArray()
        for (member in group.members.sortedBy { it.id }) {
            if (!accountPattern.matches(member.id)) return null
            val devices = devicesFor(context, member.id, policy) ?: return null
            val admin = member.adminPermissions?.let { JSONObject(GroupRemoteApi.encodeAdminPermissions(it)) }
            val mask = grants(member.role.name, admin, member.customPermissions?.addMembers ?: group.permissions.addMembers)
            members.put(JSONObject().put("publicId", member.id).put("role", member.role.name).put("grants", mask)
                .put("devices", devices.devices).put("passportVersion", devices.version))
        }
        val nextEpoch = if (previous != null && previous.epoch in 1 until group.epoch) group.epoch else group.epoch + 1
        val body = JSONObject()
            .put("groupId", group.groupId).put("ownerId", owner).put("epoch", nextEpoch)
            .put("previousDigest", previous?.digest.orEmpty()).put("deliveryDevices", policy)
            .put("encryptionMode", group.encryptionMode).put("members", members)
        val previousCode = previous?.body?.optInt("codeEpoch") ?: 0
        val codeEpoch = when (requireEntryCode) {
            true -> previousCode.takeIf { it > 0 } ?: nextEpoch
            false -> 0
            null -> previousCode
        }
        if (codeEpoch > 0) body.put("codeEpoch", codeEpoch)
        val bytes = body.toString().toByteArray(Charsets.UTF_8)
        return Review(body, Base64.getEncoder().encodeToString(bytes), digest(bytes))
    }

    fun sign(context: Context, review: Review): JSONObject? {
        val vault = KeystoreVault(context)
        if (!vault.isMasterDevice()) return null
        val identity = vault.loadIdentity() ?: return null
        val phrase = vault.loadSeedPhrase() ?: return null
        val masterMl = identity.mldsaVkBase64?.takeIf(String::isNotBlank) ?: return null
        val groupId = review.body.getString("groupId")
        val epoch = review.body.getInt("epoch")
        if (review.body.getString("ownerId") != identity.publicId) return null
        val transcript = "ANONGRAM_GROUP_ROSTER_V1|$groupId|${identity.publicId}|$epoch|${review.encoded}"
        val signature = KeyGenerator.signHybridWithSeedPhrase(phrase, transcript.toByteArray(Charsets.UTF_8))
        if (signature.mldsaBase64.isBlank()) return null
        return JSONObject().put("epoch", epoch).put("ed", identity.masterVkHex).put("ml", masterMl)
            .put("sigEd", signature.ed25519Hex).put("sigMl", signature.mldsaBase64).put("ct", review.encoded)
    }

    private fun ownAccountId(context: Context?, group: GroupDetailsUi): String? {
        val id = context?.let { KeystoreVault(it).loadIdentity()?.publicId } ?: return null
        return id.takeIf { candidate ->
            group.members.any { it.id == candidate && it.role == GroupMemberRole.OWNER }
        }
    }

    fun hasTrustAnchor(context: Context?, group: GroupDetailsUi): Boolean =
        head(group.groupId) != null || ownAccountId(context, group) != null ||
            GroupTrustedInvite.anchor(group.groupId) != null

    fun accept(group: GroupDetailsUi, confirmationCode: String? = null): Boolean = runCatching {
        if (group.viewerBanned) return false
        val checkpoint = group.rosterCheckpoint?.let(::JSONObject) ?: return false
        val accountId = ownAccountId(AnonGramEncryptedDb.getAppContextOrNull(), group)
        acceptCheckpoint(group.groupId, checkpoint, group, confirmationCode, accountId,
            GroupTrustedInvite.anchor(group.groupId))
    }.getOrDefault(false)

    fun confirmEntry(group: GroupDetailsUi, code: String): Boolean {
        val snapshot = verified(group)
        if (snapshot != null) {
            if (!snapshot.digest.equals(code.trim(), ignoreCase = true)) return false
        } else if (!accept(group, code)) return false
        val record = verified(group) ?: return false
        rememberVerifiedCode(group.groupId, record.body.optInt("codeEpoch"))
        return true
    }

    fun rememberVerifiedCode(groupId: String, codeEpoch: Int) {
        if (codeEpoch > 0) {
            val key = codeKey(groupId) ?: return
            SecureKvDao.put(key, codeEpoch.toString())
            _revision.update { it + 1 }
        }
    }

    suspend fun catchUp(context: Context, group: GroupDetailsUi): Boolean {
        if (group.viewerBanned || group.rosterCheckpoint == null) return false
        val account = ownAccountId(context, group)
        val anchor = GroupTrustedInvite.anchor(group.groupId)
        var cursor = head(group.groupId)?.epoch ?: anchor?.let { it.epoch - 1 }
            ?: if (account != null) 0 else return false
        val db = AnonGramGroupsDb.getDbOrNull() ?: return false
        // Each page advances the local signed chain before the cursor can move.
        repeat(32) {
            if (cursor >= group.epoch) return verified(group) != null
            val response = GroupRemoteApi.fetchRosterHistory(context, group.groupId, cursor).getOrNull() ?: return false
            if (AnonGramGroupsDb.getDbOrNull() !== db) return false
            val records = response.optJSONArray("records") ?: return false
            for (index in 0 until records.length()) {
                val record = records.optJSONObject(index) ?: return false
                if (AnonGramGroupsDb.getDbOrNull() !== db) return false
                if (!acceptCheckpoint(group.groupId, record, localOwnerId = account, inviteAnchor = anchor)) return false
                if ((readHead(db, group.groupId)?.epoch ?: 0) >= group.epoch) {
                    GroupTrustedInvite.forget(group.groupId)
                    return verified(group) != null
                }
            }
            val next = head(group.groupId)?.epoch ?: return false
            if (next <= cursor) return false
            cursor = next
            if (!response.optBoolean("hasMore")) return verified(group) != null
        }
        return current(group) != null
    }

    private fun acceptCheckpoint(
        groupId: String,
        checkpoint: JSONObject,
        group: GroupDetailsUi? = null,
        confirmationCode: String? = null,
        localOwnerId: String? = null,
        inviteAnchor: GroupTrustedInvite.Anchor? = null
    ): Boolean = runCatching {
        val db = AnonGramGroupsDb.getDbOrNull() ?: return false
        db.beginTransaction()
        var changed = false
        try {
            val previous = readHead(db, groupId)
            val hasCheckpoint = previous?.rawBody != null
            val transition = checkpoint.optJSONObject("transition")
            val passport = checkpoint.optJSONObject("passportTransition")
            val invite = checkpoint.optJSONObject("inviteTransition")
            val bytes = if (transition != null || passport != null || invite != null) {
                val proof = transition ?: passport ?: invite ?: return false
                val encoded = Base64.getDecoder().decode(transition?.getString("body") ?: checkpoint.getString("body"))
                val candidateDigest = digest(encoded)
                if (previous?.digest == candidateDigest ||
                    (!hasCheckpoint && (candidateDigest.equals(confirmationCode?.trim(), ignoreCase = true) ||
                        candidateDigest == inviteAnchor?.digest))
                ) {
                    encoded
                } else {
                    val old = previous?.rawBody ?: return false
                    val previousBytes = old.toByteArray(Charsets.UTF_8)
                    val proofBytes = proof.toString().toByteArray(Charsets.UTF_8)
                    (if (invite != null) NativeCryptoBridge.verifyGroupInvite(previousBytes, proofBytes)
                    else NativeCryptoBridge.verifyGroupTransition(previousBytes, proofBytes, passport != null))
                        ?: return false
                }
            } else {
                val owner = checkpoint.getString("ownerId")
                if (!accountPattern.matches(owner) || (previous != null && previous.ownerId != owner)) return false
                val packet = checkpoint.getJSONObject("proof").toString().toByteArray(Charsets.UTF_8)
                val verified = NativeCryptoBridge.verifiedGroup(owner, groupId, "group_roster_v1", packet) ?: return false
                if (verified.size <= Int.SIZE_BYTES) return false
                val bodyBytes = verified.copyOfRange(Int.SIZE_BYTES, verified.size)
                val metadata = JSONObject(String(bodyBytes, Charsets.UTF_8))
                if (metadata.getString("ownerId") != owner || metadata.getInt("epoch") != ByteBuffer.wrap(verified).int) return false
                bodyBytes
            }
            val hash = digest(bytes)
            val raw = String(bytes, Charsets.UTF_8)
            val body = JSONObject(raw)
            val epoch = body.getInt("epoch")
            val owner = body.getString("ownerId")
            val policy = body.getString("deliveryDevices")
            val mode = body.getString("encryptionMode")
            if (group != null && (epoch != group.epoch || policy != group.deliveryDevices || mode != group.encryptionMode)) return false
            if (epoch <= 0 || body.optInt("codeEpoch") !in 0..epoch || body.getString("groupId") != groupId || policy !in setOf("MASTER_ONLY", "ALL") ||
                mode !in setOf("PAIRWISE", "SENDER_KEYS") || !validMembers(body.getJSONArray("members"), owner)
            ) return false
            if (previous?.rawBody != null) {
                if (epoch < previous.epoch) return false
                if (epoch == previous.epoch) return previous.digest == hash
                if (body.getString("previousDigest") != previous.digest) return false
            } else if (!GroupRosterBootstrap.canAccept(
                    pinnedOwner = previous?.ownerId ?: localOwnerId,
                    checkpointOwner = owner,
                    ownerSigned = transition == null && passport == null && invite == null,
                    parentDigest = body.getString("previousDigest"),
                    digest = hash,
                    confirmationCode = confirmationCode ?: inviteAnchor?.takeIf {
                        it.epoch == epoch && it.owner == owner
                    }?.digest
                )
            ) return false
            val values = ContentValues().apply {
                put("group_id", groupId)
                put("owner_id", owner)
                put("checkpoint_epoch", epoch)
                put("checkpoint_digest", hash)
                put("checkpoint_json", raw)
            }
            if (db.insert("group_roster_trust", SQLiteDatabase.CONFLICT_REPLACE, values) == -1L) return false
            val epochValues = ContentValues().apply {
                put("group_id", groupId)
                put("epoch", epoch)
                put("digest", hash)
                put("body_json", raw)
            }
            if (db.insert("group_verified_epochs", SQLiteDatabase.CONFLICT_ABORT, epochValues) == -1L) return false
            db.setTransactionSuccessful()
            changed = true
            true
        } finally {
            db.endTransaction()
            if (changed) _revision.update { it + 1 }
        }
    }.getOrDefault(false)

    private fun validMembers(members: JSONArray, owner: String): Boolean {
        var last = ""
        var hasOwner = false
        for (index in 0 until members.length()) {
            val member = members.getJSONObject(index)
            val id = member.getString("publicId")
            val role = member.getString("role")
            if (!accountPattern.matches(id) || id <= last || role !in setOf("OWNER", "ADMIN", "MEMBER")) return false
            if ((role == "OWNER") != (id == owner)) return false
            if (id == owner) hasOwner = true
            last = id
            var lastDevice = ""
            val devices = member.getJSONArray("devices")
            for (deviceIndex in 0 until devices.length()) {
                val device = devices.getJSONObject(deviceIndex)
                val deviceId = device.getString("deviceId")
                if (!devicePattern.matches(deviceId) || deviceId <= lastDevice || !accountPattern.matches(device.getString("key"))) return false
                device.getBoolean("master")
                lastDevice = deviceId
            }
        }
        return hasOwner
    }
}
