package com.anongram.app.features.chats.shortcuts.data

import android.app.AppOpsManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import com.anongram.app.MainActivity
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.core.SecureKvDao
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

/** Launcher gets an opaque token, never a chat/account id, message, key or passcode. */
object ChatShortcutManager {
    const val ACTION = "com.anongram.app.OPEN_CHAT_SHORTCUT"
    internal const val PIN_CONFIRMED_ACTION = "com.anongram.app.CHAT_SHORTCUT_PIN_CONFIRMED"
    private const val OPEN_NOTIFICATION_LIST = "com.anongram.app.OPEN_NOTIFICATION_LIST"
    private const val OPEN_NOTIFICATION = "com.anongram.app.OPEN_CHAT_NOTIFICATION"
    private const val EXTRA_TOKEN = "shortcut_token"
    private const val PREFIX = "chat_shortcut_v1."
    private const val MIUI_OP_INSTALL_SHORTCUT = 10017
    private val tokenPattern = Regex("[0-9a-f]{32}")
    val pending = MutableStateFlow<Request?>(null)
    private val confirmed = MutableStateFlow<Set<String>>(emptySet())

    data class Request(
        val token: String?,
        val requestId: String = UUID.randomUUID().toString(),
        val fromNotification: Boolean = false,
        val notificationList: Boolean = false
    )

    sealed interface PinResult {
        data class Requested(val token: String) : PinResult
        data class AlreadyPinned(val token: String) : PinResult
        data object Unsupported : PinResult
        data object PermissionDenied : PinResult
        data object Failed : PinResult
    }

    fun accept(intent: Intent?): Boolean {
        val action = intent?.action ?: return false
        if (action != ACTION && action != OPEN_NOTIFICATION && action != OPEN_NOTIFICATION_LIST) return false
        val token = intent.getStringExtra(EXTRA_TOKEN)
        if (token != null && tokenPattern.matches(token)) {
            pending.value = Request(token, fromNotification = action != ACTION, notificationList = action == OPEN_NOTIFICATION_LIST)
        }
        return true
    }

    internal fun notificationIntent(context: Context, token: String): Intent =
        Intent(context, MainActivity::class.java)
            .setAction(OPEN_NOTIFICATION)
            .setData(Uri.fromParts("anongram-notification", token, null))
            .putExtra(EXTRA_TOKEN, token)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    internal fun notificationListIntent(context: Context, token: String): Intent =
        notificationIntent(context, token).setAction(OPEN_NOTIFICATION_LIST)

    internal fun isCurrentNotificationList(request: Request): Boolean =
        request.notificationList && request.token == com.anongram.app.features.push.messages.ChatNotificationIntents.listToken()

    /** Legacy saved-message launcher shortcuts still navigate only after unlocking. */
    fun acceptLegacySaved() { pending.value = Request(null) }

    fun resolve(request: Request, accountScope: String): String? {
        if (!AnonGramEncryptedDb.isUnlocked() ||
            AnonGramEncryptedDb.activeAccountScope != AnonGramEncryptedDb.normalizeScope(accountScope)) return null
        if (request.fromNotification) return request.token?.let {
            com.anongram.app.features.push.messages.ChatNotificationThreads.get(it)?.chatId
        }
        return request.token?.let { SecureKvDao.get(PREFIX + it) }
            ?: if (request.token == null) "0" else null
    }

    fun consume(request: Request) { pending.compareAndSet(request, null) }

    fun isXiaomiDevice(): Boolean =
        listOf(Build.MANUFACTURER, Build.BRAND).any {
            it.equals("xiaomi", true) || it.equals("redmi", true) || it.equals("poco", true)
        }

