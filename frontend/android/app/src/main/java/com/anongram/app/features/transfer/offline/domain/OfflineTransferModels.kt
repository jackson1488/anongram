package com.anongram.app.features.transfer.offline.domain

import android.net.Uri
import org.json.JSONObject

/**
 * Делегированный сертификат (подписанный Master-ключами Ed25519 + ML-DSA),
 * дающий доверенному не-мастер устройству B право подключать новые устройства C (глубина 1).
 */
data class DelegationCert(
    val publicId: String,
    val deviceIdHex: String,
    val devicePkHex: String,
    val issuedAtSec: Long,
    val expiresAtSec: Long,
    val ed25519Hex: String,
    val mldsaBase64: String
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("publicId", publicId)
        put("deviceIdHex", deviceIdHex)
        put("devicePkHex", devicePkHex)
        put("issuedAt", issuedAtSec)
        put("expiresAt", expiresAtSec)
        put("ed25519Hex", ed25519Hex)
        put("mldsaBase64", mldsaBase64)
    }

    companion object {
        fun fromJson(obj: JSONObject?): DelegationCert? {
            obj ?: return null
            val devId = obj.optString("deviceIdHex", "").trim()
            val devPk = obj.optString("devicePkHex", "").trim()
            if (devId.isBlank() || devPk.isBlank()) return null
            return DelegationCert(
                publicId = obj.optString("publicId", "").trim(),
                deviceIdHex = devId,
                devicePkHex = devPk,
                issuedAtSec = obj.optLong("issuedAt", 0L),
                expiresAtSec = obj.optLong("expiresAt", 0L),
                ed25519Hex = obj.optString("ed25519Hex", "").trim(),
                mldsaBase64 = obj.optString("mldsaBase64", "").trim()
            )
        }
    }
}

/**
 * Оффлайн-сертификат устройства (выдан Master напрямую или через делегированную цепочку Master → B → C).
 * Хранится в KeystoreVault и автоматически активируется на сервере при первом выходе в сеть.
 */
data class OfflineDeviceCert(
    val publicId: String,
    val deviceIdHex: String,
    val devicePkHex: String,
    val deviceName: String,
    val platform: String = "android",
    val appVersion: String = "",
    val issuedAtSec: Long,
    val expiresAtSec: Long,
    val canSend: Boolean = true,
    val canDeleteEveryone: Boolean = true,
    val canManageDevices: Boolean = false,
    val certEd25519Hex: String,
    val certMldsaBase64: String = "",
    val delegationCert: DelegationCert? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("publicId", publicId)
        put("deviceIdHex", deviceIdHex)
        put("devicePkHex", devicePkHex)
        put("deviceName", deviceName)
        put("platform", platform)
        put("appVersion", appVersion)
        put("issuedAt", issuedAtSec)
        put("expiresAt", expiresAtSec)
        put("canSend", canSend)
        put("canDeleteEveryone", canDeleteEveryone)
        put("canManageDevices", canManageDevices)
        put("certEd25519Hex", certEd25519Hex)
        if (certMldsaBase64.isNotBlank()) put("certMldsaBase64", certMldsaBase64)
        delegationCert?.let { put("delegationCert", it.toJson()) }
    }

    companion object {
        fun fromJson(obj: JSONObject?): OfflineDeviceCert? {
            obj ?: return null
            val pid = obj.optString("publicId", "").trim()
            val devId = obj.optString("deviceIdHex", "").trim()
            val devPk = obj.optString("devicePkHex", "").trim()
            val edSig = obj.optString("certEd25519Hex", "").trim()
            if (pid.isBlank() || devId.isBlank() || devPk.isBlank() || edSig.isBlank()) return null
            return OfflineDeviceCert(
                publicId = pid,
                deviceIdHex = devId,
                devicePkHex = devPk,
                deviceName = obj.optString("deviceName", "Linked Device"),
                platform = obj.optString("platform", "android"),
                appVersion = obj.optString("appVersion", ""),
                issuedAtSec = obj.optLong("issuedAt", 0L),
                expiresAtSec = obj.optLong("expiresAt", 0L),
                canSend = obj.optBoolean("canSend", true),
                canDeleteEveryone = obj.optBoolean("canDeleteEveryone", true),
                canManageDevices = obj.optBoolean("canManageDevices", false),
                certEd25519Hex = edSig,
                certMldsaBase64 = obj.optString("certMldsaBase64", "").trim(),
                delegationCert = DelegationCert.fromJson(obj.optJSONObject("delegationCert"))
            )
        }
    }
}

