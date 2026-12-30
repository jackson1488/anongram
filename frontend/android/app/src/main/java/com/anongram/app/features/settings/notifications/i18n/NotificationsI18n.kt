package com.anongram.app.features.settings.notifications.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore

data class NotificationSettingsStrings(
    val back: String,
    val inAppSounds: String,
    val soundEnabledCount:(Int)->String,
    val allSoundsOff:String,
    val sendSound: String,
    val receiveSound: String,
    val volume: String,
    val preview: String,
    val soundHint: String,
    val specialNotifications: String,
    val localChatSounds: String,
    val inherit: String,
    val sound: String,
    val silent: String,
    val chatSoundHint: String,
    val reset: String,
    val general: String,
    val showText: String,
    val stories: String,
    val vibration: String,
    val priority: String,
    val popups: String,
    val calls: String,
    val ringtone: String,
    val led: String,
    val color: String,
    val postponed: String,
    val postponedHint: String,
    val privateChats: String,
    val groups: String,
    val hidePreview: String,
    val backgroundOptions: String,
)

private val ru = NotificationSettingsStrings(
    back = "Назад",
    inAppSounds = "Звуки в чатах",
    soundEnabledCount = { n -> "Включено: $n из 2" },
    allSoundsOff = "Выключены",
    sendSound = "Отправка сообщений",
    receiveSound = "Получение сообщений",
    volume = "Громкость",
    preview = "Прослушать",
    soundHint = "Настройки звука по умолчанию для всех чатов; исключения можно задать в особых уведомлениях. Звуки работают только в открытой переписке, не в профиле, а громкость регулируется относительно системной громкости уведомлений. Беззвучный режим и «Не беспокоить» всегда имеют приоритет.",
    specialNotifications = "Особые уведомления",
    localChatSounds = "Звуки в этом чате",
    inherit = "Как в настройках",
    sound = "Со звуком",
    silent = "Без звука",
    chatSoundHint = "«Как в настройках» использует отдельные общие переключатели отправки и получения. «Со звуком» включает оба звука для этого чата, даже если общие переключатели выключены. Нулевая громкость, системный беззвучный режим и заглушение чата имеют приоритет.",
    reset = "Сбросить настройки",
    general = "Основные",
    showText = "Показывать текст",
    stories = "Истории",
    vibration = "Вибросигнал",
    priority = "Приоритет",
    popups = "Всплывающие уведомления",
    calls = "Звонки",
    ringtone = "Рингтон",
    led = "Светодиод",
    color = "Цвет",
    postponed = "Позже",
    postponedHint = "Настройки фоновых уведомлений будут доступны позже.",
    privateChats = "Личные чаты",
    groups = "Группы и каналы",
    hidePreview = "Скрывать текст на экране блокировки",
    backgroundOptions = "Уведомления вне приложения",
)

private val en = NotificationSettingsStrings(
    back = "Back",
    inAppSounds = "Chat sounds",
    soundEnabledCount = { n -> "$n of 2 enabled" },
    allSoundsOff = "Off",
    sendSound = "Sending messages",
    receiveSound = "Receiving messages",
    volume = "Volume",
    preview = "Preview",
    soundHint = "These are the defaults for all chats; exceptions can be set in custom notifications. Sounds play only in the visible conversation, not in profiles. Volume is relative to the system notification volume. Silent mode and Do Not Disturb always take precedence.",
    specialNotifications = "Custom notifications",
    localChatSounds = "Sounds in this chat",
    inherit = "Use app settings",
    sound = "With sound",
    silent = "Silent",
    chatSoundHint = "Use app settings follows the separate sending and receiving defaults. With sound enables both for this chat even if the global defaults are off. Zero volume, system sound restrictions and chat mute take precedence.",
    reset = "Reset settings",
    general = "General",
    showText = "Show message text",
    stories = "Stories",
    vibration = "Vibration",
    priority = "Priority",
    popups = "Pop-up notifications",
    calls = "Calls",
    ringtone = "Ringtone",
    led = "LED",
    color = "Color",
    postponed = "Later",
    postponedHint = "Background notification options will be available later.",
    privateChats = "Private chats",
    groups = "Groups and channels",
    hidePreview = "Hide text on the lock screen",
    backgroundOptions = "Notifications outside the app",
)

object NotificationsI18n {
    val current: NotificationSettingsStrings
        @Composable
        get() {
            val lang by LanguageSettingsStore.language.collectAsState()
            return if (lang == AppLanguage.EN) en else ru
        }
}
