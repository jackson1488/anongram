package com.anongram.app.features.push.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore

interface PushStrings {
    val foregroundServiceChannelName: String
    val foregroundServiceTitle: String
    val foregroundServiceConnected: String
    val foregroundServiceSyncing: String
    val foregroundServiceOffline: String
    val foregroundServiceStopAction: String

    val permissionTitle: String
    val permissionSubtitle: String
    val permissionBulletDelivery: String
    val permissionBulletNotifications: String
    val permissionBulletBackground: String
    val permissionContinueButton: String
    val permissionNotNowButton: String

    val notificationsScreenTitle: String
    val foregroundSectionTitle: String
    val foregroundEntrySubtitleOn: String
    val foregroundEntrySubtitleOff: String
    val foregroundStatusOn: String
    val foregroundStatusOff: String
    val foregroundHeroSubtitle: String
    val foregroundToggleTitle: String
    val foregroundToggleSubtitle: String

    val previewSectionLabel: String
    val previewNowLabel: String
    val customNotifCardTitle: String
    val customNotifHint: String
    val customNotifTitleLabel: String
    val customNotifBodyLabel: String
    val showStopActionTitle: String
    val showStopActionSubtitle: String
    val hideStatusBarIconTitle: String
    val hideStatusBarIconSubtitle: String
    val foregroundServiceSilentChannelName: String
    val hideStatusBarHiddenBadge: String
    val hideStatusBarSystemHint: String
    val hideStatusBarSystemButton: String

    val accentColorSectionTitle: String
    val accentColorThemeLabel: String
    val smallIconSectionTitle: String
    val smallIconHint: String
    val iconPresetDefault: String
    val iconPresetLock: String
    val iconPresetShield: String
    val iconPresetCloud: String
    val iconPresetSettings: String
    val iconPresetWeather: String
    val iconPresetNote: String

    val largeIconSectionTitle: String
    val largeIconNone: String
    val largeIconProfile: String
    val largeIconGallery: String
    val largeIconPickButton: String
    val largeIconPickedToast: String
    val largeIconPickErrorToast: String

    val customNotifSaveButton: String
    val customNotifResetButton: String
    val customNotifSavedToast: String
    val customNotifResetToast: String

    val mediaUploadChannelName: String
    val mediaUploadTitle: String
    val mediaUploadCompressing: String
    val mediaUploadEncrypting: String
    val mediaUploadUploading: String
    val mediaUploadWaitingNetwork: String
    val mediaUploadCancelAction: String
}

object PushStringsRu : PushStrings {
    override val foregroundServiceChannelName = "Фоновая служба доставки"
    override val foregroundServiceTitle = "AnonGram — защищённая синхронизация"
    override val foregroundServiceConnected = "E2EE-канал активен"
    override val foregroundServiceSyncing = "Синхронизация сообщений…"
    override val foregroundServiceOffline = "Ожидание сети…"
    override val foregroundServiceStopAction = "Отключить фон"

    override val permissionTitle = "Включите уведомления"
    override val permissionSubtitle =
        "Разрешите AnonGram отправлять уведомления, чтобы сообщения доходили в фоне и вы всегда оставались на связи."
    override val permissionBulletDelivery = "Мгновенная доставка сообщений даже в фоне"
    override val permissionBulletNotifications = "Уведомления о новых сообщениях и ответах"
    override val permissionBulletBackground = "Стабильная работа фонового E2EE-сервиса"
    override val permissionContinueButton = "Продолжить"
    override val permissionNotNowButton = "Позже"

    override val notificationsScreenTitle = "Уведомления и звуки"
    override val foregroundSectionTitle = "Фоновая служба доставки"
    override val foregroundEntrySubtitleOn = "Работает в фоне • настройка вида и маскировки"
    override val foregroundEntrySubtitleOff = "Выключена • сообщения дотягиваются при открытии"
    override val foregroundStatusOn = "Вкл"
    override val foregroundStatusOff = "Выкл"
    override val foregroundHeroSubtitle =
        "Настройте постоянное уведомление фонового E2EE-канала: текст, цвет, иконку и аватарку."
    override val foregroundToggleTitle = "Фоновая служба доставки"
    override val foregroundToggleSubtitle =
        "Держит защищённый канал в фоне. При выключении не запускается после перезахода."

