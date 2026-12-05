package com.anongram.app.features.nearby.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore

data class NearbyStrings(
    val exchangeTitle: String,
    val exchangeSubtitle: String,
    val tabMyQr: String,
    val tabScanQr: String,
    val tabNearby: String,
    val openFullscreenQrHint: String,
    val nearbyTitle: String,
    val nearbyPrivacyNote: String,
    val filterAll: String,
    val filterBluetooth: String,
    val filterWifi: String,
    val bluetoothOffBanner: String,
    val enableBluetoothPermBtn: String,
    val searchingPeers: String,
    val noPeersYet: String,
    val tapToConnect: String,
    val sasTitle: String,
    val sasSubtitle: String,
    val sasConfirmBtn: String,
    val sasRejectBtn: String,
    val connectingPeer: String,
    val addByQrOrNearbyAction: String,
    val addByQrOrNearbySubtitle: String,
    val waveHeaderTitle: String,
    val bleStatusScanning: String,
    val bleStatusPaused: String,
    val youVisibleLabel: String,
    val youHiddenLabel: String,
    val waveOutLabel: String,
    val waveInLabel: String,
    val waveDuplexLabel: String,
    val qrFallbackButton: String,
    val myOfflineQrButton: String,
    val grantBothAccessHint: String,
    val privacyLocalBadgeHidden: String,
    val privacyLocalBadgeVisible: String,
    val peerReadyToAdd: String,
    val connectAndAddButton: String,
    val anonLabel: String
)

object NearbyI18n {
    val ru = NearbyStrings(
        exchangeTitle = "Обмен контактами",
        exchangeSubtitle = "Добавляйте людей по публичному ключу через QR или локально без интернета",
        tabMyQr = "Мой QR",
        tabScanQr = "Сканер + Галерея",
        tabNearby = "Поблизости",
        openFullscreenQrHint = "Нажмите на QR-код, чтобы открыть на весь экран",
        nearbyTitle = "Устройства поблизости",
        nearbyPrivacyNote = "Эфемерный маячок виден только пока открыт этот экран. Настройки приватности фото и «О себе» соблюдаются локально.",
        filterAll = "Все (BLE + Wi-Fi)",
        filterBluetooth = "Bluetooth",
        filterWifi = "Wi-Fi",
        bluetoothOffBanner = "Выдайте доступ к Bluetooth на обоих устройствах, чтобы видеть аватарки и имена без сети",
        enableBluetoothPermBtn = "Дать доступ",
        searchingPeers = "Радар активен • ждём волну рядом…",
        noPeersYet = "Откройте «Поблизости» и выдайте доступ Bluetooth на обоих телефонах — или сканируйте оффлайн-QR.",
        tapToConnect = "Нажмите на волну, чтобы добавить контакт",
        sasTitle = "Сверка кода поблизости",
        sasSubtitle = "Убедитесь, что этот 4-значный код совпадает на экране второго устройства:",
        sasConfirmBtn = "Коды совпадают",
        sasRejectBtn = "Отклонить",
        connectingPeer = "Обмен ключами без интернета…",
        addByQrOrNearbyAction = "QR / Люди рядом",
        addByQrOrNearbySubtitle = "Bluetooth-волна, оффлайн-QR или сканер",
        waveHeaderTitle = "Люди рядом",
        bleStatusScanning = "BLE • Поиск",
        bleStatusPaused = "BLE • Пауза",
        youVisibleLabel = "Вы • Видимый",
        youHiddenLabel = "Вы • Скрытый",
        waveOutLabel = "От центра",
        waveInLabel = "К центру",
        waveDuplexLabel = "Дуплекс",
        qrFallbackButton = "Сканер QR",
        myOfflineQrButton = "Мой оффлайн QR",
        grantBothAccessHint = "Для работы по Bluetooth доступ должны выдать оба телефона. Запасной вариант — оффлайн-QR.",
        privacyLocalBadgeHidden = "Приватность локально: скрытые поля не передаются",
        privacyLocalBadgeVisible = "Приватность локально: профиль виден по настройкам",
        peerReadyToAdd = "Рядом • готов к обмену ключами",
        connectAndAddButton = "Добавить по волне",
        anonLabel = "Анон"
    )

    val en = NearbyStrings(
        exchangeTitle = "Contact Exchange",
        exchangeSubtitle = "Exchange public keys via QR or locally offline without internet",
        tabMyQr = "My QR",
        tabScanQr = "Scanner + Gallery",
        tabNearby = "Nearby",
        openFullscreenQrHint = "Tap QR code to expand fullscreen",
        nearbyTitle = "Nearby Devices",
        nearbyPrivacyNote = "Only a random ephemeral beacon is advertised while open. Your photo & bio privacy settings apply locally.",
        filterAll = "All (BLE + Wi-Fi)",
        filterBluetooth = "Bluetooth",
        filterWifi = "Wi-Fi",
        bluetoothOffBanner = "Grant Bluetooth access on both devices to discover avatars and names offline",
        enableBluetoothPermBtn = "Grant Access",
        searchingPeers = "Radar active • waiting for nearby wave…",
        noPeersYet = "Open Nearby and grant Bluetooth access on both phones — or use offline QR scanner as fallback.",
        tapToConnect = "Tap peer wave to add contact",
        sasTitle = "Verify Nearby Code",
        sasSubtitle = "Confirm this 4-digit SAS code matches on the other person's screen:",
        sasConfirmBtn = "Codes Match",
        sasRejectBtn = "Reject",
        connectingPeer = "Exchanging keys offline…",
        addByQrOrNearbyAction = "QR / Nearby People",
        addByQrOrNearbySubtitle = "Bluetooth wave, offline QR or scanner",
        waveHeaderTitle = "People Nearby",
        bleStatusScanning = "BLE • Scanning",
        bleStatusPaused = "BLE • Paused",
        youVisibleLabel = "You • Visible",
        youHiddenLabel = "You • Hidden",
        waveOutLabel = "Outward",
        waveInLabel = "Inward",
        waveDuplexLabel = "Duplex",
        qrFallbackButton = "QR Scanner",
        myOfflineQrButton = "My Offline QR",
        grantBothAccessHint = "Both devices must grant Bluetooth permission. Offline QR scanner is always ready as fallback.",
        privacyLocalBadgeHidden = "Local privacy: hidden fields stripped",
        privacyLocalBadgeVisible = "Local privacy: sharing per your rules",
        peerReadyToAdd = "Nearby • ready to exchange keys",
        connectAndAddButton = "Add via Wave",
        anonLabel = "Anon"
    )

    val current: NearbyStrings
        @Composable
        get() {
            val lang by LanguageSettingsStore.language.collectAsState()
            return remember(lang) { if (lang == AppLanguage.RU) ru else en }
        }
}
