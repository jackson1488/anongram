package com.anongram.app.features.settings.devices.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore

data class SessionTtlOption(
    val seconds: Long,
    val labelRu: String,
    val labelEn: String
) {
    fun label(lang: AppLanguage): String = if (lang == AppLanguage.RU) labelRu else labelEn
}

val AUTO_TERMINATE_OPTIONS: List<SessionTtlOption> = listOf(
    SessionTtlOption(1L * 86400L, "1 день", "1 day"),
    SessionTtlOption(3L * 86400L, "3 дня", "3 days"),
    SessionTtlOption(5L * 86400L, "5 дней", "5 days"),
    SessionTtlOption(7L * 86400L, "1 неделя", "1 week"),
    SessionTtlOption(14L * 86400L, "2 недели", "2 weeks"),
    SessionTtlOption(21L * 86400L, "3 недели", "3 weeks"),
    SessionTtlOption(30L * 86400L, "1 месяц", "1 month"),
    SessionTtlOption(60L * 86400L, "2 месяца", "2 months"),
    SessionTtlOption(90L * 86400L, "3 месяца", "3 months"),
    SessionTtlOption(150L * 86400L, "5 месяцев", "5 months"),
    SessionTtlOption(180L * 86400L, "6 месяцев", "6 months"),
    SessionTtlOption(240L * 86400L, "8 месяцев", "8 months"),
    SessionTtlOption(270L * 86400L, "9 месяцев", "9 months"),
    SessionTtlOption(300L * 86400L, "10 месяцев", "10 months"),
    SessionTtlOption(365L * 86400L, "1 год ровно", "1 year exact")
)

fun closestTtlOption(secs: Long): SessionTtlOption =
    AUTO_TERMINATE_OPTIONS.minByOrNull { kotlin.math.abs(it.seconds - secs) }
        ?: AUTO_TERMINATE_OPTIONS[10]

data class DevicesStrings(
    val title: String,
    val back: String,
    val heroDescription: String,
    val connectDeviceButton: String,
    val connectPinSubtitle: String,
    val thisDeviceSection: String,
    val masterDeviceBadge: String,
    val linkedDeviceBadge: String,
    val onlineLabel: String,
    val terminateOtherSessions: String,
    val terminateOtherSessionsHint: String,
    val terminateOtherConfirmTitle: String,
    val terminateOtherConfirmBody: String,
    val terminateOtherSuccess: String,
    val activeSessionsSection: String,
    val officialAppsFooter: String,
    val autoTerminateSection: String,
    val autoTerminateIfAwayFor: String,
    val autoTerminateTitle: String,
    val autoTerminateSave: String,
    val autoTerminateSavedToast: String,
    val loadingDevices: String,
    val loadErrorFallback: String,
    val retryAction: String,
    val noOtherDevices: String,
    val currentBadge: String,
    val detailAppLabel: String,
    val detailLocationPrivacyLabel: String,
    val detailAcceptSecretChats: String,
    val detailAcceptSecretChatsDesc: String,
    val detailAcceptCalls: String,
    val detailAcceptCallsDesc: String,
    val terminateSessionButton: String,
    val revokeConfirmTitle: String,
    val revokeConfirmBody: (String) -> String,
    val cancel: String,
    val revokeSuccess: String,
    val revokeFailed: String,
    val onlineHardwareKeystore: String = onlineLabel,
    val deviceIdPrefix: String = "ID:",
    val linkQrButton: String = connectDeviceButton,
    val linkMasterOnlyNotice: String = ""
)

