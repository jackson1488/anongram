package com.anongram.app.features.transfer.sync

import android.content.Context
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.transfer.DeviceLinkCoordinator
import com.anongram.app.features.transfer.DEVICE_ENVELOPE_SHIELD_LEVEL
import com.anongram.app.features.transfer.MultiDeviceWsCipher
import com.anongram.app.features.transfer.RelayWsSyncClient
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** Own-device recipients, draft policy and outbound sync commands. */
internal class LinkedDeviceSync(
    private val syncScope: CoroutineScope,
    private val currentClient: () -> RelayWsSyncClient?,
    private val currentContext: () -> Context?,
    private val loadCredentials: (Context) -> RelayWsSyncClient.Credentials?,
    private val verifiedDeviceKeys: suspend (Context, String) -> JSONObject?,
    private val sealDeviceFrame: suspend (
        Context, String, ByteArray, ByteArray, List<Pair<String, ByteArray>>
    ) -> MultiDeviceWsCipher.SealedEnvelope?,
    private val sendEnvelopeHttpFallback: suspend (Context, RelayWsSyncClient.Credentials, JSONObject) -> Boolean
) {
    private fun isWsReady(): Boolean = currentClient()?.isAuthed?.value == true

    @Volatile
    private var cachedSiblings: List<Pair<String, ByteArray>> = emptyList()

    @Volatile
    private var lastSiblingsRefreshMs: Long = 0L

    /**
     * Отправляет конкретному связанному устройству подписанный [DelegationCert] (или команду очистки),
     * когда Master включает/выключает для него индивидуальное право «Подключать новые устройства».
     */
    fun sendDeviceDelegationUpdate(
        context: Context,
        targetDeviceIdHex: String,
        delegationCertJson: String?
    ) {
        val appCtx = context.applicationContext
        val cleanTarget = targetDeviceIdHex.trim().lowercase()
        if (cleanTarget.isBlank()) return
        syncScope.launch {
            val creds = loadCredentials(appCtx) ?: return@launch
            if (!creds.isMaster) return@launch
            refreshSiblings(appCtx, force = true)
            val targets = getSiblingTargets(appCtx).filter { it.first.equals(cleanTarget, true) }
            if (targets.isEmpty()) return@launch
            val bodyJson = JSONObject().apply {
                put("kind", "device_delegation_update")
                put("targetDeviceId", cleanTarget)
                if (!delegationCertJson.isNullOrBlank()) {
                    put("delegationCertJson", delegationCertJson)
                } else {
                    put("delegationCertJson", "")
                }
            }.toString().toByteArray(StandardCharsets.UTF_8)
            val aad = "anongram/md-sync/v1|${creds.publicId}".toByteArray(StandardCharsets.UTF_8)
            val sealed = sealDeviceFrame(appCtx, creds.publicId, bodyJson, aad, targets) ?: return@launch
            val wrapsArr = JSONArray().apply {
                sealed.wraps.forEach { w ->
                    put(JSONObject().apply {
                        put("targetDeviceId", w.targetDeviceId)
                        put("wrappedCekB64", w.wrappedCekB64)
                    })
                }
            }
            val frame = JSONObject().apply {
                put("type", "multi_envelope")
                put("recipientId", creds.publicId)
                put("shieldLevel", DEVICE_ENVELOPE_SHIELD_LEVEL)
                put("ciphertextB64", sealed.ciphertextB64)
                put("wraps", wrapsArr)
            }
            val client = currentClient()
            if (client != null && isWsReady()) {
                client.enqueueJson(frame)
            } else {
                sendEnvelopeHttpFallback(appCtx, creds, frame)
            }
        }
    }

    /**
     * Zero-Knowledge E2EE синхронизация добавления/обновления контакта между Master и связанными устройствами.
     * Сервер получает исключительно шифротекст `multi_envelope` и никогда не видит данные контактов.
     */
    fun publishContactUpsert(
        context: Context,
        contact: com.anongram.app.features.contacts.common.Contact
    ) {
        val appCtx = context.applicationContext
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled()) return
        syncScope.launch {
            val creds = loadCredentials(appCtx) ?: return@launch
            refreshSiblings(appCtx, force = false)
            val targets = getSiblingTargets(appCtx)
            if (targets.isEmpty()) return@launch
            val contactObj = JSONObject().apply {
                put("id", contact.id)
                put("name", contact.name)
                put("fingerprint", contact.fingerprint)
                put("publicIdHex", contact.publicIdHex)
                put("handle", contact.handle ?: "")
                put("bio", contact.bio ?: "")
                put("note", contact.note)
                put("avatarUri", contact.avatarUri ?: "")
                put("isSasVerified", contact.isSasVerified)
            }
            val bodyJson = JSONObject().apply {
                put("kind", "contact_upsert")
                put("senderDeviceId", creds.deviceId)
                put("contact", contactObj)
            }.toString().toByteArray(StandardCharsets.UTF_8)
            val aad = "anongram/md-sync/v1|${creds.publicId}".toByteArray(StandardCharsets.UTF_8)
            val sealed = sealDeviceFrame(appCtx, creds.publicId, bodyJson, aad, targets) ?: return@launch
            val wrapsArr = JSONArray().apply {
                sealed.wraps.forEach { w ->
                    put(JSONObject().apply {
                        put("targetDeviceId", w.targetDeviceId)
                        put("wrappedCekB64", w.wrappedCekB64)
                    })
                }
            }
            val frame = JSONObject().apply {
                put("type", "multi_envelope")
                put("recipientId", creds.publicId)
                put("shieldLevel", DEVICE_ENVELOPE_SHIELD_LEVEL)
                put("ciphertextB64", sealed.ciphertextB64)
                put("wraps", wrapsArr)
            }
            val client = currentClient()
            if (client != null && isWsReady()) {
                client.enqueueJson(frame)
            } else {
                sendEnvelopeHttpFallback(appCtx, creds, frame)
            }
        }
    }

    /**
     * Zero-Knowledge E2EE синхронизация удаления контакта между устройствами аккаунта.
     * На не-мастер устройстве с запрещённым `canDeleteContacts` отправка заблокирована локально,
     * а Master дополнительно перепроверяет политику отправителя перед удалением.
     */
    fun publishContactDelete(
        context: Context,
        ids: Set<String>
    ) {
        if (ids.isEmpty()) return
        val appCtx = context.applicationContext
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled()) return
        if (!com.anongram.app.features.settings.devices.remote.data.LocalDevicePermissionsStore.current().canDeleteContacts) {
            return
        }
        syncScope.launch {
            val creds = loadCredentials(appCtx) ?: return@launch
            refreshSiblings(appCtx, force = false)
            val targets = getSiblingTargets(appCtx)
            if (targets.isEmpty()) return@launch
            val idsArr = JSONArray().apply {
                ids.forEach { id -> if (id.isNotBlank()) put(id.trim()) }
            }
            val bodyJson = JSONObject().apply {
                put("kind", "contact_delete")
                put("senderDeviceId", creds.deviceId)
                put("ids", idsArr)
            }.toString().toByteArray(StandardCharsets.UTF_8)
            val aad = "anongram/md-sync/v1|${creds.publicId}".toByteArray(StandardCharsets.UTF_8)
            val sealed = sealDeviceFrame(appCtx, creds.publicId, bodyJson, aad, targets) ?: return@launch
            val wrapsArr = JSONArray().apply {
                sealed.wraps.forEach { w ->
                    put(JSONObject().apply {
                        put("targetDeviceId", w.targetDeviceId)
                        put("wrappedCekB64", w.wrappedCekB64)
                    })
                }
            }
            val frame = JSONObject().apply {
                put("type", "multi_envelope")
                put("recipientId", creds.publicId)
                put("shieldLevel", DEVICE_ENVELOPE_SHIELD_LEVEL)
                put("ciphertextB64", sealed.ciphertextB64)
                put("wraps", wrapsArr)
            }
            val client = currentClient()
            if (client != null && isWsReady()) {
                client.enqueueJson(frame)
            } else {
                sendEnvelopeHttpFallback(appCtx, creds, frame)
            }
        }
    }

    private val draftSyncJobs = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Job>()

    @Volatile
    private var cachedDraftAllowedSiblingIds: Set<String> = emptySet()

    /**
     * Мгновенно обновляет локальный кэш устройств с разрешённой синхронизацией черновиков,
     * когда Master переключает тумблер «Синхронизация черновиков» для конкретного устройства.
     */
    fun updateCachedSiblingDraftSync(deviceIdHex: String, allowed: Boolean) {
        val clean = deviceIdHex.trim().lowercase()
        if (clean.isEmpty()) return
        cachedDraftAllowedSiblingIds = if (allowed) {
            cachedDraftAllowedSiblingIds + clean
        } else {
            cachedDraftAllowedSiblingIds - clean
        }
    }

    /**
     * Досылает все текущие непустые локальные черновики конкретному устройству,
     * когда Master только что включил для него «Синхронизация черновиков».
     */
    fun pushExistingDraftsToDevice(context: Context, targetDeviceIdHex: String) {
        val cleanTarget = targetDeviceIdHex.trim().lowercase()
        if (cleanTarget.isEmpty()) return
        val appCtx = context.applicationContext
        syncScope.launch {
            kotlinx.coroutines.delay(450L)
            val drafts = com.anongram.app.features.drafts.ChatDraftsRepository.instance.drafts.value.values
            for (draft in drafts) {
                if (draft.isEmpty) continue
                val cid = draft.chatId.trim()
                if (cid.isEmpty() || cid.startsWith("otp_") || cid.startsWith("dev_")) continue
                val body = JSONObject().apply {
                    put("kind", "chat_draft_sync")
                    put("chatId", cid)
                    put("text", draft.text)
                    draft.replyToMessageId?.let { put("replyToMessageId", it) }
                    draft.replyToSubIndex?.let { put("replyToSubIndex", it) }
                    draft.replySnippet?.let { put("replySnippet", it) }
                    put("updatedAtMs", draft.updatedAtEpochMs)
                }
                sendSiblingEncryptedControl(
                    appCtx = appCtx,
                    body = body,
                    ephemeral = false,
                    targetDeviceIdFilter = cleanTarget,
                    replaceMsgTag = "draft_$cid"
                )
            }
        }
    }

    /**
     * Общий Zero-Knowledge E2EE-отправитель служебных команд синка сиблингам аккаунта.
     * Если `ephemeral = true`, пакет отправляется ТОЛЬКО по активному WebSocket и не ложится в offline_envelopes.
     */
    suspend fun sendSiblingEncryptedControl(
        appCtx: Context,
        body: JSONObject,
        ephemeral: Boolean = false,
        targetDeviceIdFilter: String? = null,
        allowedDeviceIds: Set<String>? = null,
        replaceMsgTag: String? = null
    ) {
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled()) return
        val client = currentClient()
        if (ephemeral && (client == null || !isWsReady())) return
        val creds = loadCredentials(appCtx) ?: return
        val group = com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[body.optString("chatId")]
        if (group?.deliveryDevices == "MASTER_ONLY") return
        refreshSiblings(appCtx, force = false)
        val allTargets = getSiblingTargets(appCtx)
        val targets = allTargets.filter { (devId, _) ->
            val matchSingle = targetDeviceIdFilter.isNullOrBlank() || devId.equals(targetDeviceIdFilter, ignoreCase = true)
            val matchSet = allowedDeviceIds == null || devId.lowercase() in allowedDeviceIds
            matchSingle && matchSet
        }
        if (targets.isEmpty()) return
        if (!body.has("senderDeviceId")) {
            body.put("senderDeviceId", creds.deviceId)
        }
        val bodyBytes = body.toString().toByteArray(StandardCharsets.UTF_8)
        val aad = "anongram/md-sync/v1|${creds.publicId}".toByteArray(StandardCharsets.UTF_8)
        val sealed = sealDeviceFrame(appCtx, creds.publicId, bodyBytes, aad, targets) ?: return
        val wrapsArr = JSONArray().apply {
            sealed.wraps.forEach { w ->
                put(JSONObject().apply {
                    put("targetDeviceId", w.targetDeviceId)
                    put("wrappedCekB64", w.wrappedCekB64)
                })
            }
        }
        val frame = JSONObject().apply {
            put("type", "multi_envelope")
            put("recipientId", creds.publicId)
            put("shieldLevel", DEVICE_ENVELOPE_SHIELD_LEVEL)
            put("ciphertextB64", sealed.ciphertextB64)
            put("wraps", wrapsArr)
            if (ephemeral) put("ephemeral", true)
            if (!replaceMsgTag.isNullOrBlank()) {
                put("clientMsgTag", replaceMsgTag)
                put("retractMsgTag", replaceMsgTag)
            }
        }
        if (client != null && isWsReady()) {
            client.enqueueJson(frame)
        } else if (!ephemeral) {
            sendEnvelopeHttpFallback(appCtx, creds, frame)
        }
    }

    /**
     * E2EE-синхронизация архивации/разархивации чатов между устройствами аккаунта.
     */
    fun publishChatArchiveSync(
        chatIds: Collection<String>,
        isArchived: Boolean,
        updatedAtMs: Long = System.currentTimeMillis()
    ) {
        val cleanIds = chatIds.map { it.trim() }.filter { it.isNotEmpty() && it != "0" && !it.startsWith("otp_") }.distinct()
        if (cleanIds.isEmpty()) return
        val appCtx = currentContext() ?: AnonGramEncryptedDb.getAppContextOrNull() ?: return
        syncScope.launch {
            val body = JSONObject().apply {
                put("kind", "chat_archive_sync")
                put("chatIds", JSONArray(cleanIds))
                put("isArchived", isArchived)
                put("updatedAtMs", updatedAtMs)
            }
            sendSiblingEncryptedControl(appCtx, body)
        }
    }

    /**
     * E2EE-синхронизация настроек архива (`keepChatsArchived`, `autoArchiveUnknown`).
     */
    fun publishArchiveSettingsSync(
        context: Context,
        keepChatsArchived: Boolean,
        autoArchiveUnknown: Boolean,
        updatedAtMs: Long = System.currentTimeMillis(),
        targetDeviceId: String? = null
    ) {
        val appCtx = context.applicationContext
        syncScope.launch {
            val body = JSONObject().apply {
                put("kind", "archive_settings_sync")
                put("keepChatsArchived", keepChatsArchived)
                put("autoArchiveUnknown", autoArchiveUnknown)
                put("updatedAtMs", updatedAtMs)
            }
            sendSiblingEncryptedControl(appCtx, body, targetDeviceIdFilter = targetDeviceId)
        }
    }

    /**
     * E2EE-синхронизация добавления/удаления из «Чёрного списка».
     */
    fun publishBlacklistSync(
        context: Context,
        peerId: String,
        blocked: Boolean,
        updatedAtMs: Long = System.currentTimeMillis()
    ) {
        val cleanPeer = com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.normalizePeerId(peerId)
        if (cleanPeer.isEmpty() || cleanPeer == "0") return
        val appCtx = context.applicationContext
        if (!com.anongram.app.features.settings.devices.remote.data.LocalDevicePermissionsStore.current().canEditPrivacy) {
            return
        }
        syncScope.launch {
            val body = JSONObject().apply {
                put("kind", "blacklist_sync")
                put("action", if (blocked) "block" else "unblock")
                put("peerId", cleanPeer)
                put("updatedAtMs", updatedAtMs)
            }
            sendSiblingEncryptedControl(appCtx, body)
        }
    }

    /**
     * Отправляет полный снимок «Чёрного списка» конкретному связанному устройству (при history catch-up).
     */
    suspend fun publishBlacklistSnapshotToDevice(
        context: Context,
        targetDeviceId: String
    ) {
        val appCtx = context.applicationContext
        com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.ensureInitialized(appCtx)
        val blocked = com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.blockedIds.value
        if (blocked.isEmpty()) return
        val body = JSONObject().apply {
            put("kind", "blacklist_sync")
            put("action", "snapshot")
            put("peerIds", JSONArray(blocked.toList()))
            put("updatedAtMs", System.currentTimeMillis())
        }
        sendSiblingEncryptedControl(appCtx, body, targetDeviceIdFilter = targetDeviceId)
    }

    /**
     * E2EE-синхронизация статуса прочтения чатов (сбрасывает счётчик непрочитанных на других устройствах).
     */
    fun publishChatReadSync(
        chatIds: Collection<String>,
        readUpToMs: Long = System.currentTimeMillis()
    ) {
        val cleanIds = chatIds.map { it.trim() }.filter { it.isNotEmpty() && it != "0" && !it.startsWith("otp_") }.distinct()
        if (cleanIds.isEmpty()) return
        val appCtx = currentContext() ?: AnonGramEncryptedDb.getAppContextOrNull() ?: return
        syncScope.launch {
            val body = JSONObject().apply {
                put("kind", "chat_read_sync")
                put("chatIds", JSONArray(cleanIds))
                put("readUpToMs", readUpToMs)
            }
            sendSiblingEncryptedControl(appCtx, body)
        }
    }

    /**
     * E2EE-синхронизация черновиков по живому WebSocket (с debounce ~700мс, ephemeral = true).
     * Управляется Master-устройством индивидуально для каждого связанного устройства (`policy.canSyncDrafts`, дефолт OFF):
     * - На связанном устройстве ничего не шлёт, если `canSyncDrafts == false`.
     * - На Master шифрует и отправляет конверт ТОЛЬКО тем устройствам, у которых `canSyncDrafts == true`.
     */
    fun scheduleDraftSync(
        draft: com.anongram.app.features.drafts.ChatDraft,
        immediate: Boolean = false
    ) {
        val cid = draft.chatId.trim()
        if (cid.isEmpty() || cid.startsWith("otp_") || cid.startsWith("dev_")) return
        val appCtx = currentContext() ?: AnonGramEncryptedDb.getAppContextOrNull() ?: return
        val creds = loadCredentials(appCtx) ?: return
        if (!creds.isMaster && !com.anongram.app.features.settings.devices.remote.data.LocalDevicePermissionsStore.current().canSyncDrafts) {
            return
        }
        draftSyncJobs.remove(cid)?.cancel()
        val job = syncScope.launch {
            if (!immediate) {
                kotlinx.coroutines.delay(550L)
            }
            if (!creds.isMaster && !com.anongram.app.features.settings.devices.remote.data.LocalDevicePermissionsStore.current().canSyncDrafts) {
                return@launch
            }
            refreshSiblings(appCtx, force = false)
            val allowedTargets = cachedDraftAllowedSiblingIds
            if (allowedTargets.isEmpty()) return@launch
            val body = JSONObject().apply {
                put("kind", "chat_draft_sync")
                put("chatId", cid)
                put("text", draft.text)
                draft.replyToMessageId?.let { put("replyToMessageId", it) }
                draft.replyToSubIndex?.let { put("replyToSubIndex", it) }
                draft.replySnippet?.let { put("replySnippet", it) }
                put("updatedAtMs", draft.updatedAtEpochMs)
            }
            sendSiblingEncryptedControl(
                appCtx = appCtx,
                body = body,
                ephemeral = false,
                allowedDeviceIds = allowedTargets,
                replaceMsgTag = "draft_$cid"
            )
        }
        draftSyncJobs[cid] = job
    }

    /** Requests missing chat history from the master device. */
    fun requestHistoryCatchUpFromMaster(context: Context, sinceEpochMs: Long = 0L) {
        val appCtx = context.applicationContext
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled()) return
        syncScope.launch {
            val creds = loadCredentials(appCtx) ?: return@launch
            if (creds.isMaster) return@launch
            val keys = verifiedDeviceKeys(appCtx,creds.publicId) ?: return@launch
            val siblings = getSiblingTargets(appCtx).filter { keys.optString(it.first) == keys.optString("_master") }
            if (siblings.isEmpty()) return@launch
            val bodyJson = JSONObject().apply {
                put("kind", "history_gap_request")
                put("requesterDeviceId", creds.deviceId)
                put("sinceEpochMs", sinceEpochMs)
            }.toString().toByteArray(StandardCharsets.UTF_8)
            val aad = "anongram/md-sync/v1|${creds.publicId}".toByteArray(StandardCharsets.UTF_8)
            val sealed = sealDeviceFrame(appCtx, creds.publicId, bodyJson, aad, siblings) ?: return@launch
            val wrapsArr = JSONArray().apply {
                sealed.wraps.forEach { w ->
                    put(JSONObject().apply {
                        put("targetDeviceId", w.targetDeviceId)
                        put("wrappedCekB64", w.wrappedCekB64)
                    })
                }
            }
            val frame = JSONObject().apply {
                put("type", "multi_envelope")
                put("recipientId", creds.publicId)
                put("shieldLevel", DEVICE_ENVELOPE_SHIELD_LEVEL)
                put("ciphertextB64", sealed.ciphertextB64)
                put("wraps", wrapsArr)
            }
            val client = currentClient()
            if (client != null && isWsReady()) {
                client.enqueueJson(frame)
            } else {
                sendEnvelopeHttpFallback(appCtx, creds, frame)
            }
        }
    }

    fun hasFreshSiblingSnapshot(): Boolean = lastSiblingsRefreshMs > 0L && System.currentTimeMillis() - lastSiblingsRefreshMs in 0L..15_000L

    suspend fun getSiblingTargets(context: Context): List<Pair<String, ByteArray>> {
        val now = System.currentTimeMillis()
        if (cachedSiblings.isEmpty() || now - lastSiblingsRefreshMs > 15_000L) {
            refreshSiblings(context, force = false)
        }
        return if (System.currentTimeMillis() - lastSiblingsRefreshMs in 0L..15_000L) cachedSiblings else emptyList()
    }

    suspend fun refreshSiblings(context: Context, force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastSiblingsRefreshMs < 5_000L) return
        val creds = loadCredentials(context) ?: return
        val snapshot = DeviceLinkCoordinator.fetchDevicesSnapshot(context).getOrNull() ?: return
        val keys = verifiedDeviceKeys(context, creds.publicId) ?: return
        val siblings = snapshot.devices.mapNotNull { dev ->
            if (!keys.optString(dev.deviceIdHex.lowercase()).equals(dev.ed25519VkHex, true)) return@mapNotNull null
            if (dev.revoked || dev.deviceIdHex.equals(creds.deviceId, ignoreCase = true)) {
                null
            } else {
                val edPub = runCatching { KeyGenerator.hexToBytes(dev.ed25519VkHex) }.getOrNull()
                if (edPub != null && edPub.size == 32) {
                    dev.deviceIdHex.lowercase() to edPub
                } else null
            }
        }
        if (loadCredentials(context)?.publicId != creds.publicId) return
        cachedSiblings = siblings
        cachedDraftAllowedSiblingIds = snapshot.devices
            .filter { !it.revoked && !it.deviceIdHex.equals(creds.deviceId, ignoreCase = true) }
            .filter { dev ->
                val pendingPol = com.anongram.app.features.settings.devices.remote.data.PendingDevicePolicyQueue
                    .getPendingPolicy(context, creds.publicId, dev.deviceIdHex)
                dev.role.equals("master", ignoreCase = true) ||
                    (pendingPol?.canSyncDrafts ?: dev.policy.canSyncDrafts)
            }
            .map { it.deviceIdHex.lowercase() }
            .toSet()
        lastSiblingsRefreshMs = System.currentTimeMillis()
    }


    suspend fun isDraftSyncAllowed(context: Context, senderDeviceId: String): Boolean {
        if (cachedDraftAllowedSiblingIds.isEmpty()) {
            refreshSiblings(context, force = false)
        }
        return senderDeviceId in cachedDraftAllowedSiblingIds
    }

    fun reset() {
        cachedSiblings = emptyList()
        cachedDraftAllowedSiblingIds = emptySet()
        draftSyncJobs.values.forEach { it.cancel() }
        draftSyncJobs.clear()
        lastSiblingsRefreshMs = 0L
    }
}
