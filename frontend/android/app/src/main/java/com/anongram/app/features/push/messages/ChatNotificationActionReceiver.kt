package com.anongram.app.features.push.messages

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.chats.group.data.DbGroupRepository
import com.anongram.app.features.chats.messages.data.canSendGroupContent
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.MessageDirection
import com.anongram.app.features.chats.messages.domain.MessageStatus
import com.anongram.app.features.chats.user_profile.data.BlockedUsersStore
import com.anongram.app.features.settings.notifications.data.NotificationPreview
import com.anongram.app.features.transfer.MultiDeviceChatSyncManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class ChatNotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val isDismiss = action == ChatNotificationIntents.DISMISS || action == ChatNotificationIntents.DISMISS_GROUP
        if (!isDismiss && action != ChatNotificationIntents.REPLY && action != ChatNotificationIntents.READ) return
        val (token, revision) = intent.data?.takeIf { it.scheme == ChatNotificationIntents.SCHEME }
            ?.pathSegments?.takeIf { it.size == 2 } ?: return
        val text = if (action == ChatNotificationIntents.REPLY) {
            RemoteInput.getResultsFromIntent(intent)?.getCharSequence(ChatNotificationIntents.INPUT)
                ?.toString()?.trim()?.take(4096)?.takeIf { it.isNotEmpty() } ?: return
        } else null
        val pending = goAsync()
        val app = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (!isDismiss && app.getSystemService(KeyguardManager::class.java)?.isDeviceLocked != false) return@launch
                val account = AnonGramEncryptedDb.normalizeScope(KeystoreVault(app).loadIdentity()?.publicId)
                if (account == "default") return@launch
                AnonGramEncryptedDb.initializeNotificationScope(app, account)
                if (AnonGramEncryptedDb.activeAccountScope != account) return@launch
                if (!AnonGramEncryptedDb.isUnlocked()) {
                    runCatching { AnonGramEncryptedDb.ensureOpenWithoutPasscode(app) }
                }
                when (action) {
                    ChatNotificationIntents.DISMISS -> ChatMessageNotifications.dismiss(app, token, revision)
                    ChatNotificationIntents.DISMISS_GROUP -> ChatMessageNotifications.dismissGroup(app, token)
                    else -> applyChatAction(app, token, revision, text)
                }
            } finally {
                pending.finish()
            }
        }
    }

    private fun applyChatAction(app: Context, token: String, revision: String, text: String?) {
        val event = AnonGramEncryptedDb.scopeStateFlow.value
        AnonGramEncryptedDb.withNotificationSession(event) {
            val thread = ChatNotificationThreads.get(token)
                ?.takeIf { if (text == null) it.revision == revision else it.replySession == revision }
                ?: return@withNotificationSession
            val meta = ChatsDbDao.loadAllChatMeta()[thread.chatId]
                ?.takeUnless { it.isDeleted } ?: return@withNotificationSession
            if (ChatMessageNotifications.preview(app, meta) == NotificationPreview.GENERIC ||
                (meta.chatType != "group" && BlockedUsersStore.isBlocked(meta.fingerprint))
            ) return@withNotificationSession
            val incoming = ChatsDbDao.loadMessage(meta.chatId, thread.messageId)
                ?.takeIf { it.direction == MessageDirection.INCOMING && it.isUnread }
                ?: return@withNotificationSession

            if (text == null) {
                val unread = ChatsDbDao.loadUnreadMessages(meta.chatId, Int.MAX_VALUE, incoming.epochMs)
                if (unread.none { it.id == incoming.id } ||
                    !MultiDeviceChatSyncManager.queueNotificationReadReceipts(app, meta, unread)
                ) return@withNotificationSession
                ChatsDbDao.markChatReadUpTo(meta.chatId, incoming.epochMs)
                MultiDeviceChatSyncManager.publishChatReadSync(listOf(meta.chatId), incoming.epochMs)
                MultiDeviceChatSyncManager.sendPeerReadReceipt(meta.chatId, incoming.id, unread.map { it.id })
                ChatMessageNotifications.discardIfRead(app, meta.chatId)
                return@withNotificationSession
            }

            if (meta.chatType == "group" && DbGroupRepository.groupsFlow.value[meta.chatId] == null) {
                return@withNotificationSession
            }
            if (!canSendGroupContent(meta.chatId, text, null)) return@withNotificationSession
            val response = ChatMessage(
                id = "out_notification_$revision",
                direction = MessageDirection.OUTGOING,
                text = text,
                epochMs = System.currentTimeMillis(),
                status = MessageStatus.SENDING,
                replyToId = incoming.id
            )
            if (ChatsDbDao.hasMessageInChat(meta.chatId, response.id) ||
                !ChatsDbDao.upsertMessage(meta.chatId, response)) return@withNotificationSession
            ChatsDbDao.upsertChatMeta(meta.copy(lastPreview = text, lastTs = response.epochMs))
            MultiDeviceChatSyncManager.publishMessageUpsert(meta.chatId, response)
            ChatMessageNotifications.recordReply(app, token, thread, response.id)
        }
    }
}
