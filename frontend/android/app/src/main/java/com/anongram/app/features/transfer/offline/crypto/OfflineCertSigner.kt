package com.anongram.app.features.transfer.offline.crypto

import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.domain.model.SeedPhrase
import com.anongram.app.features.transfer.offline.domain.DelegationCert
import com.anongram.app.features.transfer.offline.domain.OfflineDeviceCert

/**
 * Криптографическая подпись оффлайн-сертификатов устройств:
 * - прямой сертификат от Master (`Ed25519 + ML-DSA`);
 * - делегированный сертификат от Master для доверенного не-мастер устройства B (`canManageDevices = true`);
 * - дочерний сертификат от B для C (глубина 1, подписан `deviceSeedHex` устройства B);
 * - доказательство владения (`nonce`) при активации сертификата на сервере.
 */
object OfflineCertSigner {

    private const val DEFAULT_CERT_TTL_SECS = 30L * 24L * 3600L // 30 дней на первичную активацию

    fun signDirectOfflineCert(
        seedPhrase: SeedPhrase,
        publicId: String,
        deviceIdHex: String,
        devicePkHex: String,
        deviceName: String,
        platform: String = "android",
        appVersion: String = "",
        canSend: Boolean = true,
        canDeleteEveryone: Boolean = true,
        canManageDevices: Boolean = false,
        nowSec: Long = System.currentTimeMillis() / 1000L
    ): OfflineDeviceCert {
        val cleanPid = publicId.trim().lowercase()
        val cleanDevId = deviceIdHex.trim().lowercase()
        val cleanDevPk = devicePkHex.trim().lowercase()
        val expiresAt = nowSec + DEFAULT_CERT_TTL_SECS
        val extra = listOf(
            cleanDevId,
            cleanDevPk,
            expiresAt.toString(),
            if (canSend) "1" else "0",
            if (canDeleteEveryone) "1" else "0",
            if (canManageDevices) "1" else "0"
        ).joinToString("|")
        val msg = KeyGenerator.buildAuthSigningMessage(
            action = "offline_cert",
            publicId = cleanPid,
            nonce = nowSec.toString(),
            extra = extra
        )
        val hybrid = KeyGenerator.signHybridWithSeedPhrase(seedPhrase, msg)
        return OfflineDeviceCert(
            publicId = cleanPid,
            deviceIdHex = cleanDevId,
            devicePkHex = cleanDevPk,
            deviceName = deviceName,
            platform = platform,
            appVersion = appVersion,
            issuedAtSec = nowSec,
            expiresAtSec = expiresAt,
            canSend = canSend,
            canDeleteEveryone = canDeleteEveryone,
            canManageDevices = canManageDevices,
            certEd25519Hex = hybrid.ed25519Hex,
            certMldsaBase64 = hybrid.mldsaBase64,
            delegationCert = null
        )
    }

    fun signDelegationCert(
        seedPhrase: SeedPhrase,
        publicId: String,
        targetDeviceIdHex: String,
        targetDevicePkHex: String,
        nowSec: Long = System.currentTimeMillis() / 1000L
    ): DelegationCert {
        val cleanPid = publicId.trim().lowercase()
        val cleanDevId = targetDeviceIdHex.trim().lowercase()
        val cleanDevPk = targetDevicePkHex.trim().lowercase()
        val expiresAt = nowSec + 365L * 24L * 3600L
        val extra = "$cleanDevId|$cleanDevPk|$expiresAt|1"
        val msg = KeyGenerator.buildAuthSigningMessage(
            action = "delegation_cert",
            publicId = cleanPid,
            nonce = nowSec.toString(),
            extra = extra
        )
        val hybrid = KeyGenerator.signHybridWithSeedPhrase(seedPhrase, msg)
        return DelegationCert(
            publicId = cleanPid,
            deviceIdHex = cleanDevId,
            devicePkHex = cleanDevPk,
            issuedAtSec = nowSec,
            expiresAtSec = expiresAt,
            ed25519Hex = hybrid.ed25519Hex,
            mldsaBase64 = hybrid.mldsaBase64
        )
    }

    fun signChildOfflineCert(
        parentDeviceSeedHex: String,
        parentDelegationCert: DelegationCert,
        childDeviceIdHex: String,
        childDevicePkHex: String,
        childDeviceName: String,
        platform: String = "android",
        appVersion: String = "",
        canSend: Boolean = true,
        canDeleteEveryone: Boolean = true,
        nowSec: Long = System.currentTimeMillis() / 1000L
    ): OfflineDeviceCert {
        val cleanPid = parentDelegationCert.publicId.trim().lowercase()
        val parentId = parentDelegationCert.deviceIdHex.trim().lowercase()
        val cleanChildId = childDeviceIdHex.trim().lowercase()
        val cleanChildPk = childDevicePkHex.trim().lowercase()
        val expiresAt = nowSec + DEFAULT_CERT_TTL_SECS
        val childExtra = listOf(
            parentId,
            cleanChildId,
            cleanChildPk,
            expiresAt.toString(),
            if (canSend) "1" else "0",
            if (canDeleteEveryone) "1" else "0",
            "0" // глубина строго 1: дочернее устройство не может делегировать дальше
        ).joinToString("|")
        val msg = KeyGenerator.buildAuthSigningMessage(
            action = "child_offline_cert",
            publicId = cleanPid,
            nonce = nowSec.toString(),
            extra = childExtra
        )
        val parentSeedBytes = KeyGenerator.hexToBytes(parentDeviceSeedHex)
        val sigHex = try {
            KeyGenerator.bytesToHex(KeyGenerator.signEd25519(parentSeedBytes, msg))
        } finally {
            parentSeedBytes.fill(0)
        }
        return OfflineDeviceCert(
            publicId = cleanPid,
            deviceIdHex = cleanChildId,
            devicePkHex = cleanChildPk,
            deviceName = childDeviceName,
            platform = platform,
            appVersion = appVersion,
            issuedAtSec = nowSec,
            expiresAtSec = expiresAt,
            canSend = canSend,
            canDeleteEveryone = canDeleteEveryone,
            canManageDevices = false,
            certEd25519Hex = sigHex,
            certMldsaBase64 = "",
            delegationCert = parentDelegationCert
        )
    }

    fun signActivationChallenge(
        deviceSeedHex: String,
        publicId: String,
        deviceIdHex: String,
        nonce: String
    ): String {
        val msg = KeyGenerator.buildAuthSigningMessage(
            action = "activate_offline_cert",
            publicId = publicId.trim().lowercase(),
            nonce = nonce.trim(),
            extra = deviceIdHex.trim().lowercase()
        )
        val seedBytes = KeyGenerator.hexToBytes(deviceSeedHex)
        return try {
            KeyGenerator.bytesToHex(KeyGenerator.signEd25519(seedBytes, msg))
        } finally {
            seedBytes.fill(0)
        }
    }
}
