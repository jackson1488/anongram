package com.anongram.app.features.push.testing

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.core.db.schema.chats.PersistedChatMeta
import com.anongram.app.features.chats.direct.PeerPresenceStore
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import com.anongram.app.features.chats.messages.domain.MessageDirection
import com.anongram.app.features.chats.messages.domain.MessageStatus
import com.anongram.app.features.chats.user_profile.data.BlockedUsersStore
import com.anongram.app.features.push.messages.ChatNotificationCards
import com.anongram.app.features.push.messages.ChatNotificationChannels
import com.anongram.app.features.push.messages.ChatNotificationImages
import com.anongram.app.features.push.messages.ChatNotificationShortcuts
import com.anongram.app.features.push.messages.ChatNotificationThreads
import com.anongram.app.features.settings.dev.data.DevModeStore
import com.anongram.app.features.settings.notifications.data.ChatNotificationSettings
import com.anongram.app.features.settings.notifications.data.NotificationPreview
import com.anongram.app.features.settings.notifications.i18n.NotificationsI18n
import com.anongram.app.features.transfer.MultiDeviceChatSyncManager
import java.util.UUID

internal object NotificationTestRunner {
    private const val PREFIX = "anongram.notification.test."
    private const val TEST_GROUP = "anongram.notification.test.group"
    private const val INPUT = "test_reply"
    private const val REPLY = "test-notification-reply"
    private const val READ = "test-notification-read"
    private const val CLEAR = "test-notification-clear"
    private const val LOCKED_TAG = PREFIX + "pin"
    private const val FCM_TAG = PREFIX + "fcm"
    private const val FOREGROUND_TAG = PREFIX + "foreground"
    private const val ID = 2
    private val cards = linkedMapOf<String, Card>()

    private data class Card(
        val scope: AnonGramEncryptedDb.DbScopeEvent, val meta: PersistedChatMeta, val messages: List<ChatMessage>,
        val hidden: Boolean
    )