    override val previewSectionLabel = "Предпросмотр в шторке"
    override val previewNowLabel = "сейчас"
    override val customNotifCardTitle = "Текст уведомления"
    override val customNotifHint =
        "Оставьте поля пустыми, чтобы использовать базовый текст и живой статус сети."
    override val customNotifTitleLabel = "Заголовок уведомления"
    override val customNotifBodyLabel = "Текст уведомления"
    override val showStopActionTitle = "Кнопка «Отключить фон»"
    override val showStopActionSubtitle = "Показывать действие «Отключить фон» в раскрытом уведомлении"
    override val hideStatusBarIconTitle = "Скрыть значок в строке состояния"
    override val hideStatusBarIconSubtitle =
        "Убирает иконку рядом с часами и с экрана блокировки (тихий канал без влияния на доставку)"
    override val foregroundServiceSilentChannelName = "Фоновая доставка (без значка в статус-баре)"
    override val hideStatusBarHiddenBadge = "Значок полностью скрыт в системе"
    override val hideStatusBarSystemHint =
        "Ваша система (HyperOS / Android) удерживает значок для фоновых служб. Отключите 1 тумблер этого канала — служба доставки продолжит работать 24/7, пуши сообщений не затронутся, а значок исчезнет полностью."
    override val hideStatusBarSystemButton = "Скрыть значок в настройках канала"

    override val accentColorSectionTitle = "Цвет акцента"
    override val accentColorThemeLabel = "Тема"
    override val smallIconSectionTitle = "Иконка маскировки слева"
    override val smallIconHint = "Показывается слева в шторке (в том числе на MIUI) и в статус-баре"
    override val iconPresetDefault = "AnonGram"
    override val iconPresetLock = "Замок"
    override val iconPresetShield = "Щит"
    override val iconPresetCloud = "Облако"
    override val iconPresetSettings = "Система"
    override val iconPresetWeather = "Погода"
    override val iconPresetNote = "Заметка"

    override val largeIconSectionTitle = "Своя картинка / аватарка слева"
    override val largeIconNone = "Только текст"
    override val largeIconProfile = "Из профиля"
    override val largeIconGallery = "Из галереи"
    override val largeIconPickButton = "Выбрать фото из галереи"
    override val largeIconPickedToast = "Картинка уведомления обновлена"
    override val largeIconPickErrorToast = "Не удалось загрузить картинку"

    override val customNotifSaveButton = "Применить"
    override val customNotifResetButton = "Сбросить"
    override val customNotifSavedToast = "Настройки уведомления применены"
    override val customNotifResetToast = "Восстановлен базовый вид"

    override val mediaUploadChannelName = "Фоновая отправка медиа"
    override val mediaUploadTitle = "Отправка медиа"
    override val mediaUploadCompressing = "Сжатие видео/фото…"
    override val mediaUploadEncrypting = "Шифрование…"
    override val mediaUploadUploading = "Отправка в чат…"
    override val mediaUploadWaitingNetwork = "Ожидание сети…"
    override val mediaUploadCancelAction = "Отменить"
}

object PushStringsEn : PushStrings {
    override val foregroundServiceChannelName = "Background Delivery Service"
    override val foregroundServiceTitle = "AnonGram — encrypted sync"
    override val foregroundServiceConnected = "E2EE channel active"
    override val foregroundServiceSyncing = "Syncing messages…"
    override val foregroundServiceOffline = "Waiting for network…"
    override val foregroundServiceStopAction = "Stop background"

    override val permissionTitle = "Turn on notifications"
    override val permissionSubtitle =
        "Please allow AnonGram to send you notifications so messages arrive in the background and you stay connected."
    override val permissionBulletDelivery = "Instant message delivery even in the background"
    override val permissionBulletNotifications = "Get notified about new messages and replies"
    override val permissionBulletBackground = "Reliable background E2EE sync service"
    override val permissionContinueButton = "Continue"
    override val permissionNotNowButton = "Not now"

