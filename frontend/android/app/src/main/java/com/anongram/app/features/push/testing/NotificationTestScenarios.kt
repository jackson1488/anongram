package com.anongram.app.features.push.testing

import android.content.Context
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore

internal enum class NotificationTestScenario { SINGLE, BURST, LONG, PHOTO, ATTACHMENTS, THREE_CHATS, SIX_CHATS, TEN_CHATS, PRIVATE, LOCKED_PIN;

    val chatCount: Int
        get() = when (this) {
            THREE_CHATS -> 3
            SIX_CHATS -> 6
            TEN_CHATS -> 10
            else -> 1
        }
}

internal data class NotificationTestStrings(
    val title: String, val profile: String, val scenario: String, val templates: List<String>,
    val post: String, val clear: String, val relay: String, val relayHint: String,
    val sent: String, val unavailable: String, val shown: String,
    val sample: String, val sampleLong: String, val sampleName: String,
    val testChannel: String, val fcmChannel: String, val foregroundChannel: String,
    val transportTest: String, val fcmAccepted: String, val fcmFailed: String, val fcmReceived: String,
    val foregroundAccepted: String, val foregroundFailed: String, val foregroundReceived: String
) {
    companion object {
        fun forContext(context: Context): NotificationTestStrings {
            LanguageSettingsStore.ensureInitialized(context)
            return if (LanguageSettingsStore.language.value == AppLanguage.EN) en else ru
        }

        private val ru = NotificationTestStrings(
            "Тестирование уведомлений", "Профиль для аватара", "Шаблон",
            listOf("Одно сообщение", "Десять сообщений", "Длинный текст", "Фото", "Виды вложений", "Три чата", "Шесть чатов", "Десять чатов", "Скрытое превью", "Карточка при закрытом PIN"),
            "Показать в шторке", "Очистить тестовые карточки", "Отправить тест через сервер",
            "Выбери существующий личный чат с тестовым контактом. Он получит настоящее сообщение.",
            "Тестовое сообщение поставлено в очередь", "Проверь разрешение Android, настройки уведомлений и активный профиль",
            "Карточки опубликованы", "Проверка уведомлений AnonGram",
            "Это длинное сообщение для проверки переноса текста и раскрытия карточки. Каждый абзац должен читаться после раскрытия уведомления.",
            "Тестовый профиль",
            "Канал доставки", "Google Push (FCM)", "Фоновая служба (WebSocket)",
            "Проверить канал", "Google принял сигнал", "Google Push не отправлен. Проверь статус регистрации.",
            "Сигнал Google Push получен",
            "Сигнал отправлен по WebSocket", "Запусти фоновую службу и дождись подключения",
            "Сигнал WebSocket получен фоновой службой"
        )
        private val en = NotificationTestStrings(
            "Notification testing", "Avatar profile", "Template",
            listOf("One message", "Ten messages", "Long text", "Photo", "Attachment types", "Three chats", "Six chats", "Ten chats", "Hidden preview", "Locked PIN card"),
            "Show in notification shade", "Clear test cards", "Send a server test",
            "Choose an existing direct chat with a test contact. They will receive a real message.",
            "Test message queued", "Check Android permission, notification settings and your active profile",
            "Test cards posted", "AnonGram notification test",
            "This long message checks text wrapping and expansion. Each paragraph should be legible when the notification is expanded.",
            "Test profile",
            "Delivery channel", "Google Push (FCM)", "Foreground service (WebSocket)",
            "Test delivery channel", "Google accepted the signal", "Google Push could not be sent. Check the registration status.",
            "Google Push signal received",
            "Signal sent over WebSocket", "Start the foreground service and wait for it to connect",
            "WebSocket signal received by the foreground service"
        )
    }
}
