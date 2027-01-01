package com.anongram.app.features.push.messages

import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationManagerCompat
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.core.db.schema.chats.PersistedChatMeta
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.chats.group.data.DbGroupRepository
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.settings.notifications.data.ChatNotificationSettings
import com.anongram.app.features.settings.notifications.data.NotificationDelivery
import com.anongram.app.features.settings.notifications.data.NotificationPreview
import com.anongram.app.features.transfer.EphemeralMediaDescriptor
import java.util.UUID

internal object ChatMessageNotifications {
    const val TAG_PREFIX = "anongram.chat."
    const val ID = 1
    const val BURST_WINDOW_MS = 2_500L
    const val PENDING_PREVIEW = "anongram.notification.pending_preview"
    private const val REVISION = "anongram.notification.revision"

    fun playMode(context: Context, meta: PersistedChatMeta): NotificationDelivery {
        val group = meta.chatType == "group"
        val settings = if (group) DbGroupRepository.groupsFlow.value[meta.chatId] else null
        if (!ChatNotificationSettings.isEnabled(context) || meta.isDeleted || settings?.isMuted == true ||
            settings?.viewerBanned == true || meta.mutedUntilMs?.let { it == 0L || it > System.currentTimeMillis() } == true
        ) return NotificationDelivery.OFF
        val default = if (ChatNotificationSettings.isCategoryEnabled(context, group)) {
            ChatNotificationSettings.get(context).delivery
        } else NotificationDelivery.OFF
        return ChatNotificationSettings.effectiveDelivery(
            ChatNotificationSettings.get(context).copy(delivery = default),
            ChatNotificationSettings.get(context, meta.chatId)
        )
    }

    fun allowsPreview(context: Context, meta: PersistedChatMeta): Boolean {
        if (meta.chatType != "group") return true
        val group = DbGroupRepository.groupsFlow.value[meta.chatId] ?: return false
        val viewer = KeystoreVault(context).loadIdentity()?.publicId ?: return false
        val permissions = DbGroupRepository.effectivePermissionsFor(group, viewer)
        return !group.viewerBanned && !group.protectContent && !group.permissions.blockScreenshots &&
            !group.permissions.restrictCopyForward && !permissions.blockScreenshots && !permissions.restrictCopyForward
    }

    fun preview(context: Context, meta: PersistedChatMeta): NotificationPreview =
        if (!allowsPreview(context, meta)) NotificationPreview.GENERIC else ChatNotificationSettings.preview(
            ChatNotificationSettings.get(context).preview,
            ChatNotificationSettings.get(context, meta.chatId).preview
        )

    fun post(
        context: Context,
        meta: PersistedChatMeta,
        message: ChatMessage,
        media: List<EphemeralMediaDescriptor>
    ): Boolean {
        val event = AnonGramEncryptedDb.scopeStateFlow.value
        if (!event.unlocked || !message.isUnread || !NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        return AnonGramEncryptedDb.withNotificationSession(event) {
            if (playMode(context, meta) == NotificationDelivery.OFF ||
                ChatNotificationChannels.resolve(context, meta.chatId).importance == NotificationManager.IMPORTANCE_NONE ||
                ChatsDbDao.loadMessage(meta.chatId, message.id)?.isUnread != true
            ) return@withNotificationSession false

            val token = ChatNotificationThreads.token(meta.chatId)
            val previous = ChatNotificationThreads.get(token)
            val time = message.epochMs.coerceIn(1L, System.currentTimeMillis())
            val isLatest = previous == null || previous.receivedAt <= time
            val revision = UUID.randomUUID().toString()
            val thread = ChatNotificationThreads.Thread(
                meta.chatId, if (isLatest) message.id else checkNotNull(previous).messageId,
                revision, maxOf(time, previous?.receivedAt ?: 0L),
                previous?.replies.orEmpty(), previous?.replySession ?: revision
            )
            ChatNotificationThreads.put(token, thread)
            val posted = render(context, change = token, alert = true, media = media)
            if (posted) com.anongram.app.features.push.wake.PushTiming.mark("notification_posted")
            val minutes = ChatNotificationSettings.get(context, meta.chatId).reminderMinutes
                ?: ChatNotificationSettings.get(context).reminderMinutes ?: 0
            ChatNotificationReminder.enqueue(context, token, thread.revision, minutes.takeIf {
                posted && playMode(context, meta) == NotificationDelivery.ALERT && preview(context, meta) != NotificationPreview.GENERIC
            } ?: 0)
            if (posted && preview(context, meta) != NotificationPreview.GENERIC) {
                ChatNotificationAge.schedule(context, replace = true, newCardTime = thread.receivedAt)
            }
            posted
        } ?: false
    }

    fun recordReply(context: Context, token: String, thread: ChatNotificationThreads.Thread, messageId: String) {
        ChatNotificationThreads.put(token, thread.copy(
            revision = UUID.randomUUID().toString(),
            replySession = UUID.randomUUID().toString(),
            replies = (thread.replies + messageId).takeLast(ChatNotificationThreads.MAX_MESSAGES)
        ))
        ChatNotificationReminder.enqueue(context, token, "", 0)
        render(context, change = token)
        ChatNotificationAge.schedule(context, replace = true, newCardTime = System.currentTimeMillis())
    }

    fun discardIfRead(context: Context, chatId: String) {
        val event = AnonGramEncryptedDb.scopeStateFlow.value
        AnonGramEncryptedDb.withNotificationSession(event) {
            val token = ChatNotificationThreads.token(chatId)
            val thread = ChatNotificationThreads.get(token) ?: return@withNotificationSession
            if (ChatsDbDao.loadMessage(chatId, thread.messageId)?.isUnread == true) {
                if (thread.replies.isNotEmpty()) refreshReplyStatus(context, token, thread)
                return@withNotificationSession
            }
            val latest = ChatsDbDao.loadUnreadMessages(chatId, 1).lastOrNull()
            if (latest == null) {
                removeThread(context, token)
                render(context)
            } else {
                ChatNotificationThreads.put(token, thread.copy(
                    messageId = latest.id, receivedAt = latest.epochMs.coerceIn(1L, System.currentTimeMillis()),
                    revision = UUID.randomUUID().toString()
                ))
                render(context, change = token)
            }
        }
    }

    private fun refreshReplyStatus(context: Context, token: String, thread: ChatNotificationThreads.Thread) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val previous = manager.activeNotifications.firstOrNull { it.tag == TAG_PREFIX + token }
            ?.notification?.extras?.getString(ChatNotificationCards.REPLY_STATUS) ?: return
        val replies = thread.replies.mapNotNull { ChatsDbDao.loadMessage(thread.chatId, it) }
        if (ChatNotificationCards.replyStatus(replies) != previous) render(context, change = token)
    }

