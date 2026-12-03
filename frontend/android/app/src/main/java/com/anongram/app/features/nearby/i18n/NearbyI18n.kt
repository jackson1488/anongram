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
    val addByQrOrNearbySubtitle: String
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
        nearbyPrivacyNote = "Эфемерный маячок виден только пока открыт этот экран. Постоянный ключ не транслируется в эфир.",
        filterAll = "Все (BLE + Wi-Fi)",
        filterBluetooth = "Bluetooth",
        filterWifi = "Wi-Fi",
        bluetoothOffBanner = "Включите Bluetooth и выдайте разрешение, чтобы находить устройства без Wi-Fi",
        enableBluetoothPermBtn = "Подключить Bluetooth",
        searchingPeers = "Ищем устройства AnonGram рядом…",
        noPeersYet = "Пока никого нет рядом. Откройте «Обмен контактами → Поблизости» на втором телефоне.",
        tapToConnect = "Нажмите, чтобы обменяться ключами",
        sasTitle = "Сверка кода поблизости",
        sasSubtitle = "Убедитесь, что этот 4-значный код совпадает на экране второго устройства:",
        sasConfirmBtn = "Коды совпадают",
        sasRejectBtn = "Отклонить",
        connectingPeer = "Локальный обмен ключами…",
        addByQrOrNearbyAction = "QR / Устройства поблизости",
        addByQrOrNearbySubtitle = "Сканировать QR, показать свой или найти через Bluetooth / Wi-Fi"
    )

    val en = NearbyStrings(
        exchangeTitle = "Contact Exchange",
        exchangeSubtitle = "Exchange public keys via QR or locally offline without internet",
        tabMyQr = "My QR",
        tabScanQr = "Scanner + Gallery",
        tabNearby = "Nearby",
        openFullscreenQrHint = "Tap QR code to expand fullscreen",
        nearbyTitle = "Nearby Devices",
        nearbyPrivacyNote = "Only a random ephemeral beacon is advertised while this screen is open.",
        filterAll = "All (BLE + Wi-Fi)",
        filterBluetooth = "Bluetooth",
        filterWifi = "Wi-Fi",
        bluetoothOffBanner = "Enable Bluetooth permission and adapter to discover offline peers without Wi-Fi",
        enableBluetoothPermBtn = "Enable Bluetooth",
        searchingPeers = "Scanning nearby AnonGram devices…",
        noPeersYet = "No nearby devices yet. Open Contact Exchange -> Nearby on the other phone.",
        tapToConnect = "Tap to exchange public keys",
        sasTitle = "Verify Nearby Code",
        sasSubtitle = "Confirm this 4-digit SAS code matches on the other person's screen:",
        sasConfirmBtn = "Codes Match",
        sasRejectBtn = "Reject",
        connectingPeer = "Exchanging keys locally…",
        addByQrOrNearbyAction = "QR / Nearby Devices",
        addByQrOrNearbySubtitle = "Scan QR, show yours, or connect via Bluetooth / Wi-Fi"
    )

    val current: NearbyStrings
        @Composable
        get() {
            val lang by LanguageSettingsStore.language.collectAsState()
            return remember(lang) { if (lang == AppLanguage.RU) ru else en }
        }
}
