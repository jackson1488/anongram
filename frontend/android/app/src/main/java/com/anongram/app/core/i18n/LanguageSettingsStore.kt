package com.anongram.app.core.i18n

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * Глобальный реактивный стор настроек языка интерфейса и перевода AnonGram.
 * Автоопределение языка (RU/EN) по системной локали работает строго локально на клиенте.
 */
object LanguageSettingsStore {
    private const val PREFS_NAME = "anongram_language_settings"
    private const val KEY_LANGUAGE = "selected_language_code"
    private const val KEY_SHOW_TRANSLATE_BUTTON = "show_translate_button"
    private const val KEY_TRANSLATE_ENTIRE_CHATS = "translate_entire_chats"
    private const val KEY_DO_NOT_TRANSLATE_LANG = "do_not_translate_lang"

    private val _language = MutableStateFlow(detectSystemLanguage())
    val language: StateFlow<AppLanguage> = _language.asStateFlow()

    private val _showTranslateButton = MutableStateFlow(false)
    val showTranslateButton: StateFlow<Boolean> = _showTranslateButton.asStateFlow()

    private val _translateEntireChats = MutableStateFlow(false)
    val translateEntireChats: StateFlow<Boolean> = _translateEntireChats.asStateFlow()

    private val _doNotTranslateLanguage = MutableStateFlow(
        if (_language.value == AppLanguage.RU) "Русский" else "English"
    )
    val doNotTranslateLanguage: StateFlow<String> = _doNotTranslateLanguage.asStateFlow()

    private var initialized = false

    fun detectSystemLanguage(locale: Locale = Locale.getDefault()): AppLanguage {
        return when (locale.language.lowercase(Locale.ROOT)) {
            "ru", "ky", "kk", "be", "uk" -> AppLanguage.RU
            else -> AppLanguage.EN
        }
    }

    fun ensureInitialized(context: Context) {
        if (initialized) return
        initialized = true
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedCode = prefs.getString(KEY_LANGUAGE, null)
        val resolved = if (savedCode.isNullOrBlank()) {
            detectSystemLanguage()
        } else {
            AppLanguage.fromCode(savedCode)
        }
        _language.value = resolved
        _showTranslateButton.value = prefs.getBoolean(KEY_SHOW_TRANSLATE_BUTTON, false)
        _translateEntireChats.value = prefs.getBoolean(KEY_TRANSLATE_ENTIRE_CHATS, false)
        val defaultDoNotTranslate = if (resolved == AppLanguage.RU) "Русский" else "English"
        _doNotTranslateLanguage.value = prefs.getString(KEY_DO_NOT_TRANSLATE_LANG, defaultDoNotTranslate) ?: defaultDoNotTranslate
    }

    fun setLanguage(context: Context, newLanguage: AppLanguage) {
        _language.value = newLanguage
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LANGUAGE, newLanguage.code)
            .apply()
    }

    fun setShowTranslateButton(context: Context, show: Boolean) {
        _showTranslateButton.value = show
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SHOW_TRANSLATE_BUTTON, show)
            .apply()
    }

    fun setTranslateEntireChats(context: Context, translateEntire: Boolean) {
        _translateEntireChats.value = translateEntire
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_TRANSLATE_ENTIRE_CHATS, translateEntire)
            .apply()
    }

    fun setDoNotTranslateLanguage(context: Context, lang: String) {
        _doNotTranslateLanguage.value = lang
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_DO_NOT_TRANSLATE_LANG, lang)
            .apply()
    }
}
