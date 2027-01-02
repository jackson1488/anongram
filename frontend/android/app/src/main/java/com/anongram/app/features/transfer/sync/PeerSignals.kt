package com.anongram.app.features.transfer.sync

import android.content.Context
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.features.chats.group.data.DbGroupRepository
import com.anongram.app.features.contacts.data.InMemoryContactRepository
import com.anongram.app.features.transfer.MultiDeviceChatSyncManager.PeerReadReceiptEvent
import com.anongram.app.features.transfer.RelayWsSyncClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** Typing indicators and read receipts shared by the two receive paths. */
internal class PeerSignals(
    private val syncScope: CoroutineScope,
    private val directory: DeviceDirectory,
    private val currentClient: () -> RelayWsSyncClient?,
    private val currentContext: () -> Context?
) {
    private val _peerTypingFlow = kotlinx.coroutines.flow.MutableSharedFlow<Triple<String, Boolean, String?>>(extraBufferCapacity = 32)
    val peerTypingFlow: kotlinx.coroutines.flow.SharedFlow<Triple<String, Boolean, String?>> = _peerTypingFlow

    private val _typingPeers = kotlinx.coroutines.flow.MutableStateFlow<Map<String, String>>(emptyMap())
    val typingPeers: kotlinx.coroutines.flow.StateFlow<Map<String, String>> = _typingPeers
    private val typingClearJobs = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Job>()

    private val _peerReadFlow = kotlinx.coroutines.flow.MutableSharedFlow<PeerReadReceiptEvent>(extraBufferCapacity = 32)
    val peerReadFlow: kotlinx.coroutines.flow.SharedFlow<PeerReadReceiptEvent> = _peerReadFlow

    private val lastTypingSent = java.util.concurrent.ConcurrentHashMap<String, Pair<Boolean, Long>>()

    fun sendPeerTyping(targetPublicId: String, isTyping: Boolean, activity: String = "") {
        val cleanId = targetPublicId.trim().lowercase().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x")
        if (cleanId.isBlank() || cleanId == "0") return
        val client = currentClient() ?: return
        // Один сигнал на чат: повтор "печатает" не чаще раз в 2.5 с, "перестал" — один раз.
        // Статусы разных чатов независимы, поэтому можно печатать в нескольких чатах сразу.
        val now = System.currentTimeMillis()
        val prev = lastTypingSent[cleanId]
        if (isTyping) {
            if (prev != null && prev.first && now - prev.second < 2_500L) return
        } else {
            if (prev != null && !prev.first) return
        }
        lastTypingSent[cleanId] = isTyping to now
        client.enqueueJson(
            JSONObject().apply {
                put("type", "typing")
                put("to", cleanId)
                put("isTyping", isTyping)
                if (activity.isNotBlank()) put("activity", activity)
            }
        )
    }

    fun sendPeerReadReceipt(
        targetPublicId: String,
        lastReadId: String,
        readIds: List<String> = emptyList()
    ) {
        val policy = com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.state.value
        if (!policy.readReceiptsEnabled) {
            return
        }
        val cleanId = targetPublicId.trim().lowercase().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x")
        if (cleanId.isBlank() || cleanId == "0") return
        val isGroup = com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value.containsKey(cleanId) ||
            ChatsDbDao.loadAllChatMeta()[cleanId]?.chatType?.startsWith("group", ignoreCase = true) == true
        if (policy.hideReadTime && !isGroup) {
            val isContact = InMemoryContactRepository.findByKeyOrId(cleanId) != null
            if (!com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.isAllowedForPeer(
                    com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.LAST_SEEN,
                    cleanId,
                    isContact
                )
            ) return
        }
        val client = currentClient() ?: return
        val effectiveIds = buildList {
            readIds.forEach { id ->
                val clean = id.trim()
                if (clean.isNotEmpty() && clean !in this) add(clean)
            }
            val cleanLast = lastReadId.trim()
            if (cleanLast.isNotEmpty() && cleanLast !in this) add(cleanLast)
        }.takeLast(150)
        if (effectiveIds.isEmpty()) return
        val idsArr = JSONArray().apply { effectiveIds.forEach { put(it) } }
        client.enqueueJson(
            JSONObject().apply {
                put("type", "read_receipt")
                put("to", cleanId)
                if (isGroup) put("groupId", cleanId)
                put("lastReadId", effectiveIds.last())
                put("readIds", idsArr)
                put("readAt", System.currentTimeMillis() / 1000L)
            }
        )
    }

    fun applyTyping(envelope: JSONObject) {
        val from = envelope.optString("from", "").trim().lowercase()
        val vk = envelope.optString("fromMasterVkHex", "").trim().lowercase()
        val groupId = envelope.optString("groupId", "").trim()
        if (from.isNotBlank() &&
            !com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.isBlocked(from, vk)
        ) {
            if (vk.isNotBlank()) {
                com.anongram.app.features.chats.direct.PeerPresenceStore.registerAlias(from, vk)
            }
            com.anongram.app.features.chats.direct.PeerPresenceStore.markActive(from, masterVkHex = vk)
            val isTyping = envelope.optBoolean("isTyping", true)
            val activity = envelope.optString("activity", "").ifBlank { null }
            val chatKey = if (groupId.isNotBlank()) groupId else from
            typingClearJobs.remove(chatKey)?.cancel()
            if (isTyping) {
                val label = activity ?: "typing"
                _typingPeers.value = _typingPeers.value.toMutableMap().apply {
                    put(chatKey, label)
                    if (groupId.isBlank() && vk.isNotBlank()) put(vk, label)
                }
                typingClearJobs[chatKey] = syncScope.launch {
                    kotlinx.coroutines.delay(2400L)
                    _typingPeers.value = _typingPeers.value.toMutableMap().apply {
                        remove(chatKey)
                        if (groupId.isBlank() && vk.isNotBlank()) remove(vk)
                    }
                }
            } else {
                _typingPeers.value = _typingPeers.value.toMutableMap().apply {
                    remove(chatKey)
                    if (groupId.isBlank() && vk.isNotBlank()) remove(vk)
                }
            }
            val emitActivity = if (groupId.isNotBlank()) "group_from:$from|${activity.orEmpty()}" else activity
            _peerTypingFlow.tryEmit(Triple(chatKey, isTyping, emitActivity))
        }
    }

    fun applyReadReceipt(envelope: JSONObject) {
        val from = envelope.optString("from", "").trim().lowercase()
        val vk = envelope.optString("fromMasterVkHex", "").trim().lowercase()
        val groupId = envelope.optString("groupId", "").trim().lowercase()
        val myId = currentContext()?.let { runCatching { directory.loadCredentials(it)?.publicId?.trim()?.lowercase() }.getOrNull() }.orEmpty()
        if (from.isNotBlank() &&
            from != myId &&
            !com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.isBlocked(from, vk)
        ) {
            if (vk.isNotBlank()) {
                com.anongram.app.features.chats.direct.PeerPresenceStore.registerAlias(from, vk)
            }
            com.anongram.app.features.chats.direct.PeerPresenceStore.markActive(from, masterVkHex = vk)
            if (groupId.isNotBlank() || com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.state.value.readReceiptsEnabled) {
                val lastReadId = envelope.optString("lastReadId", "").trim()
                val idsArr = envelope.optJSONArray("readIds")
                val readIds = buildList {
                    if (idsArr != null) {
                        for (i in 0 until idsArr.length()) {
                            val id = idsArr.optString(i, "").trim()
                            if (id.isNotEmpty() && id !in this) add(id)
                        }
                    }
                    if (lastReadId.isNotEmpty() && lastReadId !in this) {
                        add(lastReadId)
                    }
                }
                if (readIds.isNotEmpty()) {
                    _peerReadFlow.tryEmit(PeerReadReceiptEvent(from, readIds, lastReadId, groupId))
                    syncScope.launch {
                        if (AnonGramEncryptedDb.isUnlocked()) {
                            ChatsDbDao.markOutgoingMessagesReadByPeer(from, vk, readIds, lastReadId, groupId)
                        }
                    }
                }
            }
        }
    }

    fun emitReadReceipt(event: PeerReadReceiptEvent) {
        _peerReadFlow.tryEmit(event)
    }
}