object DevicesI18n {
    private val ru = DevicesStrings(
        title = "Устройства",
        back = "Назад",
        heroDescription = "Вы можете зайти в приложения AnonGram для компьютера или браузера с помощью QR-кода.",
        connectDeviceButton = "Подключить устройство",
        connectPinSubtitle = "Подтвердите код-пароль перед добавлением нового устройства",
        thisDeviceSection = "Это устройство",
        masterDeviceBadge = "Мастер",
        linkedDeviceBadge = "Связано",
        onlineLabel = "в сети",
        terminateOtherSessions = "Завершить все другие сеансы",
        terminateOtherSessionsHint = "Выйти на всех устройствах, кроме этого.",
        terminateOtherConfirmTitle = "Завершить все другие сеансы?",
        terminateOtherConfirmBody = "Все остальные устройства будут немедленно отключены от вашего аккаунта.",
        terminateOtherSuccess = "Все остальные сеансы завершены",
        activeSessionsSection = "Активные сеансы",
        officialAppsFooter = "Приложения AnonGram доступны для Android, iOS, iPad, Windows, macOS и Linux.",
        autoTerminateSection = "Автоматически завершать сеансы",
        autoTerminateIfAwayFor = "Если не в сети",
        autoTerminateTitle = "Таймер автозавершения сеансов",
        autoTerminateSave = "Применить",
        autoTerminateSavedToast = "Срок автозавершения обновлён",
        loadingDevices = "Загрузка сеансов…",
        loadErrorFallback = "Не удалось загрузить устройства",
        retryAction = "Повторить",
        noOtherDevices = "Других активных сеансов нет",
        currentBadge = "Текущее",
        detailAppLabel = "Приложение",
        detailLocationPrivacyLabel = "Локация только на устройствах (сервер не знает)",
        detailAcceptSecretChats = "Принимать секретные чаты",
        detailAcceptSecretChatsDesc = "Использовать это устройство для секретных чатов",
        detailAcceptCalls = "Принимать звонки",
        detailAcceptCallsDesc = "Использовать это устройство для звонков",
        terminateSessionButton = "Завершить сеанс",
        revokeConfirmTitle = "Завершить этот сеанс?",
        revokeConfirmBody = { name ->
            "Устройство «$name» потеряет доступ к аккаунту и новым ключам."
        },
        cancel = "Отмена",
        revokeSuccess = "Сеанс завершён",
        revokeFailed = "Не удалось завершить сеанс"
    )

    private val en = DevicesStrings(
        title = "Devices",
        back = "Back",
        heroDescription = "Log in to AnonGram Desktop or Web on another device using a QR code.",
        connectDeviceButton = "Link Desktop Device",
        connectPinSubtitle = "Confirm passcode before linking a new device",
        thisDeviceSection = "This device",
        masterDeviceBadge = "Master",
        linkedDeviceBadge = "Linked",
        onlineLabel = "online",
        terminateOtherSessions = "Terminate all other sessions",
        terminateOtherSessionsHint = "Logs out all devices except for this one.",
        terminateOtherConfirmTitle = "Terminate all other sessions?",
        terminateOtherConfirmBody = "All other linked sessions will be disconnected immediately.",
        terminateOtherSuccess = "All other sessions terminated",
        activeSessionsSection = "Active sessions",
        officialAppsFooter = "AnonGram apps are available for Android, iOS, iPad, Windows, macOS and Linux.",
        autoTerminateSection = "Automatically terminate old sessions",
        autoTerminateIfAwayFor = "If inactive for",
        autoTerminateTitle = "Auto-terminate inactive sessions",
        autoTerminateSave = "Save",
        autoTerminateSavedToast = "Auto-terminate timeout updated",
        loadingDevices = "Loading sessions…",
        loadErrorFallback = "Failed to load devices",
        retryAction = "Retry",
        noOtherDevices = "No other active sessions",
        currentBadge = "Current",
        detailAppLabel = "Application",
        detailLocationPrivacyLabel = "Local-only region context (server never stores)",
        detailAcceptSecretChats = "Accept secret chats",
        detailAcceptSecretChatsDesc = "Use this device for E2EE secret chats",
        detailAcceptCalls = "Accept calls",
        detailAcceptCallsDesc = "Use this device for voice and video calls",
        terminateSessionButton = "Terminate session",
        revokeConfirmTitle = "Terminate session?",
        revokeConfirmBody = { name ->
            "Device \"$name\" will be signed out immediately."
        },
        cancel = "Cancel",
        revokeSuccess = "Session terminated",
        revokeFailed = "Failed to terminate session"
    )

    val current: DevicesStrings
        @Composable
        get() {
            val lang by LanguageSettingsStore.language.collectAsState()
            return if (lang == AppLanguage.RU) ru else en
        }
}
