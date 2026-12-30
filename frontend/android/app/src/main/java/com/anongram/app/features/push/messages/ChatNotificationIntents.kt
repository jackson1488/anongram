package com.anongram.app.features.push.messages

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import com.anongram.app.features.chats.shortcuts.data.ChatShortcutManager

internal object ChatNotificationIntents {
    const val READ = "com.anongram.app.NOTIFICATION_READ"
    const val REPLY = "com.anongram.app.NOTIFICATION_REPLY"
    const val DISMISS = "com.anongram.app.NOTIFICATION_DISMISS"
    const val DISMISS_GROUP = "com.anongram.app.NOTIFICATION_DISMISS_GROUP"
    const val INPUT = "message_reply"
    const val SCHEME = "anongram-notification"
    private const val STATIC_FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

    fun openChat(context: Context, token: String): PendingIntent = PendingIntent.getActivity(
        context, 0, ChatShortcutManager.notificationIntent(context, token), STATIC_FLAGS
    )

    fun openList(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 0, ChatShortcutManager.notificationListIntent(context, listToken()), STATIC_FLAGS
    )

    fun listToken(): String = ChatNotificationThreads.token("notification-list")

    fun dismiss(context: Context, token: String, revision: String): PendingIntent =
        broadcast(context, token, revision, DISMISS)

    fun dismissGroup(context: Context): PendingIntent = broadcast(context, listToken(), "group", DISMISS_GROUP)

    fun reply(context: Context, token: String, revision: String, title: String, hint: String): NotificationCompat.Action =
        NotificationCompat.Action.Builder(0, title, broadcast(context, token, revision, REPLY))
            .setAuthenticationRequired(true)
            .setAllowGeneratedReplies(false)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)
            .addRemoteInput(RemoteInput.Builder(INPUT).setLabel(hint).build())
            .build()

    fun read(context: Context, token: String, revision: String, title: String): NotificationCompat.Action =
        NotificationCompat.Action.Builder(0, title, broadcast(context, token, revision, READ))
            .setAuthenticationRequired(true)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .setShowsUserInterface(false)
            .build()

    private fun broadcast(context: Context, token: String, revision: String, action: String): PendingIntent {
        val intent = Intent(context, ChatNotificationActionReceiver::class.java)
            .setAction(action)
            .setData(Uri.Builder().scheme(SCHEME).appendPath(token).appendPath(revision).build())
        val flags = if (action == REPLY) PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT else STATIC_FLAGS
        return PendingIntent.getBroadcast(context, 0, intent, flags)
    }
}