    suspend fun show(context: Context, scenario: NotificationTestScenario, profiles: List<NotificationTestProfiles.Profile>): Boolean {
        if (profiles.isEmpty() || !ChatNotificationSettings.isEnabled(context) ||
            !NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        val scope = AnonGramEncryptedDb.scopeStateFlow.value
        if (!scope.unlocked || !DevModeStore.isEnabled()) return false
        val strings = NotificationTestStrings.forContext(context)
        val count = scenario.chatCount
        val people = profiles.take(count).map { it to NotificationTestProfiles.fetchAvatar(context, it) }
        return AnonGramEncryptedDb.withNotificationSession(scope) {
            if (scenario == NotificationTestScenario.LOCKED_PIN) {
                val (profile, avatar) = people.first()
                return@withNotificationSession com.anongram.app.features.push.wake.LockedWakeNotification.show(
                    context, com.anongram.app.features.settings.notifications.data.NotificationDelivery.ALERT,
                    profile.title, avatar, strings.sample, LOCKED_TAG
                )
            }
            synchronized(this) {
                clear(context)
                populate(context, scenario, people, strings, scope, count)
            }
            true
        } ?: false
    }

    fun onTransportTestReceived(context: Context, foreground: Boolean) {
        DevModeStore.ensureInitialized(context)
        if (!DevModeStore.isEnabled()) return
        val strings = NotificationTestStrings.forContext(context)
        com.anongram.app.features.push.wake.LockedWakeNotification.show(
            context, com.anongram.app.features.settings.notifications.data.NotificationDelivery.ALERT,
            if (foreground) strings.foregroundChannel else strings.fcmChannel,
            null, if (foreground) strings.foregroundReceived else strings.fcmReceived,
            if (foreground) FOREGROUND_TAG else FCM_TAG
        )
    }

    private fun populate(context: Context, scenario: NotificationTestScenario,
        people: List<Pair<NotificationTestProfiles.Profile, String?>>, strings: NotificationTestStrings,
        scope: AnonGramEncryptedDb.DbScopeEvent, count: Int
    ) {
        val now = System.currentTimeMillis()
        for (index in 0 until count) {
            val (person, avatar) = people[index % people.size]
            val token = UUID.randomUUID().toString()
            val title = if (index < people.size) person.title else "${person.title} · ${index + 1}"
            val time = now - index * 1000L
            val messages = samples(scenario, strings, time, token)
            cards[token] = Card(scope, PersistedChatMeta(
                token, title.ifBlank { strings.sampleName }, "direct", person.id, "",
                time, messages.size, false, false, null, avatarUri = avatar
            ), messages, scenario == NotificationTestScenario.PRIVATE)
        }
        render(context)
    }

    fun sendThroughRelay(context: Context, profile: NotificationTestProfiles.Profile): Boolean {
        val scope = AnonGramEncryptedDb.scopeStateFlow.value
        return AnonGramEncryptedDb.withNotificationSession(scope) {
            if (!DevModeStore.isEnabled() || BlockedUsersStore.isBlocked(profile.id)) return@withNotificationSession false
            val chat = ChatsDbDao.loadAllChatMeta().values.firstOrNull {
                it.chatType == "direct" && !it.isDeleted && PeerPresenceStore.matchesPeer(it.fingerprint, profile.id)
            } ?: return@withNotificationSession false
            val message = ChatMessage(
                id = "out_${UUID.randomUUID()}",
                direction = MessageDirection.OUTGOING,
                text = NotificationTestStrings.forContext(context).sample,
                epochMs = System.currentTimeMillis(),
                status = MessageStatus.SENDING
            )
            if (!ChatsDbDao.upsertMessage(chat.chatId, message)) return@withNotificationSession false
            ChatsDbDao.upsertChatMeta(chat.copy(lastPreview = message.text, lastTs = message.epochMs))
            MultiDeviceChatSyncManager.publishMessageUpsert(chat.chatId, message)
            true
        } ?: false
    }

    @Synchronized
    fun clear(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val active = manager.activeNotifications.filter { it.tag?.startsWith(PREFIX) == true }
        ChatNotificationShortcuts.remove(context, cards.keys + active.mapNotNull { it.tag?.removePrefix(PREFIX) })
        cards.clear()
        active.forEach { manager.cancel(it.tag, it.id) }
    }

    @Synchronized
    private fun render(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val visible = cards.entries
        val grouped = visible.size > 1
        val channel = ChatNotificationChannels.resolve(context, null).id
        if (grouped) {
            manager.notify(PREFIX + "summary", ID, ChatNotificationCards.summary(
                context, channel, System.currentTimeMillis(), visible.sumOf { it.value.meta.unreadCount },
                detailed = true, testGroup = TEST_GROUP, testDismiss = intent(context, "group", CLEAR)
            ))
        } else manager.cancel(PREFIX + "summary", ID)
        for ((token, card) in visible.toList().asReversed()) {
            val strings = NotificationsI18n.forContext(context)
            val time = card.messages.first().epochMs
            val thread = ChatNotificationThreads.Thread(token, card.messages.last().id, token, time)
            manager.notify(PREFIX + token, ID, ChatNotificationCards.chat(
                context, token, thread, card.meta, card.messages, channel,
                if (card.hidden) NotificationPreview.GENERIC else NotificationPreview.FULL,
                grouped, silent = false,
                testActions = action(context, token, strings.reply, REPLY) to action(context, token, strings.markRead, READ),
                testPicture = ChatNotificationImages.profilePhoto(card.meta.avatarUri),
                testGroup = TEST_GROUP,
                testDismiss = intent(context, token, READ)
            ))
        }
    }

    @Synchronized
    fun act(context: Context, token: String, action: String, text: String?) {
        val card = cards[token] ?: return
        if (card.scope != AnonGramEncryptedDb.scopeStateFlow.value || !card.scope.unlocked || !DevModeStore.isEnabled()) return
        if (action == READ) {
            cards.remove(token)
            ChatNotificationShortcuts.remove(context, listOf(token))
            context.getSystemService(NotificationManager::class.java)?.cancel(PREFIX + token, ID)
        } else if (action == REPLY && !text.isNullOrBlank()) {
            val reply = ChatMessage(
                UUID.randomUUID().toString(), MessageDirection.OUTGOING, text.take(4096),
                epochMs = System.currentTimeMillis(), status = MessageStatus.SENT
            )
            cards[token] = card.copy(messages = (card.messages + reply).takeLast(ChatNotificationThreads.MAX_MESSAGES))
        } else return
        render(context)
    }

    private fun intent(context: Context, token: String, action: String): PendingIntent {
        val receiver = Intent(context, NotificationTestActionReceiver::class.java).setAction(action)
            .setData(Uri.fromParts("anongram-test-notification", token, null))
        val flag = if (action == REPLY) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(context, 0, receiver, flag)
    }

    private fun action(context: Context, token: String, label: String, action: String): NotificationCompat.Action {
        val builder = NotificationCompat.Action.Builder(0, label, intent(context, token, action))
            .setShowsUserInterface(false).setAuthenticationRequired(true)
        if (action == REPLY) builder.addRemoteInput(RemoteInput.Builder(INPUT).setLabel(label).build())
        return builder.build()
    }

    internal fun handle(context: Context, intent: Intent) {
        val token = intent.data?.schemeSpecificPart ?: return
        val action = intent.action ?: return
        if (action == CLEAR) {
            clear(context)
            return
        }
        val reply = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(INPUT)?.toString()
        act(context, token, action, reply)
    }

    private fun samples(scenario: NotificationTestScenario, strings: NotificationTestStrings, now: Long, token: String): List<ChatMessage> {
        val attachments: List<MessageAttachment?> = when (scenario) {
            NotificationTestScenario.PHOTO -> listOf(MessageAttachment.Photo("", 0))
            NotificationTestScenario.ATTACHMENTS -> listOf(
                MessageAttachment.Voice("0:12", emptyList()), MessageAttachment.VideoCircle("0:08"),
                MessageAttachment.Geo("", 0.0, 0.0), MessageAttachment.Music(strings.sample, "", "0:30", 0),
                MessageAttachment.Sticker("👋", 0), MessageAttachment.MediaAlbum(List(2) { MessageAttachment.AlbumMediaItem("") })
            )
            NotificationTestScenario.BURST -> List(10) { null }
            else -> listOf(null)
        }
        return attachments.mapIndexed { index, attachment ->
            val text = when {
                scenario == NotificationTestScenario.LONG -> List(6) { strings.sampleLong }.joinToString("\n")
                scenario == NotificationTestScenario.BURST -> "${index + 1} · ${strings.sample}"
                attachment != null -> ""
                else -> strings.sample
            }
            ChatMessage("$token-$index", MessageDirection.INCOMING, text,
                epochMs = now - (attachments.lastIndex - index) * 1000L, status = MessageStatus.READ, attachment = attachment)
        }
    }
}

class NotificationTestActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        NotificationTestRunner.handle(context, intent)
    }
}
