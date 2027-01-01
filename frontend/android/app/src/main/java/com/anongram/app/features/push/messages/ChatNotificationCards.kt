package com.anongram.app.features.push.messages

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.graphics.drawable.IconCompat
import com.anongram.app.R
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.PersistedChatMeta
import com.anongram.app.core.theme.PerChatThemeStore
import com.anongram.app.core.theme.SharedPrefsThemeRepository
import com.anongram.app.core.theme.ThemeController
import com.anongram.app.core.theme.ThemePaletteEngine
import com.anongram.app.features.chats.direct.PeerPresenceStore
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.MessageDirection
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import com.anongram.app.features.settings.notifications.data.NotificationPreview
import com.anongram.app.features.settings.notifications.i18n.NotificationsI18n
import com.anongram.app.features.transfer.EphemeralMediaDescriptor

internal object ChatNotificationCards {
    const val GROUP = "anongram.notification.conversations"
    const val SUMMARY_TAG = "anongram.notification.summary"
    const val REPLY_STATUS = "anongram.notification.replyStatus"

    fun chat(
        context: Context,
        token: String,
        thread: ChatNotificationThreads.Thread,
        meta: PersistedChatMeta,
        messages: List<ChatMessage>,
        channelId: String,
        preview: NotificationPreview,
        grouped: Boolean,
        silent: Boolean,
        media: List<EphemeralMediaDescriptor> = emptyList(),
        testActions: Pair<NotificationCompat.Action, NotificationCompat.Action>? = null,
        testPicture: Bitmap? = null,
        testGroup: String? = null,
        testDismiss: PendingIntent? = null,
        updateExisting: Boolean = false
    ): Notification {
        val strings = NotificationsI18n.forContext(context)
        val open = if (testActions == null) ChatNotificationIntents.openChat(context, token) else null
        val generic = preview == NotificationPreview.GENERIC
        val title = if (generic) strings.newMessage else meta.title
        val latest = messages.lastOrNull()
        val time = latest?.epochMs ?: thread.receivedAt
        val group = meta.chatType == "group"
        val theme = theme(context, meta.chatId)
        val card = base(context, channelId, time, open)
            .setContentTitle(title)
            .setColor(theme.accent.toArgb())
            .setPublicVersion(base(context, channelId, time, open).setContentTitle(strings.newMessage).build())
            .setSilent(silent && !updateExisting)
            .setOnlyAlertOnce(updateExisting)
            .setPriority(if (silent && !updateExisting) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_DEFAULT)
        card.setDeleteIntent(testDismiss ?: ChatNotificationIntents.dismiss(context, token, thread.revision))
        if (grouped) card.setGroup(testGroup ?: GROUP)
            .setSortKey((Long.MAX_VALUE - thread.receivedAt.coerceAtLeast(0L)).toString().padStart(19, '0') + token)
        if (generic) {
            ChatNotificationShortcuts.remove(context, listOf(token))
            return card.build()
        }

        val visibleMessages = if (preview == NotificationPreview.FULL) messages else emptyList()
        val chatHidesAvatar = !group && PeerPresenceStore.getPeerState(meta.fingerprint, meta.fingerprint).peerHidesAvatar
        val avatar = ChatNotificationImages.avatar(title, meta.avatarUri.takeUnless { chatHidesAvatar }, theme)
        val chatIcon = IconCompat.createWithBitmap(avatar)
        val person = Person.Builder().setName(title).setKey(token).setIcon(chatIcon).build()
        val groupSenders = mutableMapOf<String, Person>()
        fun senderFor(message: ChatMessage): Person? {
            if (message.direction == MessageDirection.OUTGOING) return null
            if (!group) return person
            val peer = message.senderId?.let { PeerPresenceStore.getPeerState(it) }
            val name = message.senderName?.takeUnless(String::isBlank)
                ?: peer?.displayName?.takeUnless(String::isBlank) ?: return person
            val senderKey = message.senderId ?: name
            return groupSenders.getOrPut(senderKey) {
                val spec = (message.senderAvatarUri ?: peer?.avatarSpec).takeUnless { peer?.peerHidesAvatar == true }
                val senderAvatar = ChatNotificationImages.avatar(name, spec, theme)
                Person.Builder().setName(name)
                    .setKey(ChatNotificationThreads.token("sender/$token/$senderKey"))
                    .setIcon(IconCompat.createWithBitmap(senderAvatar)).build()
            }
        }

        val me = Person.Builder().setName(strings.you).build()
        val style = NotificationCompat.MessagingStyle(me).setGroupConversation(group)
        if (group) style.setConversationTitle(title)
        fun pictureFor(message: ChatMessage): Bitmap? {
            return if (testPicture != null && (message.attachment is MessageAttachment.Photo ||
                message.attachment is MessageAttachment.MediaAlbum)) {
                testPicture
            } else ChatNotificationImages.picture(message.attachment, media)
        }

        val singlePhoto = visibleMessages.singleOrNull()?.takeIf { message ->
            !group && (message.attachment as? MessageAttachment.Photo)?.let { !it.isVideo && !it.hasSpoiler } == true
        }?.let(::pictureFor)
        val pictures = if (singlePhoto != null) emptyMap() else visibleMessages.asReversed().asSequence()
            .mapNotNull { message ->
                pictureFor(message)?.let { NotificationThumbnailProvider.add(context, it) }?.let { message.id to it }
            }.take(3).toMap()
        for (message in visibleMessages) {
            val item = NotificationCompat.MessagingStyle.Message(
                ChatNotificationContent.line(message, strings, group, hasPicture = message.id in pictures),
                message.epochMs, senderFor(message)
            )
            pictures[message.id]?.let { item.setData(NotificationThumbnailProvider.MIME, it) }
            style.addMessage(item)
        }
        if (visibleMessages.isEmpty()) style.addMessage(strings.newMessage, time, person)

        val ownGroupReply = group && visibleMessages.lastOrNull()?.direction == MessageDirection.OUTGOING
        val collapsedText = visibleMessages.lastOrNull()?.let { message ->
            val text = ChatNotificationContent.line(message, strings, group, hasPicture = singlePhoto != null)
                .replace('\n', ' ')
            val sender = senderFor(message)
            when {
                ownGroupReply -> strings.senderPreview(strings.you, text)
                group && sender != null && sender !== person -> strings.senderPreview(sender.name.toString(), text)
                else -> text
            }
        } ?: strings.newMessage
        if (!ownGroupReply) {
            ChatNotificationShortcuts.publish(
                context, token, person, chatIcon, title.hashCode() * 31 + meta.avatarUri.hashCode(), testActions != null
            )?.let(card::setShortcutId)
            card.setLargeIcon(avatar)
        }
        card.setContentText(collapsedText)
            .setSubText(ChatNotificationAge.subText(time, meta.unreadCount))
            .setNumber(meta.unreadCount)
            .addAction(testActions?.first ?: ChatNotificationIntents.reply(context, token, thread.replySession, strings.reply, strings.replyHere))
            .addAction(testActions?.second ?: ChatNotificationIntents.read(context, token, thread.revision, strings.markRead))
        card.setStyle(if (singlePhoto != null) {
            NotificationCompat.BigPictureStyle().bigPicture(singlePhoto).setSummaryText(collapsedText)
        } else style)
        return card.build().also {
            it.extras.putInt(ChatNotificationAge.COUNT, meta.unreadCount)
            if (group) {
                it.extras.putCharSequence(Notification.EXTRA_TEXT, collapsedText)
                it.extras.putString(REPLY_STATUS, replyStatus(visibleMessages))
            }
        }
    }

