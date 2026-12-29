package com.anongram.app.features.chats.group.crypto

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.anongram.app.core.crypto.NativeCryptoBridge
import com.anongram.app.core.db.AnonGramGroupsDb
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.chats.group.domain.GroupDetailsUi
import com.anongram.app.features.chats.group.domain.GroupMemberRole
import com.anongram.app.features.transfer.MultiDeviceChatSyncManager
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64

internal object GroupRosterTrust {
    private val accountPattern = Regex("[0-9a-f]{64}")
    private val devicePattern = Regex("[0-9a-f]{32}")

    data class Head(val ownerId: String, val epoch: Int, val digest: String, val body: JSONObject?)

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

    fun head(groupId: String): Head? = AnonGramGroupsDb.getDbOrNull()?.query(
        "SELECT owner_id, checkpoint_epoch, checkpoint_digest, checkpoint_json FROM group_roster_trust WHERE group_id = ?",
        arrayOf(groupId)
    )?.use { row ->
        if (!row.moveToFirst()) return@use null
        Head(row.getString(0), row.getInt(1), row.getString(2), row.getString(3).takeIf(String::isNotBlank)?.let(::JSONObject))
    }

    private fun digest(bytes: ByteArray): String = KeyGenerator.bytesToHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun current(group: GroupDetailsUi): VerifiedRoster? {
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

    suspend fun prepare(context: Context, group: GroupDetailsUi, policy: String): Review? {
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
            val keys = MultiDeviceChatSyncManager.verifiedDeviceKeys(context, member.id) ?: return null
            val masterKey = keys.optString("_master")
            val devices = JSONArray()
            for (deviceId in keys.keys().asSequence().filter(devicePattern::matches).sorted()) {
                val key = keys.getString(deviceId).lowercase()
                if (!accountPattern.matches(key)) return null
                val master = key == masterKey
                if (policy == "MASTER_ONLY" && !master) continue
                devices.put(JSONObject().put("deviceId", deviceId).put("key", key).put("master", master))
            }
            members.put(JSONObject().put("publicId", member.id).put("role", member.role.name).put("devices", devices))
        }
        val nextEpoch = if (previous != null && previous.epoch in 1 until group.epoch) group.epoch else group.epoch + 1
        val body = JSONObject()
            .put("groupId", group.groupId).put("ownerId", owner).put("epoch", nextEpoch)
            .put("previousDigest", previous?.digest.orEmpty()).put("deliveryDevices", policy)
            .put("encryptionMode", group.encryptionMode).put("members", members)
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

    fun accept(group: GroupDetailsUi, confirmationCode: String? = null): Boolean = runCatching {
        val checkpoint = group.rosterCheckpoint?.let(::JSONObject) ?: return false
        val owner = checkpoint.getString("ownerId")
        if (!accountPattern.matches(owner)) return false
        val proof = checkpoint.getJSONObject("proof").toString().toByteArray(Charsets.UTF_8)
        val verified = NativeCryptoBridge.verifiedGroup(owner, group.groupId, "group_roster_v1", proof) ?: return false
        if (verified.size <= Int.SIZE_BYTES) return false
        val epoch = ByteBuffer.wrap(verified).int
        val bytes = verified.copyOfRange(Int.SIZE_BYTES, verified.size)
        val digest = digest(bytes)
        val body = JSONObject(String(bytes, Charsets.UTF_8))
        if (epoch != group.epoch || body.getInt("epoch") != epoch || body.getString("groupId") != group.groupId ||
            body.getString("ownerId") != owner || body.getString("deliveryDevices") != group.deliveryDevices ||
            body.getString("encryptionMode") != group.encryptionMode || !validMembers(body.getJSONArray("members"), owner)
        ) return false
        val db = AnonGramGroupsDb.getDbOrNull() ?: return false
        db.beginTransaction()
        try {
            val previous = head(group.groupId)
            if (previous != null && previous.ownerId != owner) return false
            if (previous == null && !digest.equals(confirmationCode?.trim(), ignoreCase = true)) return false
            if (previous != null && epoch < previous.epoch) return false
            if (previous?.epoch == epoch) return previous.digest == digest
            if (previous != null && body.getString("previousDigest") != previous.digest) return false
            val values = ContentValues().apply {
                put("group_id", group.groupId)
                put("owner_id", owner)
                put("checkpoint_epoch", epoch)
                put("checkpoint_digest", digest)
                put("checkpoint_json", body.toString())
            }
            if (db.insert("group_roster_trust", SQLiteDatabase.CONFLICT_REPLACE, values) == -1L) return false
            val epochValues = ContentValues().apply {
                put("group_id", group.groupId)
                put("epoch", epoch)
                put("digest", digest)
                put("body_json", body.toString())
            }
            if (db.insert("group_verified_epochs", SQLiteDatabase.CONFLICT_ABORT, epochValues) == -1L) return false
            db.setTransactionSuccessful()
            true
        } finally {
            db.endTransaction()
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