    fun dismiss(context: Context, token: String, revision: String) {
        val event = AnonGramEncryptedDb.scopeStateFlow.value
        val handled = AnonGramEncryptedDb.withNotificationSession(event) {
            if (ChatNotificationThreads.get(token)?.revision == revision) {
                removeThread(context, token)
                render(context)
            }
            true
        }
        if (handled == null && event.scope == AnonGramEncryptedDb.activeAccountScope) {
            ChatNotificationThreads.deferDismissal(context, token, revision)
        }
    }

    fun dismissGroup(context: Context, token: String) {
        if (token != ChatNotificationIntents.listToken()) return
        val event = AnonGramEncryptedDb.scopeStateFlow.value
        val handled = AnonGramEncryptedDb.withNotificationSession(event) {
            ChatNotificationThreads.all().keys.forEach { removeThread(context, it) }
            render(context)
            true
        }
        if (handled == null && event.scope == AnonGramEncryptedDb.activeAccountScope) {
            ChatNotificationThreads.deferDismissal(context, token, "group")
        }
    }

    private fun removeThread(context: Context, token: String) {
        ChatNotificationThreads.remove(token)
        ChatNotificationShortcuts.remove(context, listOf(token))
        context.getSystemService(NotificationManager::class.java)?.cancel(TAG_PREFIX + token, ID)
        ChatNotificationReminder.enqueue(context, token, "", 0)
    }

    fun refreshChat(context: Context, chatId: String) {
        val event = AnonGramEncryptedDb.scopeStateFlow.value
        AnonGramEncryptedDb.withNotificationSession(event) {
            val token = ChatNotificationThreads.token(chatId)
            if (ChatNotificationThreads.get(token) != null) render(context, change = token)
        }
    }

    fun refresh(context: Context) {
        val event = AnonGramEncryptedDb.scopeStateFlow.value
        AnonGramEncryptedDb.withNotificationSession(event) {
            val pending = ChatNotificationThreads.takeDismissals(context)
            if (pending[ChatNotificationIntents.listToken()] == "group") {
                ChatNotificationThreads.all().keys.forEach { removeThread(context, it) }
            } else {
                for ((token, revision) in pending) {
                    if (ChatNotificationThreads.get(token)?.revision == revision) removeThread(context, token)
                }
            }
            render(context, rebuild = true)
            ChatNotificationAge.schedule(context, replace = true)
        }
    }

