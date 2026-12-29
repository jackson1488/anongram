package com.anongram.app.features.settings.modules.data

import android.content.Context
import com.anongram.app.features.chats.media.voice.stt.tinyasr.TinyAsrAssets
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class TinyAsrSettings(
    val liveEnabled: Boolean = true,
    val autoLanguage: Boolean = true,
    val language: String = "ru",
    val punctuation: Boolean = true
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
        val fallback = if(com.anongram.app.core.i18n.LanguageSettingsStore.language.value ==
            com.anongram.app.core.i18n.AppLanguage.RU) "ru" else "en"
        mutableState.value = TinyAsrSettings(
            liveEnabled = p.getBoolean("liveEnabled", true),
            autoLanguage = p.getBoolean("autoLanguage", true),
            language = TinyAsrAssets.normalizeLanguage(p.getString("language", fallback) ?: fallback) ?: fallback,
            punctuation = p.getBoolean("punctuation", true)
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
            .putBoolean("punctuation", value.punctuation)
            .apply()
        mutableState.value = value
    }

    fun setLiveEnabled(context: Context, value: Boolean) = update(context) { it.copy(liveEnabled = value) }
    fun setAutoLanguage(context: Context, value: Boolean) = update(context) { it.copy(autoLanguage = value) }
    fun setLanguage(context: Context, value: String) {
        val code = TinyAsrAssets.normalizeLanguage(value) ?: return
        update(context) { it.copy(language = code) }
    }
    fun setPunctuation(context: Context, value: Boolean) = update(context) { it.copy(punctuation = value) }
}
