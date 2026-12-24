package com.anongram.app.features.settings.security.i18n

import com.anongram.app.core.i18n.AppLanguage

internal data class PasscodeStrings(val openFailed: String, val rekeyFailed: String)

internal object PasscodeI18n {
    private val ru = PasscodeStrings("Не удалось открыть базу данных. Попробуйте ещё раз.", "Не удалось перешифровать базу")
    private val en = PasscodeStrings("Could not open the database. Please try again.", "Failed to rekey database")
    fun forLanguage(language: AppLanguage): PasscodeStrings = if (language == AppLanguage.EN) en else ru
}
