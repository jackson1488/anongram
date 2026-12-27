package com.anongram.app.features.chats.saved.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.features.chats.saved.domain.SavedMediaTab

data class SavedStrings(
    val title: String, val notes: String, val all: String, val unknown: String,
    val search: String, val empty: String, val emptyHint: String, val chatMode: String,
    val messageMode: String, val wallpaper: String, val clear: String, val delete: String,
    val confirm: String, val cancel: String, val source: String, val unavailable: String,
    val you: String, val panel: String, val tags: String, val tagHint: String, val count: String,
    val back: String, val more: String, val noResults: String, val addTags: String, val shortcut: String,
    val tabs: List<String>,
    val deleteAll: String, val deleteAllWarning: String, val searchPlaceholder: String,
    val deleteMessageWarning: String, val deleteMessagesWarning: String
) {
    fun tab(tab: SavedMediaTab): String = tabs[tab.ordinal]
    fun count(n: Int): String = count.replace("%d", n.toString())
}

object SavedI18n {
    val ru = SavedStrings("Избранное","Мои заметки","Все сообщения","Без источника",
        "Поиск сообщений и тегов","Здесь пока пусто","Сохраняйте заметки, сообщения, ссылки и файлы.",
        "В виде чатов","В виде сообщений","Изменить обои","Очистить историю","Удалить чат",
        "Подтвердить","Отмена","Открыть оригинал","Источник не найден","Вы",
        "Коллекции","Теги","Введите теги через запятую","%d чатов","Назад","Меню","Ничего не найдено",
        "Изменить теги","Создать ярлык",listOf("Чаты","Медиа","Файлы","Ссылки","Музыка","Голосовые","GIF"),
        "Удалить всё", "Все сообщения в Избранном будут удалены на всех ваших устройствах. Исходные сообщения в других чатах останутся.", "Поиск",
        "Сообщение будет удалено из Избранного на всех ваших устройствах. Сообщения в других чатах не затрагиваются.",
        "Выбранные сообщения будут удалены из Избранного на всех ваших устройствах. Сообщения в других чатах не затрагиваются.")
    val en = SavedStrings("Saved Messages","My Notes","All Messages","Unknown source",
        "Search messages and tags","Nothing saved yet","Save notes, messages, links and files here.",
        "View as Chats","View as Messages","Change wallpaper","Clear history","Delete chat",
        "Confirm","Cancel","Open original","Source not found","You","Collections",
        "Tags","Enter comma-separated tags","%d chats","Back","Menu","No results","Edit tags","Create shortcut",
        listOf("Chats","Media","Files","Links","Music","Voice","GIF"),
        "Delete all", "All Saved Messages will be deleted on all your devices. Original messages in other chats will remain.", "Search",
        "This message will be removed from Saved Messages on all your devices. Messages in other chats are not affected.",
        "The selected messages will be removed from Saved Messages on all your devices. Messages in other chats are not affected.")

    val current: SavedStrings
        @Composable get() = if (LanguageSettingsStore.language.collectAsState().value == AppLanguage.RU) ru else en
}
