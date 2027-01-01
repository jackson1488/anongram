package com.anongram.app.features.chats.group.data

import android.content.Context
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.chats.group.crypto.GroupRosterTrust
import com.anongram.app.features.chats.group.crypto.GroupTrustedInvite
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.auth.data.remote.ServerConfigStore
import com.anongram.app.features.chats.group.domain.ChatHistoryVisibility
import com.anongram.app.features.chats.group.domain.GroupAppearanceUi
import com.anongram.app.features.chats.group.domain.GroupDetailsUi
import com.anongram.app.features.chats.group.domain.GroupInviteLinkUi
import com.anongram.app.features.chats.group.domain.GroupMemberRole
import com.anongram.app.features.chats.group.domain.GroupMemberUi
import com.anongram.app.features.chats.group.domain.GroupPermissionsUi
import com.anongram.app.features.chats.group.domain.GroupReactionsMode
import com.anongram.app.features.chats.group.domain.GroupType
import com.anongram.app.features.settings.dev.data.DevModeStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.anongram.app.features.chats.group.domain.GroupChatEventCategory
import com.anongram.app.features.chats.group.domain.GroupGreetingUi
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object GroupRemoteApi {

    private suspend fun signedPost(
        context: Context,
        path: String,
        action: String,
        extra: String,
        rosterTransition: (suspend () -> JSONObject?)? = null,
        httpOnly: Boolean = false,
        timeoutMs: Int? = null,
        bodyBuilder: JSONObject.() -> Unit
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        if (!DevModeStore.isNetworkEnabled(context)) {
            return@withContext Result.failure(IllegalStateException("network_disabled"))
        }
        runCatching {
            val vault = KeystoreVault(context)
            val identity = vault.loadIdentity() ?: error("no_session")
            val publicId = identity.publicId
            val deviceIdHex = vault.loadDeviceIdHex().orEmpty()
            val isMaster = identity.deviceRole == com.anongram.app.features.auth.domain.model.DeviceRole.MASTER
            val transition = rosterTransition?.invoke()
            val nonce = AuthRemoteApi.fetchChallenge(context, publicId, action, timeoutMs).getOrThrow()
            val msg = KeyGenerator.buildAuthSigningMessage(
                action = action,
                publicId = publicId,
                nonce = nonce,
                extra = extra
            )
            val phrase = vault.loadSeedPhrase()
            val edHex: String
            val mlB64: String
            if (isMaster && phrase != null && phrase.words.isNotEmpty()) {
                val sig = KeyGenerator.signHybridWithSeedPhrase(phrase, msg)
                edHex = sig.ed25519Hex
                mlB64 = sig.mldsaBase64
            } else {
                val devSeedHex = vault.loadDeviceSeedHex() ?: error("no_device_seed")
                val devBytes = KeyGenerator.hexToBytes(devSeedHex)
                edHex = KeyGenerator.bytesToHex(KeyGenerator.signEd25519(devBytes, msg))
                mlB64 = ""
            }

            val payload = JSONObject().apply {
                put("publicId", publicId)
                put("deviceId", deviceIdHex)
                put("nonce", nonce)
                put("signature", JSONObject().apply {
                    put("ed25519Hex", edHex)
                    if (mlB64.isNotBlank()) put("mldsaBase64", mlB64)
                })
                bodyBuilder()
                if (transition != null) put("rosterTransition", transition)
            }

            val ws = if (httpOnly) null else {
                com.anongram.app.features.transfer.MultiDeviceChatSyncManager.sendGroupCommandOverWs(path, payload)
            }
            if (ws != null) {
                val result = ws.optJSONObject("body") ?: error("invalid_group_command_response")
                val status = ws.optInt("status", 500)
                if (status in 200..299) return@runCatching result
                if (result.optString("error") != "unsupported_group_command") error("http_${status}:$result")
            }
            // The fallback uses the same signed nonce, so an already-applied
            // socket operation cannot be applied a second time.
            val baseUrl = ServerConfigStore.getApiBaseUrl(context).trimEnd('/')
            val conn = (URL("$baseUrl$path").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = timeoutMs ?: 8_000
                readTimeout = timeoutMs ?: 10_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
            }
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val raw = stream?.bufferedReader(Charsets.UTF_8)?.readText().orEmpty()
            conn.disconnect()
            if (code !in 200..299) {
                error("http_${code}:$raw")
            }
            JSONObject(raw)
        }
    }

    internal suspend fun confirmRoster(context: Context, groupId: String, proof: JSONObject): Result<GroupDetailsUi> =
        signedPost(context, "/api/v1/groups/roster/confirm", "group_roster_confirm", groupId) {
            put("groupId", groupId)
            put("proof", proof)
        }.mapCatching { parseGroupSnapshot(it.getJSONObject("group")) }

    internal suspend fun fetchRosterHistory(context: Context, groupId: String, afterEpoch: Int): Result<JSONObject> =
        signedPost(context, "/api/v1/groups/roster/history", "group_roster_history", "$groupId:$afterEpoch") {
            put("groupId", groupId)
            put("afterEpoch", afterEpoch)
        }

    suspend fun createGroup(
        context: Context,
        groupId: String,
        title: String,
        description: String,
        memberIds: List<String>,
        permissionsJson: String,
        appearanceJson: String
    ): Result<GroupDetailsUi> = signedPost(
        context = context,
        path = "/api/v1/groups/create",
        action = "group_create",
        extra = title.trim()
    ) {
        put("groupId", groupId)
        put("title", title.trim())
        put("description", description.trim())
        put("memberIds", JSONArray(memberIds))
        put("permissionsJson", permissionsJson)
        put("appearanceJson", appearanceJson)
    }.mapCatching { parseGroupSnapshot(it.getJSONObject("group")) }

    suspend fun updateGroup(
        context: Context,
        groupId: String,
        title: String? = null,
        description: String? = null,
        avatarSpec: String? = null,
        appearanceJson: String? = null,
        groupType: GroupType? = null,
        publicHandle: String? = null,
        historyVisibility: ChatHistoryVisibility? = null,
        permissionsJson: String? = null,
        slowModeSeconds: Int? = null,
        autoDeleteSeconds: Int? = null,
        reactionsMode: GroupReactionsMode? = null,
        joinApprovalRequired: Boolean? = null,
        applyToExistingLinks: Boolean? = null,
        recentActionsPublic: Boolean? = null,
        protectContent: Boolean? = null,
        encryptionMode: String? = null,
        deliveryDevices: String? = null,
        hiddenChatEvents: Set<GroupChatEventCategory>? = null,
        hideMembers: Boolean? = null
    ): Result<GroupDetailsUi> = signedPost(
        context = context,
        path = "/api/v1/groups/update",
        action = "group_update",
        extra = groupId,
        rosterTransition = if (encryptionMode != null || deliveryDevices != null || permissionsJson != null) {{
            GroupRosterTrust.settingsTransition(context, groupId, encryptionMode, deliveryDevices, permissionsJson)
        }} else null
    ) {
        put("groupId", groupId)
        hideMembers?.let { put("hideMembers", it) }
        title?.let { put("title", it) }
        description?.let { put("description", it) }
        avatarSpec?.let { put("avatarSpec", it) }
        appearanceJson?.let { put("appearanceJson", it) }
        groupType?.let { put("groupType", it.name) }
        publicHandle?.let { put("publicUsername", it) }
        historyVisibility?.let { put("historyVisibility", it.name) }
        permissionsJson?.let { put("permissionsJson", it) }
        slowModeSeconds?.let { put("slowModeSeconds", it) }
        autoDeleteSeconds?.let { put("autoDeleteSeconds", it) }
        reactionsMode?.let { put("reactionsMode", it.name) }
        joinApprovalRequired?.let { put("joinApprovalRequired", it) }
        applyToExistingLinks?.let { put("applyToExistingLinks", it) }
        recentActionsPublic?.let { put("recentActionsPublic", it) }
        protectContent?.let { put("protectContent", it) }
        encryptionMode?.let { put("encryptionMode", it) }
        deliveryDevices?.let { put("deliveryDevices", it) }
        hiddenChatEvents?.let { put("hiddenChatEvents", JSONArray(it.map { category -> category.name }.sorted())) }
    }.mapCatching { parseGroupSnapshot(it.getJSONObject("group")) }

    suspend fun deleteGroup(
        context: Context,
        groupId: String
    ): Result<String> = signedPost(
        context = context,
        path = "/api/v1/groups/delete",
        action = "group_delete",
        extra = groupId
    ) {
        put("groupId", groupId)
    }.mapCatching { it.optString("status", "deleted") }

    suspend fun fetchGroupSnapshot(
        context: Context,
        groupId: String
    ): Result<GroupDetailsUi> = signedPost(
        context = context,
        path = "/api/v1/groups/snapshot",
        action = "group_snapshot",
        extra = groupId
    ) {
        put("groupId", groupId)
    }.mapCatching { parseGroupSnapshot(it.getJSONObject("group")) }

    suspend fun manageMember(
        context: Context,
        groupId: String,
        action: String,
        targetPublicId: String,
        role: GroupMemberRole? = null,
        customTitle: String? = null,
        restrictedRightsJson: String? = null,
        adminRightsJson: String? = null,
        tagColor: Int? = null
    ): Result<GroupDetailsUi> = signedPost(
        context = context,
        path = "/api/v1/groups/member",
        action = "group_member",
        extra = "$groupId:$action",
        rosterTransition = { GroupRosterTrust.memberTransition(context, groupId, action, targetPublicId, role?.name, adminRightsJson, restrictedRightsJson) }
    ) {
        put("groupId", groupId)
        put("action", action)
        put("targetPublicId", targetPublicId)
        role?.let { put("role", it.name) }
        customTitle?.let { put("customTitle", it) }
        tagColor?.let { put("tagColor", it) }
        adminRightsJson?.let { put("adminRightsJson", it) }
        restrictedRightsJson?.let { put("restrictedRightsJson", it) }
    }.mapCatching { parseGroupSnapshot(it.getJSONObject("group")) }

    suspend fun transferOwnership(
        context: Context,
        groupId: String,
        newOwnerId: String
    ): Result<GroupDetailsUi> = signedPost(
        context = context,
        path = "/api/v1/groups/transfer-ownership",
        action = "group_transfer_ownership",
        extra = "$groupId:$newOwnerId",
        rosterTransition = { GroupRosterTrust.memberTransition(context, groupId, "transfer", newOwnerId) }
    ) {
        put("groupId", groupId)
        put("newOwnerId", newOwnerId)
    }.mapCatching { parseGroupSnapshot(it.getJSONObject("group")) }

    suspend fun createInvite(
        context: Context,
        groupId: String,
        label: String,
        requiresApproval: Boolean,
        maxUses: Int?,
        expiresAt: Long?,
        isPrimary: Boolean = false
    ): Result<GroupDetailsUi> = signedPost(
        context = context,
        path = "/api/v1/groups/invite/create",
        action = "group_invite_create",
        extra = groupId
    ) {
        val expSec = expiresAt?.let { if (it > 10_000_000_000L) it / 1000L else it } ?: 0L
        put("groupId", groupId)
        put("label", label)
        put("isPrimary", isPrimary)
        put("requiresApproval", requiresApproval)
        put("maxUses", maxUses ?: 0)
        put("expiresAt", expSec)
    }.mapCatching { parseGroupSnapshot(it.getJSONObject("group")) }

    data class GroupInvitePreviewDto(
        val code: String,
        val groupId: String,
        val title: String,
        val description: String,
        val avatarSpec: String,
        val groupType: GroupType,
        val memberCount: Int,
        val requiresApproval: Boolean,
        val rosterDigest: String? = null
    )

    data class PublicGroupSearchDto(
        val groupId: String,
        val title: String,
        val description: String,
        val avatarSpec: String,
        val publicUsername: String,
        val memberCount: Int
    )

    suspend fun searchPublicGroups(
        context: Context,
        query: String
    ): Result<List<PublicGroupSearchDto>> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = query.trim()
            if (clean.isBlank()) return@runCatching emptyList()
            val baseUrl = ServerConfigStore.getApiBaseUrl(context).trimEnd('/')
            val encoded = java.net.URLEncoder.encode(clean, "UTF-8")
            val conn = (URL("$baseUrl/api/v1/groups/search?q=$encoded").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5_000
                readTimeout = 5_000
            }
            val codeResp = conn.responseCode
            val raw = (if (codeResp in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.readText().orEmpty()
            conn.disconnect()
            if (codeResp !in 200..299) error("http_${codeResp}:$raw")
            val arr = JSONObject(raw).optJSONArray("groups") ?: JSONArray()
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val gid = o.optString("groupId", "").trim()
                val handle = o.optString("publicUsername", "").trim()
                if (gid.isBlank() || handle.isBlank()) return@mapNotNull null
                PublicGroupSearchDto(
                    groupId = gid,
                    title = o.optString("title", ""),
                    description = o.optString("description", ""),
                    avatarSpec = o.optString("avatarSpec", ""),
                    publicUsername = handle,
                    memberCount = o.optInt("memberCount", 0)
                )
            }
        }
    }

    sealed class JoinInviteOutcome {
        data class Joined(val group: GroupDetailsUi) : JoinInviteOutcome()
        data class PendingApproval(val groupId: String) : JoinInviteOutcome()
    }

    suspend fun previewInvite(
        context: Context,
        code: String
    ): Result<GroupInvitePreviewDto> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanCode = GroupTrustedInvite.code(code)
            val link = GroupTrustedInvite.parse(code)
            val baseUrl = ServerConfigStore.getApiBaseUrl(context).trimEnd('/')
            val conn = (URL("$baseUrl/api/v1/groups/invite/${android.net.Uri.encode(cleanCode)}").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6_000
                readTimeout = 6_000
            }
            val codeResp = conn.responseCode
            val raw = (if (codeResp in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.readText().orEmpty()
            conn.disconnect()
            if (codeResp !in 200..299) error("http_${codeResp}:$raw")
            val o = JSONObject(raw)
            if (link != null && o.optString("groupId") != link.groupId) error("invalid_invite_code")
            val rosterDigest = o.optString("rosterDigest").takeIf { it.matches(Regex("[0-9a-f]{64}")) }
            GroupInvitePreviewDto(
                code = o.optString("code", cleanCode),
                groupId = o.optString("groupId", ""),
                title = o.optString("title", ""),
                description = o.optString("description", ""),
                avatarSpec = o.optString("avatarSpec", ""),
                groupType = if (o.optString("groupType").equals("PUBLIC", true)) GroupType.PUBLIC else GroupType.PRIVATE,
                memberCount = o.optInt("memberCount", 0),
                requiresApproval = if (link != null && rosterDigest != null) {
                    o.optBoolean("requiresApprovalWithProof", true)
                } else o.optBoolean("requiresApproval", false),
                rosterDigest = rosterDigest
            )
        }
    }

    suspend fun joinByInviteWithApproval(
        context: Context,
        code: String
    ): Result<JoinInviteOutcome> {
        val cleanCode = runCatching { GroupTrustedInvite.code(code) }.getOrElse { return Result.failure(it) }
        val link = GroupTrustedInvite.parse(code)
        val account = KeystoreVault(context).loadIdentity()?.publicId
            ?: return Result.failure(IllegalStateException("no_session"))
        suspend fun submit(): Result<JSONObject> {
            val claim = if (link == null) null else {
                val preview = previewInvite(context, code).getOrElse { return Result.failure(it) }
                val digest = preview.rosterDigest ?: return Result.failure(IllegalStateException("group_roster_not_confirmed"))
                if (KeystoreVault(context).loadIdentity()?.publicId != account) {
                    return Result.failure(IllegalStateException("account_changed"))
                }
                val passport = com.anongram.app.features.transfer.MultiDeviceChatSyncManager.verifiedDeviceKeys(context, account)
                    ?.optString("_passportDigest")?.takeIf { it.isNotBlank() }
                    ?: return Result.failure(IllegalStateException("group_invite_passport_unavailable"))
                runCatching { link.claim(account, digest, passport) }.getOrElse { return Result.failure(it) }
            }
            return signedPost(
                context = context,
                path = "/api/v1/groups/invite/join",
                action = "group_invite_join",
                extra = cleanCode
            ) {
                put("code", cleanCode)
                claim?.let { put("inviteClaim", it) }
            }
        }
        var response = submit()
        if (link != null && response.exceptionOrNull()?.message.orEmpty().contains("group_invite_roster_changed")) {
            response = submit()
        }
        return response.mapCatching { resp ->
            if (KeystoreVault(context).loadIdentity()?.publicId != account) error("account_changed")
            if (resp.optString("status") == "pending_approval") {
                val groupId = resp.optString("groupId")
                if (link != null) {
                    if (groupId != link.groupId) error("invalid_invite_code")
                    GroupTrustedInvite.remember(link)
                }
                JoinInviteOutcome.PendingApproval(groupId)
            } else {
                val group = parseGroupSnapshot(resp.getJSONObject("group"))
                if (link != null) {
                    if (group.groupId != link.groupId) error("invalid_invite_code")
                    GroupTrustedInvite.remember(link)
                }
                JoinInviteOutcome.Joined(group)
            }
        }
    }

    suspend fun decideJoinRequest(
        context: Context,
        groupId: String,
        targetPublicId: String,
        approve: Boolean
    ): Result<GroupDetailsUi> = signedPost(
        context = context,
        path = "/api/v1/groups/join-requests/decide",
        action = "groups_join_decide",
        extra = "$groupId:${targetPublicId.trim().lowercase().removePrefix("dm_")}",
        rosterTransition = if (approve) {{ GroupRosterTrust.memberTransition(context, groupId, "add", targetPublicId) }} else null
    ) {
        put("groupId", groupId)
        put("targetPublicId", targetPublicId.trim().lowercase().removePrefix("dm_"))
        put("approve", approve)
    }.mapCatching { parseGroupSnapshot(it.getJSONObject("group")) }

    suspend fun joinByInvite(
        context: Context,
        code: String
    ): Result<GroupDetailsUi> {
        val cleanCode = code.trim().removePrefix("+")
        return signedPost(
            context = context,
            path = "/api/v1/groups/invite/join",
            action = "group_invite_join",
            extra = cleanCode
        ) {
            put("code", cleanCode)
        }.mapCatching { parseGroupSnapshot(it.getJSONObject("group")) }
    }

    suspend fun revokeInvite(
        context: Context,
        groupId: String,
        code: String
    ): Result<GroupDetailsUi> {
        val cleanCode = code.trim().removePrefix("+")
        return signedPost(
            context = context,
            path = "/api/v1/groups/invite/revoke",
            action = "group_invite_revoke",
            extra = "$groupId:$cleanCode"
        ) {
            put("groupId", groupId)
            put("code", cleanCode)
        }.mapCatching { parseGroupSnapshot(it.getJSONObject("group")) }
    }

    internal suspend fun registerWakeToken(
        context: Context,
        token: String?,
        certificate: String = "",
        suppression: String = "",
        fastPreview: Boolean = false
    ): Result<JSONObject> {
        val device = KeystoreVault(context).loadDeviceIdHex().lowercase()
        var binding = "$device:${token.orEmpty()}"
        if (certificate.isNotEmpty()) binding += ":$certificate"
        if (suppression.isNotEmpty()) binding += "|$suppression"
        if (fastPreview) binding += "|v2"
        return signedPost(
            context = context,
            path = "/api/v1/push/fcm",
            action = "device_fcm_update",
            extra = binding,
            httpOnly = true
        ) {
            put("token", token ?: JSONObject.NULL)
            if (certificate.isNotEmpty()) put("preview_key", certificate)
            if (suppression.isNotEmpty()) put("suppression", suppression)
            if (fastPreview) put("preview_format", 2)
        }
    }

    internal suspend fun fetchPreviewKeys(context: Context, peer: String): JSONArray? =
        signedPost(
            context, "/api/v1/push/preview-keys", "device_preview_keys", peer, httpOnly = true, timeoutMs = 700
        ) {
            put("peer", peer)
        }.getOrNull()?.optJSONArray("keys")

    internal suspend fun sendNotificationTest(context: Context, foreground: Boolean): Boolean {
        val device = KeystoreVault(context).loadDeviceIdHex().lowercase()
        return signedPost(
            context, "/api/v1/push/test", "device_fcm_test",
            if (foreground) "$device:foreground" else device, httpOnly = true
        ) {
            put("channel", if (foreground) "foreground" else "fcm")
        }.getOrNull()?.optBoolean("accepted") == true
    }

    internal suspend fun pullNotificationPreviews(context: Context): JSONObject? =
        signedPost(
            context,
            "/api/v1/push/previews",
            "device_preview_pull",
            KeystoreVault(context).loadDeviceIdHex().lowercase(),
            httpOnly = true
        ) {}.getOrNull()

    suspend fun fetchMyGroups(context: Context): Result<List<GroupDetailsUi>> = signedPost(
        context = context,
        path = "/api/v1/groups/my",
        action = "group_list",
        extra = "",
        httpOnly = true
    ) {}.mapCatching { json ->
        val arr = json.getJSONArray("groups")
        (0 until arr.length()).map { idx -> parseGroupSnapshot(arr.getJSONObject(idx)) }.also { groups ->
            require(groups.all { it.groupId.isNotBlank() } && groups.distinctBy { it.groupId }.size == groups.size)
        }
    }

    suspend fun checkGroupUsername(
        context: Context,
        username: String,
        groupId: String = ""
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        runCatching {
            val baseUrl = ServerConfigStore.getApiBaseUrl(context).trimEnd('/')
            val encUser = java.net.URLEncoder.encode(username.trim(), "UTF-8")
            val encGid = java.net.URLEncoder.encode(groupId.trim(), "UTF-8")
            val conn = (URL("$baseUrl/api/v1/groups/check-username?username=$encUser&groupId=$encGid").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5_000
                readTimeout = 5_000
            }
            val code = conn.responseCode
            val raw = if (code in 200..299) conn.inputStream.bufferedReader().readText() else ""
            conn.disconnect()
            if (code !in 200..299 || raw.isBlank()) false
            else JSONObject(raw).optBoolean("available", false)
        }
    }

    fun parseGroupSnapshot(obj: JSONObject): GroupDetailsUi {
        val membersArr = obj.optJSONArray("members") ?: JSONArray()
        val members = (0 until membersArr.length()).map { i ->
            val m = membersArr.getJSONObject(i)
            val roleStr = m.optString("role", "MEMBER")
            val role = runCatching { GroupMemberRole.valueOf(roleStr) }.getOrDefault(GroupMemberRole.MEMBER)
            GroupMemberUi(
                id = m.optString("publicId"),
                name = m.optString("displayName").ifBlank { m.optString("publicId").take(10) },
                role = role,
                customTag = m.optString("customTitle").takeIf { it.isNotBlank() },
                tagColor = m.optInt("tagColor", -1),
                appointedBy = m.optString("appointedBy"),
                hiddenFromRoster = m.optBoolean("hiddenFromRoster"),
                avatarUri = m.optString("avatarSpec").takeIf { it.isNotBlank() && !it.equals("null", true) },
                customPermissions = parsePermissionsOrNull(m.optString("restrictedRightsJson")),
                adminPermissions = parseAdminPermissions(m.optString("adminRightsJson"))
            )
        }
        val invitesArr = obj.optJSONArray("invites") ?: JSONArray()
        val invites = (0 until invitesArr.length()).mapIndexed { idx, _ ->
            val inv = invitesArr.getJSONObject(idx)
            val code = inv.optString("code")
            val juArr = inv.optJSONArray("joinedUsers") ?: JSONArray()
            val joinedUsers = (0 until juArr.length()).mapNotNull { jIdx ->
                val u = juArr.optJSONObject(jIdx) ?: return@mapNotNull null
                val pid = u.optString("publicId").trim()
                if (pid.isEmpty()) return@mapNotNull null
                com.anongram.app.features.chats.group.domain.GroupInviteJoinedUserUi(
                    publicId = pid,
                    displayName = u.optString("displayName").ifBlank { pid.take(10) },
                    avatarSpec = u.optString("avatarSpec"),
                    joinedAtSec = u.optLong("joinedAt", 0L)
                )
            }
            val rawExp = inv.optLong("expiresAt", 0L).takeIf { it > 0L }
                ?.let { if (it > 10_000_000_000L) it / 1000L else it }
            GroupInviteLinkUi(
                id = code,
                url = "https://api.anongram.kairat.engineer/+$code",
                label = inv.optString("label"),
                isPrimary = if (inv.has("isPrimary")) inv.optBoolean("isPrimary") else idx == 0,
                expireSeconds = rawExp,
                usageLimit = inv.optInt("maxUses").takeIf { it > 0 },
                usesCount = maxOf(inv.optInt("uses", 0), joinedUsers.size),
                requireApproval = inv.optBoolean("requiresApproval", false),
                isRevoked = inv.optBoolean("revoked", false),
                joinedUsers = joinedUsers
            )
        }
        val permsObj = runCatching { JSONObject(obj.optString("permissionsJson", "{}")) }.getOrNull() ?: JSONObject()
        val permissions = parsePermissionsObject(permsObj)
        val appearance = parseAppearance(obj.optString("appearanceJson", "{}"))
        val groupType = if (obj.optString("groupType").equals("PUBLIC", true)) GroupType.PUBLIC else GroupType.PRIVATE
        val histVis = if (obj.optString("historyVisibility").equals("VISIBLE", true)) {
            ChatHistoryVisibility.VISIBLE
        } else {
            ChatHistoryVisibility.HIDDEN
        }
        val reactMode = runCatching {
            GroupReactionsMode.valueOf(obj.optString("reactionsMode", "ALL"))
        }.getOrDefault(GroupReactionsMode.ALL)

        val gid = obj.optString("groupId")
        val avatarSpec = if (obj.has("avatarSpec")) obj.optString("avatarSpec", "").trim() else null
        val banned = obj.optJSONArray("bannedMembers") ?: JSONArray()
        val bannedMembers = (0 until banned.length()).mapNotNull { index ->
            val entry = banned.optJSONObject(index) ?: return@mapNotNull null
            val id = entry.optString("publicId").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            GroupMemberUi(
                id = id,
                name = entry.optString("displayName").ifBlank { id.take(10) },
                avatarUri = entry.optString("avatarSpec").takeIf { it.isNotBlank() }
            )
        }
        val jrArr = obj.optJSONArray("pendingJoinRequests") ?: JSONArray()
        val joinRequests = (0 until jrArr.length()).mapNotNull { i ->
            val jr = jrArr.optJSONObject(i) ?: return@mapNotNull null
            val pid = jr.optString("publicId", "").trim().lowercase()
            if (pid.isBlank()) return@mapNotNull null
            com.anongram.app.features.chats.group.domain.GroupJoinRequestUi(
                publicId = pid,
                displayName = jr.optString("displayName", "").ifBlank { pid.take(10) },
                avatarSpec = jr.optString("avatarSpec", ""),
                createdAtSec = jr.optLong("createdAt", 0L)
            )
        }
        val events = obj.optJSONArray("memberActivity") ?: obj.optJSONArray("memberJoinEvents") ?: JSONArray()
        val chatEvents = obj.optJSONArray("chatActivity") ?: JSONArray()
        val memberJoinEvents = listOf(events, chatEvents).flatMap { source ->
            (0 until source.length()).mapNotNull { index ->
                val event = source.optJSONObject(index) ?: return@mapNotNull null
                val id = event.optLong("id").takeIf { it > 0 } ?: return@mapNotNull null
                val type = event.optString("type")
                val targetId = event.optString("memberId")
                val targetName = event.optString("memberName").ifBlank { event.optString("displayName") }
                val action = when (type) {
                    "MEMBER_JOINED_PUBLIC" -> "MEMBER_JOINED"
                    "MEMBER_JOINED_VIA_LINK", "" -> "MEMBER_JOINED_LINK"
                    else -> type
                }
                val joining = action == "MEMBER_JOINED" || action == "MEMBER_JOINED_LINK"
                val actorId = if (joining) targetId else event.optString("actorId")
                val actorName = if (joining) targetName.ifBlank { actorId.take(10) }
                    else event.optString("actorName").ifBlank { actorId.take(10) }
                com.anongram.app.features.chats.group.domain.GroupJoinEventUi(
                    id = id, memberId = targetId, displayName = targetName.ifBlank { targetId.takeIf {
                        action.startsWith("MEMBER_") || action.startsWith("ADMIN_")
                    }?.take(10).orEmpty() },
                    createdAtSec = event.optLong("createdAt"), serviceAction = action,
                    actorId = actorId, actorName = actorName
                )
            }
        }
        return GroupDetailsUi(
            groupId = gid,
            title = obj.optString("title"),
            description = obj.optString("description"),
            groupType = groupType,
            publicHandle = obj.optString("publicUsername"),
            historyVisibility = histVis,
            reactionsMode = reactMode,
            permissions = permissions,
            slowModeSeconds = obj.optInt("slowModeSeconds", 0),
            members = members,
            inviteLinks = invites,
            appearance = appearance,
            encryptionMode = obj.optString("encryptionMode", "PAIRWISE"),
            deliveryDevices = obj.optString("deliveryDevices", "LEGACY"),
            epoch = obj.optInt("epoch", 1),
            joinApprovalRequired = obj.optBoolean("joinApprovalRequired", false),
            recentActionsPublic = obj.optBoolean("recentActionsPublic", false),
            protectContent = obj.optBoolean("protectContent", false),
            pendingJoinRequests = joinRequests,
            recentActionsRevision = obj.optLong("recentActionsRevision"),
            memberJoinEvents = memberJoinEvents,
            hiddenChatEvents = parseHiddenChatEvents(obj.optJSONArray("hiddenChatEvents")),
            viewerBanned = obj.optBoolean("viewerBanned"),
            bannedMembers = bannedMembers,
            hideMembers = obj.optBoolean("hideMembers"),
            avatarSpecFromServer = avatarSpec,
            rosterCheckpoint = obj.optJSONObject("rosterCheckpoint")?.toString(),
            greetingEnabled = obj.optBoolean("greetingEnabled"),
            canEditGreeting = obj.optBoolean("canEditGreeting"),
            greetings = parseGreetings(obj, "greetings", "greeting"),
            receivedGreetings = parseGreetings(obj, "receivedGreetings", "receivedGreeting"),
            moderatedMessageIds = obj.optJSONArray("moderatedMessageIds")?.let { ids ->
                (0 until ids.length()).mapNotNull { index -> ids.optString(index).takeIf { it.isNotBlank() } }
            }.orEmpty()
        )
    }

    fun parseGreetings(obj: JSONObject, list: String, legacy: String): List<GroupGreetingUi> =
        obj.optJSONArray(list)?.let { entries ->
            (0 until entries.length()).mapNotNull { entries.optJSONObject(it)?.let(::parseGreeting) }
        } ?: listOfNotNull(obj.optJSONObject(legacy)?.let(::parseGreeting))

    fun parseGreeting(obj: JSONObject): GroupGreetingUi = GroupGreetingUi(
        id = obj.optLong("id"),
        text = obj.optString("text"),
        photoSpec = obj.optString("photoSpec"),
        joinedAtSec = obj.optLong("joinedAt"),
        clientId = obj.optString("clientId").takeUnless { it == "null" }.orEmpty()
    )

    suspend fun updateGreeting(
        context: Context,
        groupId: String,
        greeting: GroupGreetingUi
    ): Result<GroupDetailsUi> = signedPost(
        context = context,
        path = "/api/v1/groups/greeting",
        action = "groups_greeting",
        extra = groupId
    ) {
        put("groupId", groupId)
        put("greetingId", greeting.id)
        if (greeting.clientId.isNotEmpty()) put("clientId", greeting.clientId)
        put("text", greeting.text)
        put("photoSpec", greeting.photoSpec)
    }.mapCatching { parseGroupSnapshot(it.getJSONObject("group")) }

    fun parseHiddenChatEvents(values: JSONArray?): Set<GroupChatEventCategory> =
        GroupChatEventCategory.entries.filterTo(mutableSetOf()) { category ->
            values != null && (0 until values.length()).any { values.optString(it) == category.name }
        }

    fun parseAdminPermissions(raw: String): GroupPermissionsUi {
        val rights = runCatching { JSONObject(raw) }.getOrNull()
        return GroupPermissionsUi(
            addMembers = rights?.optBoolean("addMembers") == true,
            changeGroupInfo = rights?.optBoolean("changeGroupInfo") == true,
            pinMessages = rights?.optBoolean("pinMessages") == true,
            removeMembers = rights?.optBoolean("removeMembers") == true,
            moderateMessages = rights?.optBoolean("moderateMessages") == true,
            editGreeting = rights?.optBoolean("editGreeting") == true,
            banMembers = rights?.optBoolean("manageGroupBans") == true,
            appointAdmins = rights?.optBoolean("appointGroupAdmins") == true,
            pendingAdminPermissions = com.anongram.app.features.chats.group.domain.PendingGroupAdminPermission.entries
                .filter { rights?.optBoolean(it.wireName) == true }
                .toSet()
        )
    }

    fun encodeAdminPermissions(permissions: GroupPermissionsUi): String = JSONObject().apply {
        put("addMembers", permissions.addMembers)
        put("changeGroupInfo", permissions.changeGroupInfo)
        put("pinMessages", permissions.pinMessages)
        put("removeMembers", permissions.removeMembers)
        put("moderateMessages", permissions.moderateMessages)
        put("editGreeting", permissions.editGreeting)
        put("manageGroupBans", permissions.banMembers)
        put("appointGroupAdmins", permissions.appointAdmins)
        permissions.pendingAdminPermissions.forEach { put(it.wireName, true) }
    }.toString()

    fun parsePermissionsObject(permsObj: JSONObject): GroupPermissionsUi = GroupPermissionsUi(
        sendText = permsObj.optBoolean("sendText", true),
        sendPhotos = permsObj.optBoolean("sendPhotos", true),
        sendVideos = permsObj.optBoolean("sendVideos", true),
        sendStickersAndGifs = permsObj.optBoolean("sendStickersAndGifs", true),
        sendMusic = permsObj.optBoolean("sendMusic", true),
        sendFiles = permsObj.optBoolean("sendFiles", true),
        sendVoiceMessages = permsObj.optBoolean("sendVoiceMessages", true),
        sendVideoMessages = permsObj.optBoolean("sendVideoMessages", true),
        embedLinks = permsObj.optBoolean("embedLinks", true),
        sendPolls = permsObj.optBoolean("sendPolls", true),
        sendContactsAndGeo = permsObj.optBoolean("sendContactsAndGeo", true),
        addMembers = permsObj.optBoolean("addMembers", true),
        pinMessages = permsObj.optBoolean("pinMessages", true),
        changeOwnTag = permsObj.optBoolean("changeOwnTag", false),
        changeGroupInfo = permsObj.optBoolean("changeGroupInfo", true),
        restrictCopyForward = permsObj.optBoolean("restrictCopyForward", false),
        blockScreenshots = permsObj.optBoolean("blockScreenshots", false)
    )

    fun parsePermissionsOrNull(raw: String?): GroupPermissionsUi? {
        val clean = raw?.trim().orEmpty()
        if (clean.isBlank() || clean == "{}" || clean == "null") return null
        val obj = runCatching { JSONObject(clean) }.getOrNull() ?: return null
        if (obj.length() == 0) return null
        return parsePermissionsObject(obj)
    }

    fun encodePermissions(p: GroupPermissionsUi): String = JSONObject().apply {
        put("sendText", p.sendText)
        put("sendPhotos", p.sendPhotos)
        put("sendVideos", p.sendVideos)
        put("sendStickersAndGifs", p.sendStickersAndGifs)
        put("sendMusic", p.sendMusic)
        put("sendFiles", p.sendFiles)
        put("sendVoiceMessages", p.sendVoiceMessages)
        put("sendVideoMessages", p.sendVideoMessages)
        put("embedLinks", p.embedLinks)
        put("sendPolls", p.sendPolls)
        put("sendContactsAndGeo", p.sendContactsAndGeo)
        put("addMembers", p.addMembers)
        put("pinMessages", p.pinMessages)
        put("changeOwnTag", p.changeOwnTag)
        put("changeGroupInfo", p.changeGroupInfo)
        put("restrictCopyForward", p.restrictCopyForward)
        put("blockScreenshots", p.blockScreenshots)
    }.toString()

    fun parseAppearance(raw: String): GroupAppearanceUi {
        val value = runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
        return GroupAppearanceUi(
            profileColorIndex = value.optInt("profileColorIndex", -1),
            backgroundEmoji = value.optString("backgroundEmoji"),
            emojiPackName = value.optString("emojiPackName"),
            emojiStatus = value.optString("emojiStatus"),
            wallpaperId = value.optString("wallpaperId"),
            chatTheme = value.optString("chatTheme"),
            wallpaperBlur = value.optBoolean("wallpaperBlur"),
            wallpaperPhotoSpec = value.optString("wallpaperPhotoSpec").takeIf { com.anongram.app.features.wallpapers.data.SharedWallpaperPhoto.isValidSpec(it) }.orEmpty(),
            wallpaperDim = value.optInt("wallpaperDim").coerceIn(0,100),
            wallpaperMotion = value.optBoolean("wallpaperMotion")
        )
    }

    fun encodeAppearance(a: GroupAppearanceUi): String = JSONObject().apply {
        put("profileColorIndex", a.profileColorIndex)
        put("backgroundEmoji", a.backgroundEmoji)
        put("emojiPackName", a.emojiPackName)
        put("emojiStatus", a.emojiStatus)
        put("wallpaperId", a.wallpaperId)
        put("chatTheme", a.chatTheme)
        put("wallpaperBlur", a.wallpaperBlur)
        put("wallpaperPhotoSpec", a.wallpaperPhotoSpec)
        put("wallpaperDim", a.wallpaperDim.coerceIn(0,100))
        put("wallpaperMotion", a.wallpaperMotion)
    }.toString()

    suspend fun moderateMessages(
        context: Context,
        groupId: String,
        messageIds: List<String>
    ): Result<GroupDetailsUi> = signedPost(
        context = context,
        path = "/api/v1/groups/messages/moderate",
        action = "groups_moderate",
        extra = "$groupId:${messageIds.joinToString(",")}"
    ) {
        put("groupId", groupId)
        put("messageIds", JSONArray(messageIds))
    }.mapCatching { parseGroupSnapshot(it.getJSONObject("group")) }

    data class GroupActionChange(val field: String, val enabled: Boolean?)

    data class GroupRecentActionDto(
        val id: Long,
        val actorId: String,
        val actorName: String,
        val category: String,
        val eventType: String,
        val summary: String,
        val createdAtSec: Long,
        val targetName: String = "",
        val changes: List<GroupActionChange> = emptyList()
    )

    suspend fun fetchRecentActions(
        context: Context,
        groupId: String
    ): Result<List<GroupRecentActionDto>> = signedPost(
        context = context,
        path = "/api/v1/groups/recent-actions",
        action = "groups_recent_actions",
        extra = groupId
    ) {
        put("groupId", groupId)
    }.map { resp ->
        val arr = resp.optJSONArray("events") ?: JSONArray()
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            GroupRecentActionDto(
                id = o.optLong("id", i.toLong()),
                actorId = o.optString("actorId", ""),
                actorName = o.optString("actorName", ""),
                category = o.optString("category", "GROUP_SETTINGS"),
                eventType = o.optString("eventType", "GROUP_INFO"),
                summary = o.optString("summary", ""),
                createdAtSec = o.optLong("createdAt", 0L),
                targetName = o.optString("targetName"),
                changes = o.optJSONArray("changes")?.let { entries ->
                    (0 until entries.length()).mapNotNull { index ->
                        val change = entries.optJSONObject(index) ?: return@mapNotNull null
                        GroupActionChange(change.optString("field"), change.opt("enabled") as? Boolean)
                    }
                }.orEmpty()
            )
        }
    }

    suspend fun logRecentAction(
        context: Context,
        groupId: String,
        category: String,
        eventType: String,
        summary: String = ""
    ): Result<Unit> = signedPost(
        context = context,
        path = "/api/v1/groups/event",
        action = "groups_event",
        extra = groupId
    ) {
        put("groupId", groupId)
        put("category", category)
        put("eventType", eventType)
        put("summary", summary)
    }.map { Unit }
}
