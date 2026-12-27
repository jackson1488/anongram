package com.anongram.app.features.chats.shortcuts.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore

data class ShortcutStrings(
    val create: String, val back: String, val name: String, val preview: String,
    val warning: String, val failed: String, val unavailable: String,
    val pending: String, val created: String, val unsupported: String,
    val notConfirmed: String, val miuiPermission: String, val settings: String, val retry: String
)

object ShortcutI18n {
    val ru = ShortcutStrings(
        "Создать ярлык", "Назад", "Название ярлыка", "Предпросмотр",
        "Название и аватар видны на рабочем столе. Блокировка AnonGram сохраняется.",
        "Не удалось отправить запрос на ярлык", "Чат недоступен в этом аккаунте",
        "Подтвердите добавление ярлыка в системном окне.",
        "Ярлык добавлен на рабочий стол",
        "Рабочий стол не поддерживает добавление ярлыков из приложений.",
        "Добавление не подтверждено. Если запрос был отменён или отклонён, попробуйте снова.",
        "На Xiaomi разрешите AnonGram создавать ярлыки рабочего стола: сведения о приложении → Другие разрешения → Ярлыки рабочего стола.",
        "Разрешения приложения", "Повторить"
    )
    val en = ShortcutStrings(
        "Create shortcut", "Back", "Shortcut name", "Preview",
        "The name and avatar are visible on your home screen. AnonGram remains protected by its lock.",
        "Could not send the shortcut request", "Chat is unavailable in this account",
        "Confirm the shortcut in the system prompt.",
        "Shortcut added to your home screen",
        "Your home screen does not support adding shortcuts from apps.",
        "Adding the shortcut was not confirmed. If you cancelled or the launcher declined, try again.",
        "On Xiaomi, allow AnonGram to create home screen shortcuts: App info → Other permissions → Home screen shortcuts.",
        "App permissions", "Try again"
    )
    val current: ShortcutStrings
        @Composable get() = if (LanguageSettingsStore.language.collectAsState().value == AppLanguage.RU) ru else en
}
