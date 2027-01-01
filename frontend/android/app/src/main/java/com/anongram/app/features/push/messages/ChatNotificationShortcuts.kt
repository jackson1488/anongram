package com.anongram.app.features.push.messages

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.Person
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.anongram.app.MainActivity
import com.anongram.app.R
import com.anongram.app.features.chats.shortcuts.data.ChatShortcutManager
import java.util.concurrent.ConcurrentHashMap

internal object ChatNotificationShortcuts {
    private const val PREFIX = "notification-conversation-"
    private val published = ConcurrentHashMap<String, Int>()

    fun publish(
        context: Context, token: String, person: Person, icon: IconCompat, identity: Int,
        test: Boolean, openAppOnly: Boolean = false
    ): String? {
        if (Build.VERSION.SDK_INT < 30) return null
        val id = PREFIX + token
        if (published[id] == identity) return id
        val launch = when {
            test -> Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
                .setData(Uri.fromParts("anongram-notification-test", token, null))
            openAppOnly -> Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
            else -> ChatShortcutManager.notificationIntent(context, token)
        }
        val shortcut = ShortcutInfoCompat.Builder(context, id)
            .setShortLabel(person.name?.takeIf { it.isNotBlank() } ?: context.getText(R.string.app_name))
            .setIntent(launch)
            .setIcon(icon)
            .setPerson(person)
            .setLongLived(true)
            .build()
        return runCatching {
            if (!ShortcutManagerCompat.pushDynamicShortcut(context, shortcut)) return@runCatching null
            published[id] = identity
            id
        }.getOrNull()
    }

    fun find(context: Context, token: String): String? {
        if (Build.VERSION.SDK_INT < 30) return null
        val id = PREFIX + token
        if (published.containsKey(id)) return id
        return runCatching {
            ShortcutManagerCompat.getDynamicShortcuts(context).firstOrNull { it.id == id }?.id
        }.getOrNull()
    }

    fun remove(context: Context, tokens: Collection<String>) {
        if (Build.VERSION.SDK_INT < 30 || tokens.isEmpty()) return
        val ids = tokens.map { PREFIX + it }
        ids.forEach(published::remove)
        runCatching {
            ShortcutManagerCompat.removeDynamicShortcuts(context, ids)
            ShortcutManagerCompat.removeLongLivedShortcuts(context, ids)
        }
    }
}