    override val notificationsScreenTitle = "Notifications & Sounds"
    override val foregroundSectionTitle = "Background Delivery Service"
    override val foregroundEntrySubtitleOn = "Active in background • customize appearance & disguise"
    override val foregroundEntrySubtitleOff = "Disabled • messages catch up when app opens"
    override val foregroundStatusOn = "On"
    override val foregroundStatusOff = "Off"
    override val foregroundHeroSubtitle =
        "Customize the persistent E2EE background notification: text, accent color, icon and avatar."
    override val foregroundToggleTitle = "Background Delivery Service"
    override val foregroundToggleSubtitle =
        "Keeps encrypted sync alive in background. When off, stays off after restart."

    override val previewSectionLabel = "Notification shade preview"
    override val previewNowLabel = "now"
    override val customNotifCardTitle = "Notification text"
    override val customNotifHint =
        "Leave fields empty to keep the default title and live network status."
    override val customNotifTitleLabel = "Notification title"
    override val customNotifBodyLabel = "Notification text"
    override val showStopActionTitle = "“Stop background” button"
    override val showStopActionSubtitle = "Show “Stop background” in the expanded notification"
    override val hideStatusBarIconTitle = "Hide status bar icon"
    override val hideStatusBarIconSubtitle =
        "Hides the icon next to the clock and on lockscreen (silent channel, delivery unaffected)"
    override val foregroundServiceSilentChannelName = "Background delivery (hidden status icon)"
    override val hideStatusBarHiddenBadge = "Status bar icon fully hidden in system"
    override val hideStatusBarSystemHint =
        "Your OS (HyperOS / Android) forces an icon for foreground services. Turn off this single channel in system settings — background sync keeps running 24/7, chat notifications stay unaffected, and the status bar icon disappears completely."
    override val hideStatusBarSystemButton = "Hide icon in channel settings"

    override val accentColorSectionTitle = "Accent color"
    override val accentColorThemeLabel = "Theme"
    override val smallIconSectionTitle = "Left disguise icon"
    override val smallIconHint = "Shown on the left in the shade (including MIUI) and in the status bar"
    override val iconPresetDefault = "AnonGram"
    override val iconPresetLock = "Lock"
    override val iconPresetShield = "Shield"
    override val iconPresetCloud = "Cloud"
    override val iconPresetSettings = "System"
    override val iconPresetWeather = "Weather"
    override val iconPresetNote = "Note"

    override val largeIconSectionTitle = "Custom image / avatar on left"
    override val largeIconNone = "Text only"
    override val largeIconProfile = "Profile"
    override val largeIconGallery = "Gallery"
    override val largeIconPickButton = "Choose photo from gallery"
    override val largeIconPickedToast = "Notification image updated"
    override val largeIconPickErrorToast = "Failed to load image"

    override val customNotifSaveButton = "Apply"
    override val customNotifResetButton = "Reset"
    override val customNotifSavedToast = "Notification settings applied"
    override val customNotifResetToast = "Default appearance restored"

    override val mediaUploadChannelName = "Background media uploads"
    override val mediaUploadTitle = "Sending media"
    override val mediaUploadCompressing = "Compressing media…"
    override val mediaUploadEncrypting = "Encrypting…"
    override val mediaUploadUploading = "Uploading to chat…"
    override val mediaUploadWaitingNetwork = "Waiting for network…"
    override val mediaUploadCancelAction = "Cancel"
}

object PushI18n {
    val current: PushStrings
        @Composable
        get() {
            val lang by LanguageSettingsStore.language.collectAsState()
            return if (lang == AppLanguage.RU) PushStringsRu else PushStringsEn
        }

    fun snapshot(): PushStrings =
        if (LanguageSettingsStore.language.value == AppLanguage.RU) PushStringsRu else PushStringsEn
}
