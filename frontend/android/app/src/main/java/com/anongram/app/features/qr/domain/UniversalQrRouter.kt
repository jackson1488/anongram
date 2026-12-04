package com.anongram.app.features.qr.domain

import android.content.Context
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.auth.data.transfer.DeviceLinkCoordinator
import com.anongram.app.features.auth.data.transfer.TransferCipher
import com.anongram.app.features.contacts.common.Contact
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Locale

enum class MitmStatus {
    VERIFIED,
    MISMATCH,
    UNVERIFIED_OFFLINE
}

sealed interface QrScanPayload {
    data class DeviceLink(val parsed: DeviceLinkCoordinator.QrLinkParsed) : QrScanPayload

    data class ContactUser(
        val publicIdHex: String = "",
        val handle: String? = null,
        val displayName: String? = null,
        val bio: String? = null,
        val fingerprintHex: String = "",
        val avatarSpec: String? = null
    ) : QrScanPayload

    data class EncryptionVerify(
        val publicIdHex: String,
        val safetyNumber60: String
    ) : QrScanPayload

    data class DirectP2pOffer(
        val publicIdHex: String,
        val host: String,
        val port: Int,
        val token: String = ""
    ) : QrScanPayload

    data class Unsupported(val rawText: String) : QrScanPayload
}

data class VerifiedDeviceSession(
    val parsed: DeviceLinkCoordinator.QrLinkParsed,
    val deviceName: String,
    val platform: String,
    val appVersion: String,
    val expiresAtSec: Long,
    val mitmStatus: MitmStatus,
    val approxLocationLabel: String,
    val approxLat: Double,
    val approxLon: Double
)

data class VerifiedContactProfile(
    val publicIdHex: String,
    val displayName: String,
    val handle: String?,
    val bio: String?,
    val fingerprintHex: String,
    val mitmStatus: MitmStatus,
    val note: String = "",
    val avatarUri: String? = null,
    val avatarResId: Int? = null
) {
    fun toContact(overrideNote: String? = null): Contact = Contact(
        id = publicIdHex.ifBlank { handle ?: "c_${System.currentTimeMillis()}" },
        name = displayName,
        fingerprint = fingerprintHex,
        isOnline = false,
        isSasVerified = mitmStatus == MitmStatus.VERIFIED,
        handle = handle,
        bio = bio,
        publicIdHex = publicIdHex,
        note = overrideNote ?: note,
        avatarUri = avatarUri,
        avatarResId = avatarResId
    )
}

sealed interface ResolvedQrTarget {
    data class DeviceLink(val session: VerifiedDeviceSession) : ResolvedQrTarget
    data class ContactProfile(val profile: VerifiedContactProfile) : ResolvedQrTarget
    data class EncryptionVerification(
        val peerPublicId: String,
        val peerName: String,
        val peerAvatarUri: String? = null,
        val safetyNumber60: String,
        val isMatched: Boolean
    ) : ResolvedQrTarget
    data class Error(val message: String) : ResolvedQrTarget
}

/**
 * Централизованный движок разбора и анти-MITM верификации любых QR-кодов AnonGram:
 * - Привязка нового устройства (`anongram://link?sid=...&fp=...`)
 * - Карточка контакта (`anongram://user?...`, `@handle`, hex publicId / master key)
 */
object UniversalQrRouter {