    /**
     * MIUI can silently reject a supported ShortcutManager request via its own
     * "Home screen shortcuts" AppOp. The vendor check is best-effort: newer
     * releases may block this non-SDK method, in which case the public API
     * and its callback/timeout remain authoritative.
     */
    fun isShortcutPermissionDenied(context: Context): Boolean {
        if (!isXiaomiDevice()) return false
        return runCatching {
            val ops = context.getSystemService(AppOpsManager::class.java) ?: return false
            val check = AppOpsManager::class.java.getMethod(
                "checkOpNoThrow", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, String::class.java
            )
            val mode = check.invoke(ops, MIUI_OP_INSTALL_SHORTCUT, Process.myUid(), context.packageName) as Int
            mode == AppOpsManager.MODE_IGNORED || mode == AppOpsManager.MODE_ERRORED
        }.getOrDefault(false)
    }

    /** Invoked only by an explicit user tap; never changes permissions itself. */
    fun openAppPermissions(context: Context): Boolean = runCatching {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    internal fun onPinConfirmed(token: String) {
        if (tokenPattern.matches(token)) {
            confirmed.update { (it + token).toList().takeLast(64).toSet() }
        }
    }

    /** Callback is authoritative; pinnedShortcuts also catches a lost callback. */
    fun isPinned(context: Context, token: String): Boolean {
        if (!tokenPattern.matches(token)) return false
        if (token in confirmed.value) return true
        return runCatching {
            val manager = context.getSystemService(ShortcutManager::class.java) ?: return false
            manager.pinnedShortcuts.any { it.id == token && it.isPinned }
        }.getOrDefault(false)
    }

    fun request(
        context: Context, accountScope: String, chatId: String, label: String, icon: Bitmap,
        retryToken: String? = null
    ): PinResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return PinResult.Unsupported
        if (label.isBlank() || chatId.isBlank() || !AnonGramEncryptedDb.isUnlocked() ||
            AnonGramEncryptedDb.activeAccountScope != AnonGramEncryptedDb.normalizeScope(accountScope)) return PinResult.Failed
        if (isShortcutPermissionDenied(context)) return PinResult.PermissionDenied
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return PinResult.Unsupported
        val supported = runCatching { manager.isRequestPinShortcutSupported }.getOrDefault(false)
        if (!supported) return PinResult.Unsupported
        // Retry the same opaque ID, so a late confirmation cannot leave duplicate icons.
        val oldToken = retryToken?.takeIf { tokenPattern.matches(it) && SecureKvDao.get(PREFIX + it) == chatId }
        val token = oldToken ?: UUID.randomUUID().toString().replace("-", "")
        if (isPinned(context, token)) return PinResult.AlreadyPinned(token)
        val key = PREFIX + token
        SecureKvDao.put(key, chatId)
        if (SecureKvDao.get(key) != chatId) return PinResult.Failed
        val intent = Intent(context, MainActivity::class.java)
            .setAction(ACTION)
            .putExtra(EXTRA_TOKEN, token)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val callback = PendingIntent.getBroadcast(
            context, 0,
            Intent(context, ChatShortcutPinReceiver::class.java)
                .setAction(PIN_CONFIRMED_ACTION)
                .setData(Uri.fromParts("anongram-shortcut", token, null)),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        // true means Android handed off a request, NOT that the launcher pinned it.
        val requested = runCatching {
            val shortcut = ShortcutInfo.Builder(context, token)
                .setActivity(android.content.ComponentName(context, MainActivity::class.java))
                .setShortLabel(label.take(40))
                .setIcon(Icon.createWithBitmap(icon))
                .setIntent(intent)
                .build()
            manager.requestPinShortcut(shortcut, callback.intentSender)
        }.getOrDefault(false)
        if (!requested) {
            if (isPinned(context, token)) return PinResult.AlreadyPinned(token)
            if (oldToken == null) SecureKvDao.remove(key)
            return if (isShortcutPermissionDenied(context)) PinResult.PermissionDenied else PinResult.Failed
        }
        return PinResult.Requested(token)
    }
}

/** Non-exported; only the launcher/system holding our explicit PendingIntent can signal success. */
class ChatShortcutPinReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ChatShortcutManager.PIN_CONFIRMED_ACTION ||
            intent.data?.scheme != "anongram-shortcut") return
        intent.data?.schemeSpecificPart?.let(ChatShortcutManager::onPinConfirmed)
    }
}
