package com.anongram.app.features.transfer.offline.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore

interface OfflineTransferStrings {
    val offlineLoginTitle: String
    val offlineLoginSubtitle: String
    val offlineLoginBadgeWifiDirect: String
    val offlineLoginBadgeLan: String
    val offlineLoginBadgeBluetooth: String
    val offlineStagePreparing: String
    val offlineStageWaiting: String
    val offlineStageConnecting: String
    val offlineStageTransferring: String
    val offlineStageImporting: String
    val offlineStageDone: String
    val offlineStageErrorPrefix: String
    val offlineRetryButton: String

    val permissionSheetTitle: String
    val permissionSheetSubtitle: String
    val permissionBulletBluetooth: String
    val permissionBulletWifiDirect: String
    val permissionBulletE2ee: String
    val permissionGrantButton: String
    val permissionLaterButton: String
    val permissionDeniedToast: String

    val noInternetCardTitle: String
    val noInternetCardBody: String
    val noInternetCardButton: String

    val btIconContentDesc: String
    val qrIconContentDesc: String

    // Master-hosted SHAREit mode (v595)
    val shareOfflineButton: String
    val masterHostTitle: String
    val masterHostSubtitle: String
    val masterHostPinLabel: String
    val masterHostLanLabel: String
    val masterHostWaitingHint: String
    val masterHostSuccessToast: String
    val connectToMasterButton: String
    val connectToMasterSheetTitle: String
    val connectToMasterSheetSubtitle: String
    val scanMasterQrButton: String
    val lanDirectDivider: String
    val lanHostPlaceholder: String
    val lanPinPlaceholder: String
    val lanSearchingMaster: String
    val lanFoundMasterPrefix: String
    val lanConnectButton: String
    val lanInvalidInputToast: String
    val qrNotMasterHostToast: String
    val offlineChatsImportedToast: String
}

object OfflineTransferStringsRu : OfflineTransferStrings {
    override val offlineLoginTitle = "Оффлайн-вход"
    override val offlineLoginSubtitle =
        "Отсканируйте этот QR-код с основного устройства для прямой зашифрованной передачи без интернета."
    override val offlineLoginBadgeWifiDirect = "Wi-Fi Direct • до 80 МБ/с"
    override val offlineLoginBadgeLan = "Локальный Wi-Fi • до 80 МБ/с"
    override val offlineLoginBadgeBluetooth = "Bluetooth • прямое соединение"
    override val offlineStagePreparing = "Подготовка локального E2EE-туннеля…"
    override val offlineStageWaiting = "Ожидание подключения с Master-устройства…"
    override val offlineStageConnecting = "Установка защищённого туннеля…"
    override val offlineStageTransferring = "Прямая передача аккаунта и чатов…"
    override val offlineStageImporting = "Перешифровка в локальную БД…"
    override val offlineStageDone = "Готово! Вход выполнен."
    override val offlineStageErrorPrefix = "Ошибка передачи: "
    override val offlineRetryButton = "Повторить"

    override val permissionSheetTitle = "Локальная передача без интернета"
    override val permissionSheetSubtitle =
        "Разрешите доступ к Bluetooth и устройствам поблизости, чтобы создать прямой защищённый туннель Wi-Fi Direct / Bluetooth."
    override val permissionBulletBluetooth = "Bluetooth — поиск устройства рядом и резервный канал"
    override val permissionBulletWifiDirect = "Wi-Fi Direct — перенос гигабайтов до 80 МБ/с без роутера"
    override val permissionBulletE2ee = "Данные шифруются E2EE и перешифровываются под ключ этого устройства"
    override val permissionGrantButton = "Разрешить и открыть оффлайн-QR"
    override val permissionLaterButton = "Позже"
    override val permissionDeniedToast = "Нужны разрешения Bluetooth / Устройства поблизости"

    override val noInternetCardTitle = "Нет подключения к серверу"
    override val noInternetCardBody =
        "Вы можете войти локально через Bluetooth / Wi-Fi Direct без интернета и сразу пользоваться чатами — сессия активируется сама, как только появится сеть."
    override val noInternetCardButton = "Оффлайн-вход (Bluetooth / Wi-Fi)"

    override val btIconContentDesc = "Оффлайн-вход по Bluetooth / Wi-Fi Direct"
    override val qrIconContentDesc = "Обычный QR-вход через сервер"