    fun parse(raw: String): QrScanPayload {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return QrScanPayload.Unsupported(raw)

        // 1. Device-link URI
        DeviceLinkCoordinator.parseQrLinkUri(trimmed)?.let {
            return QrScanPayload.DeviceLink(it)
        }

        // 2. Contact / Verify / Direct P2P URI
        val uri = runCatching { URI(trimmed) }.getOrNull()
        if (uri != null && uri.scheme.equals("anongram", ignoreCase = true)) {
            val host = uri.host.orEmpty().lowercase()
            if (host == "verify" || host == "e2ee") {
                val params = parseQueryParams(uri.rawQuery)
                val pid = (params["pk"] ?: params["id"] ?: params["pid"]).orEmpty().trim().lowercase()
                val sn = (params["sn"] ?: params["code"] ?: params["fp"]).orEmpty().filter { it.isDigit() }
                if (sn.isNotBlank()) {
                    return QrScanPayload.EncryptionVerify(
                        publicIdHex = pid,
                        safetyNumber60 = sn
                    )
                }
            }
            if (host == "direct-p2p" || host == "p2p") {
                val params = parseQueryParams(uri.rawQuery)
                val pid = (params["pk"] ?: params["id"] ?: params["pid"]).orEmpty().trim().lowercase()
                val ip = (params["ip"] ?: params["host"]).orEmpty().trim()
                val port = (params["port"] ?: params["p"])?.toIntOrNull() ?: 0
                val tok = (params["tok"] ?: params["token"]).orEmpty().trim()
                if (ip.isNotBlank() && port in 1..65535) {
                    return QrScanPayload.DirectP2pOffer(
                        publicIdHex = pid,
                        host = ip,
                        port = port,
                        token = tok
                    )
                }
            }
            if (host == "user" || host == "contact" || host == "u" || host == "id") {
                val params = parseQueryParams(uri.rawQuery)
                val pid = (params["pk"] ?: params["id"] ?: params["publicid"] ?: params["public_id"] ?: params["pid"])
                    ?.lowercase().orEmpty()
                val handle = (params["handle"] ?: params["u"] ?: params["username"])
                    ?.trim()?.takeIf { it.isNotBlank() && !it.equals("ANONGRAM", true) && !it.equals("ANON", true) }
                val name = (params["name"] ?: params["n"] ?: params["title"])
                    ?.trim()?.takeIf { it.isNotBlank() }
                val bio = (params["bio"] ?: params["about"] ?: params["info"])
                    ?.trim()?.takeIf { it.isNotBlank() }
                val fp = (params["fp"] ?: params["key"] ?: params["vk"] ?: pid)
                    .orEmpty()
                val av = params["av"]?.trim()?.takeIf { it.isNotBlank() && !it.equals("null", true) }
                return QrScanPayload.ContactUser(
                    publicIdHex = pid,
                    handle = handle,
                    displayName = name,
                    bio = bio,
                    fingerprintHex = fp,
                    avatarSpec = av
                )
            }
        }

        // 3. Plain @handle or hex PublicID / MasterKey
        val bareHandle = trimmed.removePrefix("@").trim()
        if (trimmed.startsWith("@") && bareHandle.length >= 3) {
            return QrScanPayload.ContactUser(handle = "@$bareHandle", displayName = bareHandle)
        }
        val cleanHex = trimmed.removePrefix("0x").removePrefix("0X").lowercase()
        if (cleanHex.length in 16..128 && cleanHex.all { it in '0'..'9' || it in 'a'..'f' }) {
            return QrScanPayload.ContactUser(
                publicIdHex = cleanHex.take(64),
                fingerprintHex = formatShortFingerprint(cleanHex)
            )
        }

        return QrScanPayload.Unsupported(trimmed)
    }

    suspend fun verifyAndResolve(context: Context, rawQr: String): ResolvedQrTarget =
        withContext(Dispatchers.IO) {
            when (val parsed = parse(rawQr)) {
                is QrScanPayload.DeviceLink -> resolveDeviceLink(context, parsed.parsed)
                is QrScanPayload.ContactUser -> resolveContactUser(context, parsed)
                is QrScanPayload.EncryptionVerify -> resolveEncryptionVerify(context, parsed)
                is QrScanPayload.DirectP2pOffer -> ResolvedQrTarget.Error(
                    "QR подключения Direct P2P (${parsed.host}:${parsed.port}) — откройте Direct P2P в чате."
                )
                is QrScanPayload.Unsupported -> ResolvedQrTarget.Error(
                    "Неизвестный формат QR-кода: ${parsed.rawText.take(64)}"
                )
            }
        }