    fun replyStatus(messages: List<ChatMessage>): String =
        messages.filter { it.direction == MessageDirection.OUTGOING }
            .joinToString(separator = "|") { "${it.id}:${it.status.name}" }

    fun summary(context: Context, channelId: String, newest: Long, unreadCount: Int, detailed: Boolean,
        testGroup: String? = null, testDismiss: PendingIntent? = null): Notification {
        val strings = NotificationsI18n.forContext(context)
        val title = if (detailed) strings.notificationSummary else strings.newMessage
        val card = base(context, channelId, newest, if (testGroup == null) ChatNotificationIntents.openList(context) else null)
            .setContentTitle(title)
            .setNumber(if (detailed) unreadCount else 0)
            .setColor(theme(context, null).accent.toArgb())
            .setGroup(testGroup ?: GROUP)
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setSilent(true)
            .setOnlyAlertOnce(true)
        card.setDeleteIntent(testDismiss ?: ChatNotificationIntents.dismissGroup(context))
        return card.build()
    }

    fun redacted(context: Context, posted: Notification, token: String, revision: String): Notification {
        val card = base(context, ChatNotificationChannels.quiet(context).id, posted.`when`, posted.contentIntent)
            .setContentTitle(NotificationsI18n.forContext(context).newMessage)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setDeleteIntent(ChatNotificationIntents.dismiss(context, token, revision))
        if (posted.group == GROUP) card.setGroup(GROUP)
        return card.build()
    }

    private fun base(context: Context, channel: String, time: Long, openIntent: PendingIntent?) =
        NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notif_shield)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setShowWhen(true)
            .setWhen(time.coerceIn(1L, System.currentTimeMillis()))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(openIntent)

    internal fun theme(context: Context, chatId: String?): com.anongram.app.core.theme.AnonGramScheme {
        val scope = AnonGramEncryptedDb.scopeStateFlow.value
        val spec = PerChatThemeStore.state.value.takeIf { it.isReadyFor(scope) }?.themes?.get(chatId)
        if (spec != null) return ThemePaletteEngine.buildScheme("notification", "", spec)
        val isDark = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        return ThemeController(SharedPrefsThemeRepository(context), isDark).scheme.value
    }

}