    override val shareOfflineButton = "Передать оффлайн (SHAREit)"
    override val masterHostTitle = "Передача без интернета"
    override val masterHostSubtitle =
        "Откройте «Оффлайн-вход → Подключиться к Master» на новом устройстве и отсканируйте этот QR или введите локальный адрес и PIN."
    override val masterHostPinLabel = "PIN-код"
    override val masterHostLanLabel = "Локальный адрес"
    override val masterHostWaitingHint = "Ожидание подключения (Wi-Fi Direct / LAN / BLE)…"
    override val masterHostSuccessToast = "Аккаунт передан оффлайн!"
    override val connectToMasterButton = "Подключиться к Master (SHAREit)"
    override val connectToMasterSheetTitle = "Подключиться к Master"
    override val connectToMasterSheetSubtitle =
        "На основном устройстве откройте «Устройства → Передать оффлайн (SHAREit)», затем отсканируйте QR или введите PIN."
    override val scanMasterQrButton = "Сканировать QR с Master"
    override val lanDirectDivider = "или по локальной сети (IP + PIN)"
    override val lanHostPlaceholder = "IP:порт (например 192.168.1.5:41234)"
    override val lanPinPlaceholder = "4-значный PIN с Master"
    override val lanSearchingMaster = "Поиск Master в локальной сети…"
    override val lanFoundMasterPrefix = "Найден Master: "
    override val lanConnectButton = "Подключиться"
    override val lanInvalidInputToast = "Введите корректный IP:порт и 4-значный PIN"
    override val qrNotMasterHostToast = "Это не QR-код Master-хоста (откройте «Передать оффлайн» на Master)"
    override val offlineChatsImportedToast = "Чаты и медиа перенесены оффлайн"
}

object OfflineTransferStringsEn : OfflineTransferStrings {
    override val offlineLoginTitle = "Offline Sign-In"
    override val offlineLoginSubtitle =
        "Scan this QR code from your primary device for direct encrypted transfer without internet."
    override val offlineLoginBadgeWifiDirect = "Wi-Fi Direct • up to 80 MB/s"
    override val offlineLoginBadgeLan = "Local Wi-Fi • up to 80 MB/s"
    override val offlineLoginBadgeBluetooth = "Bluetooth • direct link"
    override val offlineStagePreparing = "Preparing local E2EE tunnel…"
    override val offlineStageWaiting = "Waiting for primary device to connect…"
    override val offlineStageConnecting = "Establishing encrypted tunnel…"
    override val offlineStageTransferring = "Direct account & chats transfer…"
    override val offlineStageImporting = "Re-encrypting into local database…"
    override val offlineStageDone = "Done! Signed in."
    override val offlineStageErrorPrefix = "Transfer error: "
    override val offlineRetryButton = "Retry"

    override val permissionSheetTitle = "Local Transfer Without Internet"
    override val permissionSheetSubtitle =
        "Allow Bluetooth and Nearby Devices access to create a direct encrypted Wi-Fi Direct / Bluetooth tunnel."
    override val permissionBulletBluetooth = "Bluetooth — nearby discovery, handshake & fallback"
    override val permissionBulletWifiDirect = "Wi-Fi Direct — transfer gigabytes at up to 80 MB/s without a router"
    override val permissionBulletE2ee = "End-to-end encrypted in transit and re-encrypted under this device's Keystore"
    override val permissionGrantButton = "Allow & open Offline QR"
    override val permissionLaterButton = "Later"
    override val permissionDeniedToast = "Bluetooth / Nearby Devices permissions are required"

    override val noInternetCardTitle = "No server connection"
    override val noInternetCardBody =
        "You can sign in locally via Bluetooth / Wi-Fi Direct without internet and use your chats right away — the session will activate automatically once online."
    override val noInternetCardButton = "Offline Sign-In (Bluetooth / Wi-Fi)"

    override val btIconContentDesc = "Offline sign-in via Bluetooth / Wi-Fi Direct"
    override val qrIconContentDesc = "Standard QR sign-in via server"

    override val shareOfflineButton = "Share Offline (SHAREit)"
    override val masterHostTitle = "Offline Direct Transfer"
    override val masterHostSubtitle =
        "On the new device open Offline Sign-In → Connect to Master, then scan this QR or enter the local address & PIN."
    override val masterHostPinLabel = "Session PIN"
    override val masterHostLanLabel = "Local Address"
    override val masterHostWaitingHint = "Waiting for peer (Wi-Fi Direct / LAN / BLE)…"
    override val masterHostSuccessToast = "Account transferred offline!"
    override val connectToMasterButton = "Connect to Master (SHAREit)"
    override val connectToMasterSheetTitle = "Connect to Master"
    override val connectToMasterSheetSubtitle =
        "On your primary device open Devices → Share Offline (SHAREit), then scan its QR or enter the PIN."
    override val scanMasterQrButton = "Scan Master QR"
    override val lanDirectDivider = "or over Local Wi-Fi (IP + PIN)"
    override val lanHostPlaceholder = "IP:port (e.g. 192.168.1.5:41234)"
    override val lanPinPlaceholder = "4-digit PIN from Master"
    override val lanSearchingMaster = "Searching for Master on local Wi-Fi…"
    override val lanFoundMasterPrefix = "Found Master: "
    override val lanConnectButton = "Connect"
    override val lanInvalidInputToast = "Enter a valid IP:port and 4-digit PIN"
    override val qrNotMasterHostToast = "Not a Master Host QR (open Share Offline on Master)"
    override val offlineChatsImportedToast = "Chats & media imported offline"
}

object OfflineTransferI18n {
    val current: OfflineTransferStrings
        @Composable
        get() {
            val lang by LanguageSettingsStore.language.collectAsState()
            return if (lang == AppLanguage.RU) OfflineTransferStringsRu else OfflineTransferStringsEn
        }
}