    private suspend fun resolveEncryptionVerify(
        context: Context,
        payload: QrScanPayload.EncryptionVerify
    ): ResolvedQrTarget {
        val vault = com.anongram.app.features.auth.data.crypto.KeystoreVault(context)
        val myIdentity = vault.loadIdentity()
        val myPublicId = myIdentity?.publicId?.trim()?.lowercase().orEmpty()
        val myMasterVk = (myIdentity?.masterVkHex?.takeIf { it.isNotBlank() } ?: myPublicId).trim().lowercase()
        val peerId = payload.publicIdHex.trim().lowercase().removePrefix("dm_").removePrefix("p2p_")
        val scannedSn = payload.safetyNumber60.filter { it.isDigit() }
        if (peerId.isBlank() || scannedSn.length < 30) {
            return ResolvedQrTarget.Error("Некорректный QR проверки шифрования")
        }

        val serverVk = AuthRemoteApi.fetchKeyProof(context, peerId).getOrNull()
            ?.optString("masterVkHex", "")?.trim()?.lowercase().orEmpty()
        val expectedSn = if (serverVk.length >= 64 && myMasterVk.length >= 64) {
            com.anongram.app.features.chats.direct.verification.SafetyNumberGenerator.compute60Digits(myMasterVk, serverVk)
        } else {
            com.anongram.app.features.chats.direct.verification.SafetyNumberGenerator.compute60Digits(
                myPublicId.ifBlank { myMasterVk },
                peerId
            )
        }
        val matched = scannedSn == expectedSn
        if (matched) {
            val now = System.currentTimeMillis()
            com.anongram.app.core.db.schema.verification.VerificationDbDao.upsertRecord(
                com.anongram.app.core.db.schema.verification.KeyVerificationRecord(
                    peerPublicId = peerId,
                    verifiedMasterVk = serverVk.ifBlank { peerId },
                    safetyNumber60 = expectedSn,
                    serverProofHash = "",
                    autoVerifiedAt = now,
                    qrVerifiedAt = now,
                    keyVersion = 1,
                    updatedAt = now
                )
            )
        }
        val matchedContact = com.anongram.app.features.contacts.data.InMemoryContactRepository.contactsFlow.value
            .firstOrNull { it.publicIdHex.equals(peerId, ignoreCase = true) || it.id.equals(peerId, ignoreCase = true) }
        val contactName = matchedContact?.name ?: peerId.take(12)
        return ResolvedQrTarget.EncryptionVerification(
            peerPublicId = peerId,
            peerName = contactName,
            peerAvatarUri = matchedContact?.avatarUri,
            safetyNumber60 = scannedSn,
            isMatched = matched
        )
    }

    private suspend fun resolveDeviceLink(
        context: Context,
        parsed: DeviceLinkCoordinator.QrLinkParsed
    ): ResolvedQrTarget {
        val sessionRes = AuthRemoteApi.fetchLinkSession(context, parsed.sessionId)
        val json = sessionRes.getOrElse { err ->
            return ResolvedQrTarget.Error(err.localizedMessage ?: "Session unavailable")
        }
        val status = json.optCleanString("status", "pending")
        if (status == "expired") {
            return ResolvedQrTarget.Error("QR session expired")
        }
        val ephPkB64 = json.optCleanString("ephemeralKemPkB64", json.optCleanString("ephemeralPkB64"))
        val serverFp = json.optCleanString("fingerprintHex")
        val localFp = if (ephPkB64.isNotBlank()) TransferCipher.fingerprintHex(ephPkB64) else ""

        val mitm = when {
            localFp.isNotBlank() &&
                (localFp.startsWith(parsed.fingerprintHex, ignoreCase = true) ||
                    parsed.fingerprintHex.startsWith(localFp, ignoreCase = true)) &&
                (serverFp.isBlank() || serverFp.equals(parsed.fingerprintHex, ignoreCase = true)) ->
                MitmStatus.VERIFIED
            else -> MitmStatus.MISMATCH
        }

        val deviceName = json.optCleanString("deviceName", "AnonGram Device")
        val platform = json.optCleanString("platform", inferPlatformFromName(deviceName))
        val appVersion = json.optCleanString("appVersion")
        val expiresAt = json.optLong("expiresAt", 0L)
        val localRegion = ClientOnlyRegionResolver.resolveLocalOnlyRegion(context)

        return ResolvedQrTarget.DeviceLink(
            VerifiedDeviceSession(
                parsed = parsed,
                deviceName = deviceName,
                platform = platform,
                appVersion = appVersion,
                expiresAtSec = expiresAt,
                mitmStatus = mitm,
                approxLocationLabel = localRegion.label,
                approxLat = localRegion.lat,
                approxLon = localRegion.lon
            )
        )
    }