    fun hideActive(context: Context, preserveGeneric: Boolean) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        NotificationThumbnailProvider.clear()
        com.anongram.app.features.push.testing.NotificationTestRunner.clear(context)
        val active = manager.activeNotifications
        val children = active.filter { it.tag?.startsWith(TAG_PREFIX) == true }
        if (preserveGeneric && children.any { it.notification.group == ChatNotificationCards.GROUP }) {
            val quiet = ChatNotificationChannels.quiet(context)
            manager.notify(ChatNotificationCards.SUMMARY_TAG, ID,
                ChatNotificationCards.summary(context, quiet.id, System.currentTimeMillis(), 0, detailed = false))
        } else {
            manager.cancel(ChatNotificationCards.SUMMARY_TAG, ID)
        }
        ChatNotificationShortcuts.remove(context, children.mapNotNull { it.tag?.removePrefix(TAG_PREFIX) })
        for (posted in children) {
            val tag = posted.tag ?: continue
            val token = tag.removePrefix(TAG_PREFIX)
            ChatNotificationReminder.enqueue(context, token, "", 0)
            if (!preserveGeneric) {
                manager.cancel(tag, ID)
                continue
            }
            val revision = posted.notification.extras.getString(REVISION).orEmpty()
            val redacted = ChatNotificationCards.redacted(context, posted.notification, token, revision)
            redacted.extras.putString(REVISION, revision)
            manager.notify(tag, ID, redacted)
        }
    }

    private fun render(
        context: Context,
        change: String? = null,
        alert: Boolean = false,
        rebuild: Boolean = false,
        media: List<EphemeralMediaDescriptor> = emptyList()
    ): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        val threads = ChatNotificationThreads.all()
        val meta = ChatsDbDao.loadAllChatMeta()
        val eligible = threads.filterValues { thread ->
            val chat = meta[thread.chatId] ?: return@filterValues false
            playMode(context, chat) != NotificationDelivery.OFF &&
                ChatNotificationChannels.resolve(context, chat.chatId).importance != NotificationManager.IMPORTANCE_NONE
        }
        val visible = ChatNotificationThreads.newestFirst(eligible)
        val existing = manager.activeNotifications.filter { it.tag?.startsWith(TAG_PREFIX) == true }
            .associateBy { it.tag.orEmpty().removePrefix(TAG_PREFIX) }
        val removed = existing.keys - visible.toSet()
        for (token in removed) manager.cancel(TAG_PREFIX + token, ID)
        ChatNotificationShortcuts.remove(context, removed)

        val grouped = visible.size > 1
        if (grouped) {
            val detailed = visible.all { preview(context, meta.getValue(eligible.getValue(it).chatId)) != NotificationPreview.GENERIC }
            manager.notify(ChatNotificationCards.SUMMARY_TAG, ID, ChatNotificationCards.summary(
                context, ChatNotificationChannels.quiet(context).id, eligible.getValue(visible.first()).receivedAt,
                eligible.values.sumOf { meta.getValue(it.chatId).unreadCount }, detailed
            ))
        } else {
            manager.cancel(ChatNotificationCards.SUMMARY_TAG, ID)
        }

        for (token in visible.asReversed()) {
            val posted = existing[token]
            if (posted != null && token != change && !rebuild &&
                (posted.notification.group == ChatNotificationCards.GROUP) == grouped) continue

            val thread = eligible.getValue(token)
            val chat = meta.getValue(thread.chatId)
            val mode = playMode(context, chat)
            val channel = if (mode == NotificationDelivery.QUIET) ChatNotificationChannels.quiet(context)
                else ChatNotificationChannels.resolve(context, chat.chatId)
            val preview = preview(context, chat)
            val messages = if (preview == NotificationPreview.FULL) {
                val unread = ChatsDbDao.loadUnreadMessages(chat.chatId, ChatNotificationThreads.MAX_MESSAGES)
                val replies = thread.replies.mapNotNull { ChatsDbDao.loadMessage(chat.chatId, it) }
                (unread + replies).sortedWith(compareBy<ChatMessage> { it.epochMs }.thenBy { it.id })
                    .takeLast(ChatNotificationThreads.MAX_MESSAGES)
            } else emptyList()
            val card = ChatNotificationCards.chat(
                context, token, thread, chat, messages, channel.id, preview, grouped,
                silent = !alert || token != change || mode == NotificationDelivery.QUIET,
                updateExisting = posted?.let { current ->
                    current.notification.channelId == channel.id && (!alert || token != change ||
                        mode == NotificationDelivery.QUIET || current.notification.extras.getBoolean(PENDING_PREVIEW) ||
                        System.currentTimeMillis() - current.postTime in 0L..BURST_WINDOW_MS)
                } == true,
                media = if (token == change && media.isNotEmpty()) media else if (preview == NotificationPreview.FULL) {
                    com.anongram.app.features.transfer.PendingMediaDownloadStore.listAll().filter { it.chatId == chat.chatId }
                } else emptyList()
            )
            card.extras.putString(REVISION, thread.revision)
            if (posted != null && posted.notification.channelId != channel.id) manager.cancel(TAG_PREFIX + token, ID)
            manager.notify(TAG_PREFIX + token, ID, card)
        }
        return change in visible
    }
}
