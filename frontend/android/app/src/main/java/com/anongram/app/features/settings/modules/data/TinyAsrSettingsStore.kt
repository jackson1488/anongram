package com.anongram.app.features.settings.modules.data

import android.content.Context
import com.anongram.app.features.chats.media.voice.stt.tinyasr.TinyAsrAssets
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class TinyAsrSettings(
    val liveEnabled: Boolean = false,
    val autoLanguage: Boolean = true,
    val language: String = "ru",
    val autoDownload: Boolean = false,
    val punctuation: Boolean = true,
    val improveOnStop: Boolean = true
)

/** Account-independent local inference preferences; no network requests are made here. */
object TinyAsrSettingsStore {
    private const val PREFS = "tinyasr_settings"
    private val mutableState = MutableStateFlow(TinyAsrSettings())
    val state: StateFlow<TinyAsrSettings> = mutableState.asStateFlow()
    private var initialized = false

    @Synchronized
    fun ensureInitialized(context: Context) {
        if (initialized) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val fallback = TinyAsrAssets.normalizeLanguage(java.util.Locale.getDefault().language) ?: "en"
        mutableState.value = TinyAsrSettings(
            liveEnabled = p.getBoolean("liveEnabled", false),
            autoLanguage = p.getBoolean("autoLanguage", true),
            language = TinyAsrAssets.normalizeLanguage(p.getString("language", fallback) ?: fallback) ?: fallback,
            autoDownload = p.getBoolean("autoDownload", false),
            punctuation = p.getBoolean("punctuation", true),
            improveOnStop = p.getBoolean("improveOnStop", true)
        )
        initialized = true
    }

    @Synchronized
    private fun update(context: Context, change: (TinyAsrSettings) -> TinyAsrSettings) {
        ensureInitialized(context)
        val value = change(mutableState.value)
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("liveEnabled", value.liveEnabled)
            .putBoolean("autoLanguage", value.autoLanguage)
            .putString("language", value.language)
            .putBoolean("autoDownload", value.autoDownload)
            .putBoolean("punctuation", value.punctuation)
            .putBoolean("improveOnStop", value.improveOnStop)
            .apply()
        mutableState.value = value
    }

    fun setLiveEnabled(context: Context, value: Boolean) = update(context) { it.copy(liveEnabled = value) }
    fun setAutoLanguage(context: Context, value: Boolean) = update(context) { it.copy(autoLanguage = value) }
    fun setLanguage(context: Context, value: String) {
        val code = TinyAsrAssets.normalizeLanguage(value) ?: return
        update(context) { it.copy(language = code) }
    }
    fun setAutoDownload(context: Context, value: Boolean) = update(context) { it.copy(autoDownload = value) }
    fun setPunctuation(context: Context, value: Boolean) = update(context) { it.copy(punctuation = value) }
    fun setImproveOnStop(context: Context, value: Boolean) = update(context) { it.copy(improveOnStop = value) }
}