enum class OfflineChannelKind {
    WIFI_DIRECT,
    LAN_TCP,
    BLUETOOTH_RFCOMM
}

enum class OfflineTransferStage {
    IDLE,
    PREPARING_HOTSPOT,
    WAITING_FOR_PEER,
    CONNECTING,
    TRANSFERRING,
    IMPORTING,
    DONE,
    ERROR
}

data class OfflineTransferProgress(
    val stage: OfflineTransferStage = OfflineTransferStage.IDLE,
    val channelKind: OfflineChannelKind? = null,
    val bytesTransferred: Long = 0L,
    val totalBytes: Long = 0L,
    val mbPerSec: Float = 0f,
    val errorMessage: String? = null
) {
    val progressFraction: Float
        get() = if (totalBytes > 0L) (bytesTransferred.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f

    val fraction: Float
        get() = progressFraction
}

/**
 * Компактный локальный QR URI для оффлайн-привязки (SHAREit-стиль):
 * - Режим получателя (`role=rx`, по умолчанию): новое устройство B показывает QR, Master сканирует.
 * - Режим Master-хоста (`role=host`): Master поднимает Wi-Fi Direct / LAN / BLE L2CAP и показывает QR,
 *   а новое устройство B (в т.ч. WayDroid или телефон за NAT) подключается исходящим соединением!
 * Полный гибридный ключ ML-KEM+X25519 передаётся первым фреймом туннеля и сверяется с `fp` (SHA-256),
 * чтобы QR-код всегда оставался компактным (~150 байт) и мгновенно сканировался.
 */
data class OfflineLinkUri(
    val fingerprintHex: String,
    val kemPublicKeyB64: String = "",
    val deviceName: String,
    val hotspotSsid: String = "",
    val hotspotPass: String = "",
    val lanHost: String = "",
    val lanPort: Int = 0,
    val btServiceUuid: String = "",
    val role: String = ROLE_RECEIVER
) {
    val isMasterHost: Boolean
        get() = role.equals(ROLE_MASTER_HOST, ignoreCase = true)

    fun buildUriString(): String {
        val b = Uri.Builder()
            .scheme("anongram")
            .authority("p2p-link")
            .appendQueryParameter("v", "1")
            .appendQueryParameter("fp", fingerprintHex)
            .appendQueryParameter("name", deviceName.take(40))
        if (isMasterHost) b.appendQueryParameter("role", ROLE_MASTER_HOST)
        if (hotspotSsid.isNotBlank()) b.appendQueryParameter("ssid", hotspotSsid)
        if (hotspotPass.isNotBlank()) b.appendQueryParameter("pass", hotspotPass)
        if (lanHost.isNotBlank() && lanPort > 0) b.appendQueryParameter("lan", "$lanHost:$lanPort")
        if (btServiceUuid.isNotBlank()) b.appendQueryParameter("bt", btServiceUuid)
        return b.build().toString()
    }

    fun toUriString(): String = buildUriString()

    companion object {
        const val ROLE_RECEIVER = "rx"
        const val ROLE_MASTER_HOST = "host"

        /**
         * 4-значный PIN-код сессии из отпечатка `fp` (для ручного подключения по локальному IP:порту
         * без камеры, например на WayDroid или ПК).
         */
        fun deriveShortPin(fingerprintHex: String): String {
            val clean = fingerprintHex.trim().lowercase().filter { it in '0'..'9' || it in 'a'..'f' }
            val prefix = clean.take(8).ifBlank { "1a2b3c4d" }
            val num = prefix.toLongOrNull(16) ?: 4829L
            return ((num % 9000L) + 1000L).toString()
        }

        fun parse(raw: String): OfflineLinkUri? {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("anongram://p2p-link", ignoreCase = true) &&
                !trimmed.startsWith("anongram://p2p-host", ignoreCase = true) &&
                !trimmed.startsWith("anongram://bt-link", ignoreCase = true)
            ) {
                return null
            }
            val uri = runCatching { Uri.parse(trimmed) }.getOrNull() ?: return null
            val fp = uri.getQueryParameter("fp").orEmpty().trim().lowercase()
            if (fp.length < 16) return null
            val pk = uri.getQueryParameter("pk").orEmpty().trim()
            val lanRaw = uri.getQueryParameter("lan").orEmpty().trim()
            val lanParts = lanRaw.split(":")
            val lanHost = lanParts.getOrNull(0).orEmpty()
            val lanPort = lanParts.getOrNull(1)?.toIntOrNull() ?: 0
            val defaultRole = if (trimmed.startsWith("anongram://p2p-host", ignoreCase = true)) {
                ROLE_MASTER_HOST
            } else {
                ROLE_RECEIVER
            }
            val role = uri.getQueryParameter("role").orEmpty().trim().lowercase().ifBlank { defaultRole }
            return OfflineLinkUri(
                fingerprintHex = fp,
                kemPublicKeyB64 = pk,
                deviceName = uri.getQueryParameter("name").orEmpty().ifBlank { "Android Device" },
                hotspotSsid = uri.getQueryParameter("ssid").orEmpty(),
                hotspotPass = uri.getQueryParameter("pass").orEmpty(),
                lanHost = lanHost,
                lanPort = lanPort,
                btServiceUuid = uri.getQueryParameter("bt").orEmpty(),
                role = role
            )
        }
    }
}

