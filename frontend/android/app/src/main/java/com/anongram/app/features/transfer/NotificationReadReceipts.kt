package com.anongram.app.features.transfer

import android.content.Context
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.PersistedChatMeta
import com.anongram.app.features.contacts.data.InMemoryContactRepository
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.user_profile.data.BlockedUsersStore
import com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore
import com.anongram.app.features.settings.privacy.data.PrivacyRuleKey
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal object NotificationReadReceipts {
    const val KIND = "peer_read_receipt_v1"
    const val MAX_IDS = 150
    const val ID_PREFIX = "notification_read_"

    fun relayAccepted(response: JSONObject, expectedDevices: Int): Boolean =
        expectedDevices > 0 &&
            response.optInt("deliveredCount").toLong() + response.optInt("queuedCount") >= expectedDevices

    fun enqueue(
        context: Context,
        publicId: String,
        chat: PersistedChatMeta,
        peerId: String?,
        messages: List<ChatMessage>
    ): Boolean {
        val policy = PrivacyPolicyStore.state.value
        if (!policy.readReceiptsEnabled) return true
        val group = chat.chatType == "group"
        if (!group && peerId == null) return true
        if (!group && policy.hideReadTime && !PrivacyPolicyStore.isAllowedForPeer(
                PrivacyRuleKey.LAST_SEEN, requireNotNull(peerId),
                InMemoryContactRepository.findByKeyOrId(peerId) != null
            )
        ) return true

        val byRecipient = messages.groupBy { message ->
            if (message.isSystemEvent) null else if (group) message.senderId?.trim()?.lowercase() else peerId
        }

        val account = AnonGramEncryptedDb.normalizeScope(publicId)
        val now = System.currentTimeMillis()
        val items = byRecipient.flatMap { (recipient, unread) ->
            if (recipient.isNullOrBlank() || recipient == publicId ||
                !recipient.matches(Regex("[0-9a-f]{32,64}")) || BlockedUsersStore.isBlocked(recipient)
            ) return@flatMap emptyList()

            unread.map { it.id }.distinct().chunked(MAX_IDS).map { ids ->
                val body = JSONObject()
                    .put("kind", KIND)
                    .put("_deliveryRoute", "peer")
                    .put("readIds", JSONArray(ids))
                if (group) body.put("receiptGroupId", chat.chatId)
                val key = "$publicId|${chat.chatId}|$recipient|${JSONArray(ids)}"
                PendingOutboxStore.PendingOutboxItem(
                    accountScope = account,
                    senderPublicId = publicId,
                    chatId = chat.chatId,
                    messageId = ID_PREFIX + UUID.nameUUIDFromBytes(key.toByteArray(Charsets.UTF_8)),
                    peerPublicId = recipient,
                    baseBodyJson = body.toString(),
                    createdAtMs = now
                )
            }
        }
        if (items.isEmpty()) return true
        if (!PendingOutboxStore.enqueueReadReceipts(context, items)) return false
        AnonBackgroundSyncScheduler.enqueueImmediate(context)
        MultiDeviceChatSyncManager.flushPendingOutboxNow(context)
        return true
    }
}
