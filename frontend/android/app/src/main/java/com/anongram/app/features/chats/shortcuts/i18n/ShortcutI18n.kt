package com.anongram.app.features.chats.shortcuts.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore

data class ShortcutStrings(
    val create: String, val back: String, val name: String, val preview: String,
    val warning: String, val failed: String, val unavailable: String
)

object ShortcutI18n {
    val ru = ShortcutStrings(
        "Создать ярлык", "Назад", "Название ярлыка", "Предпросмотр",
        "Название и аватар будут видны на рабочем столе. Для открытия чата потребуется обычная разблокировка AnonGram.",
        "Не удалось создать ярлык", "Чат недоступен в этом аккаунте"
    )
    val en = ShortcutStrings(
        "Create shortcut", "Back", "Shortcut name", "Preview",
        "The name and avatar will be visible on your home screen. Opening the chat requires the usual AnonGram unlock.",
        "Could not create shortcut", "Chat is unavailable in this account"
    )
    val current: ShortcutStrings
        @Composable get() = if (LanguageSettingsStore.language.collectAsState().value == AppLanguage.RU) ru else en
}