/**
 * Запись в «Истории сеансов» (завершённые и ожидающие оффлайн-отзыва устройства).
 */
data class SessionHistoryEntry(
    val id: String,
    val deviceIdHex: String,
    val deviceName: String,
    val platform: String,
    val appVersion: String,
    val startedAtSec: Long,
    val endedAtSec: Long,
    val pendingOfflineRevoke: Boolean = false,
    val linkMethod: String = "qr", // "qr" | "wifi_direct" | "lan" | "bluetooth"
    val addedByDeviceName: String = "",
    val revokeReason: String = "revoked_by_master"
) {
    val durationSec: Long
        get() = (endedAtSec - startedAtSec).coerceAtLeast(0L)

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("deviceIdHex", deviceIdHex)
        put("deviceName", deviceName)
        put("platform", platform)
        put("appVersion", appVersion)
        put("startedAtSec", startedAtSec)
        put("endedAtSec", endedAtSec)
        put("pendingOfflineRevoke", pendingOfflineRevoke)
        put("linkMethod", linkMethod)
        put("addedByDeviceName", addedByDeviceName)
        put("revokeReason", revokeReason)
    }

    companion object {
        fun fromJson(obj: JSONObject?): SessionHistoryEntry? {
            obj ?: return null
            val id = obj.optString("id", "").trim()
            val devId = obj.optString("deviceIdHex", "").trim()
            if (id.isBlank() || devId.isBlank()) return null
            return SessionHistoryEntry(
                id = id,
                deviceIdHex = devId,
                deviceName = obj.optString("deviceName", "Device"),
                platform = obj.optString("platform", "android"),
                appVersion = obj.optString("appVersion", ""),
                startedAtSec = obj.optLong("startedAtSec", 0L),
                endedAtSec = obj.optLong("endedAtSec", 0L),
                pendingOfflineRevoke = obj.optBoolean("pendingOfflineRevoke", false),
                linkMethod = obj.optString("linkMethod", "qr"),
                addedByDeviceName = obj.optString("addedByDeviceName", ""),
                revokeReason = obj.optString("revokeReason", "revoked_by_master")
            )
        }
    }
}
