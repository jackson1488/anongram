package com.anongram.app.features.chats.shortcuts.data

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.os.Build
import com.anongram.app.MainActivity
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.core.SecureKvDao
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.UUID

/** Launcher gets an opaque token, never a chat/account id, message, key or passcode. */
object ChatShortcutManager {
    const val ACTION = "com.anongram.app.OPEN_CHAT_SHORTCUT"
    private const val EXTRA_TOKEN = "shortcut_token"
    private const val PREFIX = "chat_shortcut_v1."
    private val tokenPattern = Regex("[0-9a-f]{32}")
    val pending = MutableStateFlow<Request?>(null)

    data class Request(val token: String?, val requestId: String = UUID.randomUUID().toString())

    fun accept(intent: Intent?): Boolean {
        if (intent?.action != ACTION) return false
        val token = intent.getStringExtra(EXTRA_TOKEN)
        if (token != null && tokenPattern.matches(token)) pending.value = Request(token)
        return true
    }

    /** Legacy saved-message launcher shortcuts still navigate only after unlocking. */
    fun acceptLegacySaved() { pending.value = Request(null) }

    fun resolve(request: Request, accountScope: String): String? {
        if (!AnonGramEncryptedDb.isUnlocked() ||
            AnonGramEncryptedDb.activeAccountScope != AnonGramEncryptedDb.normalizeScope(accountScope)) return null
        return request.token?.let { SecureKvDao.get(PREFIX + it) }
            ?: if (request.token == null) "0" else null
    }

    fun consume(request: Request) { pending.compareAndSet(request, null) }

    fun request(context: Context, accountScope: String, chatId: String, label: String, icon: Bitmap): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || label.isBlank() || chatId.isBlank()) return false
        if (!AnonGramEncryptedDb.isUnlocked() ||
            AnonGramEncryptedDb.activeAccountScope != AnonGramEncryptedDb.normalizeScope(accountScope)) return false
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return false
        if (!manager.isRequestPinShortcutSupported) return false
        val token = UUID.randomUUID().toString().replace("-", "")
        val key = PREFIX + token
        SecureKvDao.put(key, chatId)
        if (SecureKvDao.get(key) != chatId) return false
        val intent = Intent(context, MainActivity::class.java)
            .setAction(ACTION)
            .putExtra(EXTRA_TOKEN, token)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val requested = runCatching {
            val shortcut = ShortcutInfo.Builder(context, token)
                .setShortLabel(label.take(40))
                .setIcon(Icon.createWithBitmap(icon))
                .setIntent(intent)
                .build()
            manager.requestPinShortcut(shortcut, null)
        }.getOrDefault(false)
        if (!requested) SecureKvDao.remove(key)
        return requested
    }
}