    /**
     * Канонический URI пользователя AnonGram строится СТРОГО вокруг публичного ключа (`pk`).
     * Никнейм (`@handle`) — необязательная опция: добавляется только если пользователь реально его задал.
     */
    fun buildUserQrPayload(
        publicKeyHex: String,
        handle: String? = null,
        slot10s: Long = System.currentTimeMillis() / 10_000L,
        avatarSpec: String? = null
    ): String {
        val cleanPk = publicKeyHex.removePrefix("0x").removePrefix("0X").trim().lowercase()
        val rotHash = sha256Hex("$cleanPk:$slot10s").take(10)
        val cleanHandle = handle?.removePrefix("@")?.trim()
            ?.takeIf {
                it.isNotBlank() &&
                    !it.equals("null", ignoreCase = true) &&
                    !it.equals("ANONGRAM", ignoreCase = true) &&
                    !it.equals("ANON", ignoreCase = true) &&
                    !it.equals("ПОЛЬЗОВАТЕЛЬ", ignoreCase = true)
            }
        val sb = StringBuilder("anongram://user?pk=")
            .append(cleanPk)
            .append("&ts=")
            .append(slot10s * 10L)
            .append("&rot=")
            .append(rotHash)
        if (!cleanHandle.isNullOrBlank()) {
            sb.append("&handle=").append(java.net.URLEncoder.encode(cleanHandle, "UTF-8"))
        }
        val cleanAv = avatarSpec?.trim()?.takeIf {
            it.isNotBlank() && !it.equals("null", ignoreCase = true) && it.length <= 512
        }
        if (!cleanAv.isNullOrBlank()) {
            sb.append("&av=").append(java.net.URLEncoder.encode(cleanAv, "UTF-8"))
        }
        return sb.toString()
    }

