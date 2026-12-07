package com.anongram.app.features.push.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.net.Uri
import com.anongram.app.features.chats.media.data.MediaVaultManager
import com.anongram.app.features.profile.avatar.ProfileAvatar
import com.anongram.app.features.profile.avatar.ProfileAvatarStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream

enum class NotifSmallIconPreset(val id: String) {
    DEFAULT("default"),
    LOCK("lock"),
    SHIELD("shield"),
    CLOUD("cloud"),
    SETTINGS("settings"),
    WEATHER("weather"),
    NOTE("note");

    companion object {
        fun fromId(raw: String?): NotifSmallIconPreset =
            entries.firstOrNull { it.id == raw } ?: DEFAULT
    }
}

enum class NotifLargeIconMode(val id: String) {
    NONE("none"),
    PROFILE("profile"),
    CUSTOM("custom");

    companion object {
        fun fromId(raw: String?): NotifLargeIconMode =
            entries.firstOrNull { it.id == raw } ?: NONE
    }
}

data class PushSettingsState(
    val foregroundServiceEnabled: Boolean = true,
    val customTitle: String = "",
    val customText: String = "",
    val accentColorArgb: Long = 0L, // 0L = акцент текущей темы
    val smallIconPreset: NotifSmallIconPreset = NotifSmallIconPreset.DEFAULT,
    val largeIconMode: NotifLargeIconMode = NotifLargeIconMode.NONE,
    val customLargeIconPath: String = "",
    val showStopAction: Boolean = true,
    val hideStatusBarIcon: Boolean = false,
    val iconRevision: Long = 0L
)

/**
 * Персистентные настройки модуля «Фоновая служба доставки» (`features/push/`):
 * - включение/отключение Foreground Service (`AnonChatSyncService`);
 * - кастомный заголовок и текст постоянного уведомления;
 * - цвет акцента уведомления (`setColor`);
 * - пресет маленькой иконки статус-бара (`setSmallIcon`);
 * - аватарка / произвольная картинка из галереи (`setLargeIcon`);
 * - показ/скрытие кнопки «Отключить фон».
 */
object PushSettingsStore {
    private const val PREFS_NAME = "anongram_push_settings"
    private const val KEY_FGS_ENABLED = "fgs_enabled"
    private const val KEY_CUSTOM_TITLE = "fgs_custom_title"
    private const val KEY_CUSTOM_TEXT = "fgs_custom_text"
    private const val KEY_ACCENT_COLOR = "fgs_accent_color"
    private const val KEY_SMALL_ICON = "fgs_small_icon"
    private const val KEY_LARGE_ICON_MODE = "fgs_large_icon_mode"
    private const val KEY_CUSTOM_ICON_PATH = "fgs_custom_icon_path"
    private const val KEY_SHOW_STOP_ACTION = "fgs_show_stop_action"
    private const val KEY_HIDE_STATUS_BAR_ICON = "fgs_hide_status_bar_icon"
    private const val CUSTOM_ICON_FILENAME = "push_custom_large_icon.png"

    private val _state = MutableStateFlow(PushSettingsState())
    val state: StateFlow<PushSettingsState> = _state.asStateFlow()

    @Volatile
    private var loaded = false

    fun ensureLoaded(context: Context): PushSettingsState {
        if (!loaded) {
            synchronized(this) {
                if (!loaded) {
                    val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    _state.value = PushSettingsState(
                        foregroundServiceEnabled = prefs.getBoolean(KEY_FGS_ENABLED, true),
                        customTitle = prefs.getString(KEY_CUSTOM_TITLE, "") ?: "",
                        customText = prefs.getString(KEY_CUSTOM_TEXT, "") ?: "",
                        accentColorArgb = prefs.getLong(KEY_ACCENT_COLOR, 0L),
                        smallIconPreset = NotifSmallIconPreset.fromId(prefs.getString(KEY_SMALL_ICON, null)),
                        largeIconMode = NotifLargeIconMode.fromId(prefs.getString(KEY_LARGE_ICON_MODE, null)),
                        customLargeIconPath = prefs.getString(KEY_CUSTOM_ICON_PATH, "") ?: "",
                        showStopAction = prefs.getBoolean(KEY_SHOW_STOP_ACTION, true),
                        hideStatusBarIcon = prefs.getBoolean(KEY_HIDE_STATUS_BAR_ICON, false)
                    )
                    loaded = true
                }
            }
        }
        return _state.value
    }

    fun isForegroundServiceEnabled(context: Context): Boolean =
        ensureLoaded(context).foregroundServiceEnabled

    fun getSnapshot(context: Context): PushSettingsState =
        ensureLoaded(context)