    private suspend fun resolveContactUser(
        context: Context,
        payload: QrScanPayload.ContactUser
    ): ResolvedQrTarget {
        val query = payload.publicIdHex.takeIf { it.isNotBlank() }
            ?: payload.handle?.removePrefix("@")?.takeIf { it.isNotBlank() }
            ?: payload.fingerprintHex.takeIf { it.isNotBlank() }
            ?: return ResolvedQrTarget.Error("Пустые данные контакта в QR")

        val searchRes = AuthRemoteApi.searchDirectory(context, query)
        val hits = searchRes.getOrNull()
        var matchedPublicId = payload.publicIdHex
        var matchedHandle = payload.handle
        var matchedKeyHex = ""
        var matchedAvatar = payload.avatarSpec?.takeIf { it.isNotBlank() && !it.equals("null", true) }

        if (hits != null && hits.length() > 0) {
            for (i in 0 until hits.length()) {
                val obj = hits.optJSONObject(i) ?: continue
                val pid = obj.optCleanString("publicId")
                val h = obj.optCleanString("handle").takeIf { it.isNotBlank() }
                val mk = obj.optCleanString("masterEd25519Hex", obj.optCleanString("masterVkHex"))
                val av = obj.optCleanString("avatarSpec").takeIf { it.isNotBlank() }
                val pidMatch = payload.publicIdHex.isNotBlank() && pid.equals(payload.publicIdHex, ignoreCase = true)
                val handleMatch = !payload.handle.isNullOrBlank() &&
                    h?.removePrefix("@").equals(payload.handle.removePrefix("@"), ignoreCase = true)
                if (pidMatch || handleMatch || i == 0) {
                    matchedPublicId = pid.ifBlank { matchedPublicId }
                    matchedHandle = h ?: matchedHandle
                    matchedKeyHex = mk
                    if (av != null) matchedAvatar = av
                    if (pidMatch || handleMatch) break
                }
            }
        }
        if (matchedAvatar == null && matchedPublicId.isNotBlank()) {
            matchedAvatar = AuthRemoteApi.fetchAccountAvatar(context, matchedPublicId)
                .getOrNull()?.first?.takeIf { it.isNotBlank() }
        }

        // Вычисляем локальный отпечаток для анти-MITM сверки
        val computedFp = when {
            matchedKeyHex.isNotBlank() -> formatShortFingerprint(matchedKeyHex)
            matchedPublicId.isNotBlank() -> formatShortFingerprint(matchedPublicId)
            else -> formatShortFingerprint(payload.fingerprintHex)
        }

        val suppliedFpRaw = payload.fingerprintHex.removePrefix("0x").lowercase()
        val suppliedPidRaw = payload.publicIdHex.removePrefix("0x").lowercase()
        val keyCheckRaw = (matchedKeyHex.ifBlank { matchedPublicId }).lowercase()
        val pidMatchesServer = matchedPublicId.isNotBlank() && suppliedPidRaw.isNotBlank() &&
            matchedPublicId.equals(suppliedPidRaw, ignoreCase = true)
        val fpMatchesServer = suppliedFpRaw.isNotBlank() && (
            matchedPublicId.equals(suppliedFpRaw, ignoreCase = true) ||
                keyCheckRaw.startsWith(suppliedFpRaw) ||
                suppliedFpRaw.startsWith(keyCheckRaw) ||
                sha256Hex(keyCheckRaw).startsWith(suppliedFpRaw) ||
                computedFp.removePrefix("0x").equals(suppliedFpRaw, ignoreCase = true)
            )
        val mitm = when {
            searchRes.isFailure -> MitmStatus.UNVERIFIED_OFFLINE
            pidMatchesServer || fpMatchesServer -> MitmStatus.VERIFIED
            suppliedFpRaw.isBlank() && matchedPublicId.isNotBlank() -> MitmStatus.VERIFIED
            matchedPublicId.isBlank() -> MitmStatus.UNVERIFIED_OFFLINE
            else -> MitmStatus.MISMATCH
        }

        val cleanDisplay = payload.displayName?.takeIf { it.isNotBlank() && !it.equals("null", true) }
        val cleanHandle = matchedHandle?.takeIf { it.isNotBlank() && !it.equals("null", true) && !it.equals("@null", true) }
        val resolvedName = cleanDisplay
            ?: cleanHandle?.removePrefix("@")?.replaceFirstChar { it.uppercase() }
            ?: "Anon ${matchedPublicId.take(6).uppercase()}"

        return ResolvedQrTarget.ContactProfile(
            VerifiedContactProfile(
                publicIdHex = matchedPublicId,
                displayName = resolvedName,
                handle = cleanHandle?.let { if (it.startsWith("@")) it else "@$it" },
                bio = payload.bio?.takeIf { it.isNotBlank() && !it.equals("null", true) },
                fingerprintHex = computedFp,
                mitmStatus = mitm,
                avatarUri = matchedAvatar
            )
        )
    }

    private fun parseQueryParams(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val map = mutableMapOf<String, String>()
        for (pair in rawQuery.split("&")) {
            val idx = pair.indexOf('=')
            if (idx <= 0) continue
            val k = URLDecoder.decode(pair.substring(0, idx), "UTF-8").lowercase()
            val v = URLDecoder.decode(pair.substring(idx + 1), "UTF-8").trim()
            map[k] = v
        }
        return map
    }

    fun formatShortFingerprint(hexInput: String): String {
        val clean = hexInput.removePrefix("0x").removePrefix("0X").trim().uppercase()
        if (clean.length <= 10) return "0x$clean"
        return "0x${clean.take(4)}…${clean.takeLast(4)}"
    }

    private fun sha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun JSONObject.optCleanString(key: String, fallback: String = ""): String {
        if (isNull(key)) return fallback
        val raw = optString(key, fallback).trim()
        return if (raw.isBlank() || raw.equals("null", ignoreCase = true)) fallback else raw
    }

    fun inferPlatformFromName(name: String): String {
        val lower = name.lowercase()
        return when {
            lower.contains("firefox") -> "firefox"
            lower.contains("chrome") -> "chrome"
            lower.contains("iphone") || lower.contains("ipad") || lower.contains("ios") -> "ios"
            lower.contains("mac") -> "macos"
            lower.contains("windows") -> "windows"
            lower.contains("linux") -> "linux"
            lower.contains("web") -> "web"
            lower.contains("desktop") -> "desktop"
            else -> "android"
        }
    }
}