    fun setForegroundServiceEnabled(context: Context, enabled: Boolean) {
        ensureLoaded(context)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_FGS_ENABLED, enabled)
            .commit()
        _state.value = _state.value.copy(foregroundServiceEnabled = enabled)
    }

    fun updateCustomization(
        context: Context,
        title: String? = null,
        text: String? = null,
        accentColorArgb: Long? = null,
        smallIconPreset: NotifSmallIconPreset? = null,
        largeIconMode: NotifLargeIconMode? = null,
        showStopAction: Boolean? = null,
        hideStatusBarIcon: Boolean? = null
    ) {
        ensureLoaded(context)
        val prev = _state.value
        val next = prev.copy(
            customTitle = title?.trim()?.take(80) ?: prev.customTitle,
            customText = text?.trim()?.take(160) ?: prev.customText,
            accentColorArgb = accentColorArgb ?: prev.accentColorArgb,
            smallIconPreset = smallIconPreset ?: prev.smallIconPreset,
            largeIconMode = largeIconMode ?: prev.largeIconMode,
            showStopAction = showStopAction ?: prev.showStopAction,
            hideStatusBarIcon = hideStatusBarIcon ?: prev.hideStatusBarIcon
        )
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CUSTOM_TITLE, next.customTitle)
            .putString(KEY_CUSTOM_TEXT, next.customText)
            .putLong(KEY_ACCENT_COLOR, next.accentColorArgb)
            .putString(KEY_SMALL_ICON, next.smallIconPreset.id)
            .putString(KEY_LARGE_ICON_MODE, next.largeIconMode.id)
            .putBoolean(KEY_SHOW_STOP_ACTION, next.showStopAction)
            .putBoolean(KEY_HIDE_STATUS_BAR_ICON, next.hideStatusBarIcon)
            .commit()
        _state.value = next
    }

    fun saveCustomLargeIconFromUri(context: Context, uri: Uri): Boolean {
        ensureLoaded(context)
        val appCtx = context.applicationContext
        val raw = runCatching {
            appCtx.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream)
            }
        }.getOrNull() ?: return false

        val circular = toCircularBitmap(raw, 192)
        if (raw !== circular) raw.recycle()
        val outFile = File(appCtx.filesDir, CUSTOM_ICON_FILENAME)
        val saved = runCatching {
            FileOutputStream(outFile).use { fos ->
                circular.compress(Bitmap.CompressFormat.PNG, 95, fos)
            }
            true
        }.getOrDefault(false)
        circular.recycle()
        if (!saved) return false

        val path = outFile.absolutePath
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LARGE_ICON_MODE, NotifLargeIconMode.CUSTOM.id)
            .putString(KEY_CUSTOM_ICON_PATH, path)
            .commit()
        _state.value = _state.value.copy(
            largeIconMode = NotifLargeIconMode.CUSTOM,
            customLargeIconPath = path,
            iconRevision = System.currentTimeMillis()
        )
        return true
    }

    fun resetAppearanceToDefaults(context: Context) {
        ensureLoaded(context)
        val appCtx = context.applicationContext
        runCatching { File(appCtx.filesDir, CUSTOM_ICON_FILENAME).delete() }
        val next = _state.value.copy(
            customTitle = "",
            customText = "",
            accentColorArgb = 0L,
            smallIconPreset = NotifSmallIconPreset.DEFAULT,
            largeIconMode = NotifLargeIconMode.NONE,
            customLargeIconPath = "",
            showStopAction = true,
            hideStatusBarIcon = false,
            iconRevision = System.currentTimeMillis()
        )
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CUSTOM_TITLE, "")
            .putString(KEY_CUSTOM_TEXT, "")
            .putLong(KEY_ACCENT_COLOR, 0L)
            .putString(KEY_SMALL_ICON, NotifSmallIconPreset.DEFAULT.id)
            .putString(KEY_LARGE_ICON_MODE, NotifLargeIconMode.NONE.id)
            .putString(KEY_CUSTOM_ICON_PATH, "")
            .putBoolean(KEY_SHOW_STOP_ACTION, true)
            .putBoolean(KEY_HIDE_STATUS_BAR_ICON, false)
            .commit()
        _state.value = next
    }

    fun loadLargeIconBitmap(context: Context): Bitmap? {
        val st = ensureLoaded(context)
        val appCtx = context.applicationContext
        return when (st.largeIconMode) {
            NotifLargeIconMode.NONE -> null
            NotifLargeIconMode.CUSTOM -> {
                val path = st.customLargeIconPath.ifBlank { File(appCtx.filesDir, CUSTOM_ICON_FILENAME).absolutePath }
                val file = File(path)
                if (!file.exists()) null else runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
            }
            NotifLargeIconMode.PROFILE -> {
                val av = ProfileAvatarStore.avatar.value
                val raw = when (av) {
                    is ProfileAvatar.Photo -> decodeUriOrVaultBitmap(appCtx, av.uriString)
                    else -> null
                } ?: return null
                val circular = toCircularBitmap(raw, 192)
                if (raw !== circular) raw.recycle()
                circular
            }
        }
    }

    private fun decodeUriOrVaultBitmap(context: Context, uriString: String): Bitmap? = runCatching {
        if (uriString.startsWith(MediaVaultManager.VAULT_URI_PREFIX)) {
            val fileId = uriString.removePrefix(MediaVaultManager.VAULT_URI_PREFIX)
            val bytes = MediaVaultManager.decryptToBytes(fileId, cacheInRam = false, maxBytes = 8 * 1024 * 1024)
                ?: return@runCatching null
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } else {
            val parsed = Uri.parse(uriString)
            if (parsed.scheme == "file" || parsed.scheme == null) {
                BitmapFactory.decodeFile(parsed.path ?: uriString)
            } else {
                context.contentResolver.openInputStream(parsed)?.use { BitmapFactory.decodeStream(it) }
            }
        }
    }.getOrNull()

    private fun toCircularBitmap(src: Bitmap, sizePx: Int): Bitmap {
        val side = minOf(src.width, src.height).coerceAtLeast(1)
        val left = (src.width - side) / 2
        val top = (src.height - side) / 2
        val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val radius = sizePx / 2f
        canvas.drawCircle(radius, radius, radius, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(src, Rect(left, top, left + side, top + side), Rect(0, 0, sizePx, sizePx), paint)
        return out
    }
}
