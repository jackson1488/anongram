package com.anongram.app.features.qr.domain

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.auth.data.transfer.DeviceLinkCoordinator
import com.anongram.app.features.auth.data.transfer.TransferCipher
import com.anongram.app.features.contacts.common.Contact
import com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore
import com.anongram.app.features.settings.privacy.data.PrivacyRuleKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Locale

enum class MitmStatus {
    VERIFIED,
    VERIFIED_OFFLINE,
    MISMATCH,
    UNVERIFIED_OFFLINE
}

sealed interface QrScanPayload {
    data class DeviceLink(val parsed: DeviceLinkCoordinator.QrLinkParsed) : QrScanPayload
    data class OfflineDeviceLink(
        val target: com.anongram.app.features.transfer.offline.domain.OfflineLinkUri
    ) : QrScanPayload

    data class ContactUser(
        val publicIdHex: String = "",
        val masterVkHex: String = "",
        val handle: String? = null,
        val displayName: String? = null,
        val bio: String? = null,
        val birthday: String? = null,
        val fingerprintHex: String = "",
        val avatarSpec: String? = null,
        val tsSec: Long = 0L,
        val offlineSigHex: String = ""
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

    data class GroupTarget(
        val groupId: String = "",
        val inviteCode: String = ""
    ) : QrScanPayload

    data class NearbyBtOffer(
        val beaconCode: String,
        val btMac: String = "",
        val wifiIp4: String = "",
        val wifiPort: Int = 0,
        val contactUser: ContactUser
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
    val birthday: String? = null,
    val fingerprintHex: String,
    val mitmStatus: MitmStatus,
    val note: String = "",
    val avatarUri: String? = null,
    val avatarResId: Int? = null,
    val masterVkHex: String = ""
) {
    fun toContact(overrideNote: String? = null): Contact = Contact(
        id = if (publicIdHex.isNotBlank()) "dm_$publicIdHex" else (handle ?: "c_${System.currentTimeMillis()}"),
        name = displayName,
        fingerprint = masterVkHex.ifBlank { publicIdHex.ifBlank { fingerprintHex } },
        isOnline = false,
        isSasVerified = mitmStatus == MitmStatus.VERIFIED || mitmStatus == MitmStatus.VERIFIED_OFFLINE,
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
    data class OfflineDeviceLink(
        val target: com.anongram.app.features.transfer.offline.domain.OfflineLinkUri
    ) : ResolvedQrTarget
    data object DeviceLinkingRestricted : ResolvedQrTarget
    data class ContactProfile(val profile: VerifiedContactProfile) : ResolvedQrTarget
    data class EncryptionVerification(
        val peerPublicId: String,
        val peerName: String,
        val peerAvatarUri: String? = null,
        val safetyNumber60: String,
        val isMatched: Boolean
    ) : ResolvedQrTarget
    data class GroupTarget(
        val groupId: String = "",
        val inviteCode: String = "",
        val group: com.anongram.app.features.chats.group.domain.GroupDetailsUi? = null
    ) : ResolvedQrTarget
    data class Error(val message: String) : ResolvedQrTarget
}

/**
 * Централизованный движок разбора и анти-MITM верификации любых QR-кодов AnonGram:
 * - Привязка нового устройства (`anongram://link?sid=...&fp=...`)
 * - Карточка контакта (`anongram://user?...`, `@handle`, hex publicId / master key)
 */
object UniversalQrRouter {

    /**
     * Проверяет, принадлежит ли отсканированная строка официальным форматам QR-кодов AnonGram
     * (онлайн-вход, локальный оффлайн-вход Bluetooth/Wi-Fi Direct, контакт, проверка шифрования, Direct P2P, @handle, hex-ключ).
     * Любые сторонние QR-коды (ссылки сайтов, Wi-Fi, чеки, штрихкоды) строго отфильтровываются.
     */
    const val APP_LINK_HOST = "api.anongram.kairat.engineer"
    const val APP_LINK_BASE = "https://api.anongram.kairat.engineer/q/"

    /**
     * Конвертирует внутренний URI `anongram://<kind>?<query>` в системный Android App Link
     * `https://api.anongram.kairat.engineer/q/<kind>?<query>`, который штатная камера Android/iOS
     * распознаёт как кликабельную ссылку и мгновенно открывает приложение AnonGram без браузера.
     */
    fun toCameraAppLink(rawUri: String): String {
        val trimmed = rawUri.trim()
        if (!trimmed.startsWith("anongram://", ignoreCase = true)) return trimmed
        val rest = trimmed.substring("anongram://".length).trimStart('/')
        return if (rest.isBlank()) trimmed else "$APP_LINK_BASE$rest"
    }

    /**
     * Разворачивает системный App Link `https://api.anongram.kairat.engineer/q/<kind>?<query>`
     * обратно в канонический `anongram://<kind>?<query>` (работает полностью оффлайн!).
     */
    fun normalizeAppLinkToScheme(rawUri: String): String {
        val trimmed = rawUri.trim()
        val prefixes = listOf(
            "https://api.anongram.kairat.engineer/q/",
            "https://anongram.kairat.engineer/q/",
        )
        for (prefix in prefixes) {
            if (trimmed.startsWith(prefix, ignoreCase = true)) {
                val tail = trimmed.substring(prefix.length).trimStart('/')
                if (tail.isNotBlank()) return "anongram://$tail"
            }
        }
        return trimmed
    }

    fun isSupportedAnonGramQr(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return false
        return parse(trimmed) !is QrScanPayload.Unsupported
    }

    fun parse(raw: String): QrScanPayload {
        val trimmed = normalizeAppLinkToScheme(raw)
        if (trimmed.isBlank()) return QrScanPayload.Unsupported(raw)

        if (com.anongram.app.features.chats.group.crypto.GroupTrustedInvite.isTrustedLink(trimmed)) {
            return QrScanPayload.GroupTarget(inviteCode = trimmed)
        }

        // 1. Offline direct P2P Device-link URI (`anongram://p2p-link?...`)
        com.anongram.app.features.transfer.offline.domain.OfflineLinkUri.parse(trimmed)?.let {
            return QrScanPayload.OfflineDeviceLink(it)
        }

        // 1b. Online Device-link URI (`anongram://link?sid=...&fp=...`)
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
            if (host == "nearby-bt" || host == "bt") {
                val params = parseQueryParams(uri.rawQuery)
                val contact = parseContactUserFromParams(params)
                val beacon = (params["beacon"] ?: params["bc"]).orEmpty().trim().uppercase()
                val btMac = params["bt"].orEmpty().trim()
                val ip4 = params["ip4"].orEmpty().trim()
                val port = params["port"]?.toIntOrNull() ?: 0
                if (beacon.isNotBlank() || btMac.isNotBlank() || contact.publicIdHex.isNotBlank()) {
                    return QrScanPayload.NearbyBtOffer(
                        beaconCode = beacon,
                        btMac = btMac,
                        wifiIp4 = ip4,
                        wifiPort = port,
                        contactUser = contact
                    )
                }
            }
            if (host == "user" || host == "contact" || host == "u" || host == "id") {
                return parseContactUserFromParams(parseQueryParams(uri.rawQuery))
            }
            if (host == "group" || host == "g" || host == "join") {
                val params = parseQueryParams(uri.rawQuery)
                val seg = uri.path.orEmpty().trim('/')
                val gid = (params["id"] ?: params["groupId"]).orEmpty().ifBlank {
                    if (!seg.startsWith("+")) seg else ""
                }.trim()
                val code = (params["code"] ?: params["invite"]).orEmpty().ifBlank {
                    if (seg.startsWith("+")) seg.removePrefix("+") else ""
                }.trim()
                if (gid.isNotBlank() || code.isNotBlank()) {
                    return QrScanPayload.GroupTarget(groupId = gid, inviteCode = code)
                }
            }
        }
        if (uri != null && uri.scheme.equals("https", true)) {
            val host = uri.host.orEmpty().lowercase()
            if (host == "api.anongram.kairat.engineer" || host == "anongram.kairat.engineer" || host == "anongram.me") {
                val rawPath = uri.path.orEmpty().trim()
                if (rawPath.startsWith("/+")) {
                    val code = rawPath.removePrefix("/+").trim()
                    if (code.isNotBlank()) return QrScanPayload.GroupTarget(inviteCode = code)
                } else {
                    val seg = rawPath.removePrefix("/").trim('/')
                    if (seg.length >= 5 && !seg.contains('/') &&
                        seg.lowercase() !in setOf("q", "api", "ws", "health", "assets", "static", "media")
                    ) {
                        return QrScanPayload.GroupTarget(inviteCode = "@$seg")
                    }
                }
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
                is QrScanPayload.DeviceLink -> {
                    val vault = com.anongram.app.features.auth.data.crypto.KeystoreVault(context.applicationContext)
                    val perms = com.anongram.app.features.settings.devices.remote.data.LocalDevicePermissionsStore.current()
                    if (!vault.isMasterDevice() && vault.loadDelegationCert() == null && !perms.canManageDevices) {
                        ResolvedQrTarget.DeviceLinkingRestricted
                    } else {
                        resolveDeviceLink(context, parsed.parsed)
                    }
                }
                is QrScanPayload.OfflineDeviceLink -> {
                    if (parsed.target.isMasterHost) {
                        val isRu = com.anongram.app.core.i18n.LanguageSettingsStore.language.value == com.anongram.app.core.i18n.AppLanguage.RU
                        ResolvedQrTarget.Error(
                            if (isRu) {
                                "Этот QR-код Master-хоста нужно сканировать на новом устройстве в разделе «Оффлайн-вход → Подключиться к Master»"
                            } else {
                                "Scan this Master Host QR on the new device under Offline Sign-In → Connect to Master"
                            }
                        )
                    } else {
                        val vault = com.anongram.app.features.auth.data.crypto.KeystoreVault(context.applicationContext)
                        if (!vault.isMasterDevice() && vault.loadDelegationCert() == null) {
                            ResolvedQrTarget.DeviceLinkingRestricted
                        } else {
                            ResolvedQrTarget.OfflineDeviceLink(parsed.target)
                        }
                    }
                }
                is QrScanPayload.ContactUser -> resolveContactUser(context, parsed)
                is QrScanPayload.NearbyBtOffer -> resolveContactUser(context, parsed.contactUser)
                is QrScanPayload.EncryptionVerify -> resolveEncryptionVerify(context, parsed)
                is QrScanPayload.GroupTarget -> resolveGroupTarget(context, parsed)
                is QrScanPayload.DirectP2pOffer -> ResolvedQrTarget.Error(
                    "QR подключения Direct P2P (${parsed.host}:${parsed.port}) — откройте Direct P2P в чате."
                )
                is QrScanPayload.Unsupported -> ResolvedQrTarget.Error(
                    "Неизвестный формат QR-кода: ${parsed.rawText.take(64)}"
                )
            }
        }

    private suspend fun resolveGroupTarget(
        context: Context,
        payload: QrScanPayload.GroupTarget
    ): ResolvedQrTarget {
        if (payload.groupId.isNotBlank()) {
            val local = com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[payload.groupId]
            if (local != null) {
                return ResolvedQrTarget.GroupTarget(groupId = local.groupId, group = local)
            }
            val remote = com.anongram.app.features.chats.group.data.GroupRemoteApi
                .fetchGroupSnapshot(context, payload.groupId)
                .getOrNull()
            if (remote != null) {
                com.anongram.app.features.chats.group.data.DbGroupRepository.upsertJoinedGroupFromServerSnapshot(remote)
                return ResolvedQrTarget.GroupTarget(groupId = remote.groupId, group = remote)
            }
        }
        if (payload.inviteCode.isNotBlank()) {
            return ResolvedQrTarget.GroupTarget(inviteCode = payload.inviteCode)
        }
        val isRu = com.anongram.app.core.i18n.LanguageSettingsStore.language.value != com.anongram.app.core.i18n.AppLanguage.EN
        return ResolvedQrTarget.Error(
            if (isRu) "Группа не найдена или недоступна" else "Group not found or unavailable"
        )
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

        val serverProof = AuthRemoteApi.fetchKeyProof(context, peerId).getOrNull()
        val canonicalPeerId = serverProof?.optString("publicId", "")?.trim()?.lowercase()?.ifBlank { peerId } ?: peerId
        val serverVk = serverProof?.optString("masterVkHex", "")?.trim()?.lowercase().orEmpty()
        val expectedSn = if (serverVk.length >= 64 && myMasterVk.length >= 64) {
            com.anongram.app.features.chats.direct.verification.SafetyNumberGenerator.compute60Digits(myMasterVk, serverVk)
        } else {
            com.anongram.app.features.chats.direct.verification.SafetyNumberGenerator.compute60Digits(
                myPublicId.ifBlank { myMasterVk },
                canonicalPeerId
            )
        }
        val matched = scannedSn == expectedSn
        if (matched) {
            val now = System.currentTimeMillis()
            com.anongram.app.core.db.schema.verification.VerificationDbDao.upsertRecord(
                com.anongram.app.core.db.schema.verification.KeyVerificationRecord(
                    peerPublicId = canonicalPeerId,
                    verifiedMasterVk = serverVk.ifBlank { canonicalPeerId },
                    safetyNumber60 = expectedSn,
                    serverProofHash = "",
                    autoVerifiedAt = now,
                    qrVerifiedAt = now,
                    keyVersion = 1,
                    updatedAt = now
                )
            )
        }
        val remoteMeta = AuthRemoteApi.fetchAccountProfileMeta(context, canonicalPeerId).getOrNull()
        val matchedContact = com.anongram.app.features.contacts.data.InMemoryContactRepository.contactsFlow.value
            .firstOrNull {
                it.publicIdHex.equals(canonicalPeerId, ignoreCase = true) ||
                    it.publicIdHex.equals(peerId, ignoreCase = true) ||
                    it.fingerprint.equals(serverVk, ignoreCase = true) ||
                    it.id.removePrefix("dm_").equals(canonicalPeerId, ignoreCase = true)
            }
        val contactName = matchedContact?.name?.takeIf { it.isNotBlank() }
            ?: remoteMeta?.displayName?.takeIf { it.isNotBlank() }
            ?: remoteMeta?.handle?.removePrefix("@")?.takeIf { it.isNotBlank() }
            ?: canonicalPeerId.take(12)
        val liveAvatar = remoteMeta?.avatarSpec?.takeIf { it.isNotBlank() }
            ?: matchedContact?.avatarUri
        return ResolvedQrTarget.EncryptionVerification(
            peerPublicId = canonicalPeerId,
            peerName = contactName,
            peerAvatarUri = liveAvatar,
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
     * Канонический URI пользователя AnonGram строится СТРОГО вокруг `publicId` (`pk`).
     * Никнейм (`@handle`) и `displayName` (`name`) передаются раздельно для мгновенного обмена контактами.
     */
    fun buildUserQrPayload(
        publicKeyHex: String,
        handle: String? = null,
        slot10s: Long = System.currentTimeMillis() / 10_000L,
        avatarSpec: String? = null,
        displayName: String? = null,
        masterVkHex: String? = null,
        bio: String? = null,
        offlineSignSeedHex: String? = null,
        respectLocalPrivacy: Boolean = true,
        btBeaconCode: String? = null,
        btMacHint: String? = null,
        birthday: String? = null
    ): String {
        val cleanPk = publicKeyHex.removePrefix("0x").removePrefix("0X").trim().lowercase()
        val cleanVk = masterVkHex?.removePrefix("0x")?.removePrefix("0X")?.trim()?.lowercase()
            ?.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
            .orEmpty()
        val tsSec = slot10s * 10L
        val rotHash = sha256Hex("$cleanPk:$slot10s").take(10)
        val cleanHandle = handle?.removePrefix("@")?.trim()
            ?.takeIf {
                it.isNotBlank() &&
                    !it.equals("null", ignoreCase = true) &&
                    !it.equals("ANONGRAM", ignoreCase = true) &&
                    !it.equals("ANON", ignoreCase = true) &&
                    !it.equals("ПОЛЬЗОВАТЕЛЬ", ignoreCase = true)
            }
        val cleanName = displayName?.trim()?.takeIf {
            it.isNotBlank() &&
                !it.equals("null", ignoreCase = true) &&
                !it.equals("Пользователь", ignoreCase = true) &&
                !it.equals("User", ignoreCase = true) &&
                !it.equals("Anonymous", ignoreCase = true) &&
                !it.equals("Анон", ignoreCase = true) &&
                !it.equals("Anon", ignoreCase = true)
        }
        val hideAv = respectLocalPrivacy && PrivacyPolicyStore.shouldStripFromServerPassport(PrivacyRuleKey.PROFILE_PHOTOS)
        val hideBio = respectLocalPrivacy && PrivacyPolicyStore.shouldStripFromServerPassport(PrivacyRuleKey.BIO)
        val hideBd = respectLocalPrivacy && PrivacyPolicyStore.shouldStripFromServerPassport(PrivacyRuleKey.BIRTHDAY)
        val cleanAv = if (hideAv) null else avatarSpec?.trim()?.takeIf {
            it.isNotBlank() && !it.equals("null", ignoreCase = true) && it.length <= 420
        }
        val cleanBio = if (hideBio) null else bio?.trim()?.takeIf {
            it.isNotBlank() && !it.equals("null", ignoreCase = true)
        }?.take(512)
        val cleanBd = if (hideBd) null else birthday?.trim()?.takeIf {
            it.isNotBlank() && !it.equals("null", ignoreCase = true)
        }?.take(32)

        val sb = StringBuilder("anongram://user?pk=")
            .append(cleanPk)
            .append("&ts=")
            .append(tsSec)
            .append("&rot=")
            .append(rotHash)
        if (cleanVk.isNotBlank()) {
            sb.append("&vk=").append(cleanVk)
        }
        if (!cleanHandle.isNullOrBlank()) {
            sb.append("&handle=").append(java.net.URLEncoder.encode(cleanHandle, "UTF-8"))
        }
        if (!cleanName.isNullOrBlank()) {
            sb.append("&name=").append(java.net.URLEncoder.encode(cleanName.take(64), "UTF-8"))
        }
        if (!cleanBio.isNullOrBlank()) {
            sb.append("&bio=").append(java.net.URLEncoder.encode(cleanBio, "UTF-8"))
        }
        if (!cleanBd.isNullOrBlank()) {
            sb.append("&bd=").append(java.net.URLEncoder.encode(cleanBd, "UTF-8"))
        }
        if (!cleanAv.isNullOrBlank()) {
            sb.append("&av=").append(java.net.URLEncoder.encode(cleanAv, "UTF-8"))
        }
        val seedHex = offlineSignSeedHex?.trim()?.lowercase()?.takeIf { it.length == 64 }
        if (seedHex != null && cleanVk.length == 64) {
            runCatching {
                val seedBytes = KeyGenerator.hexToBytes(seedHex)
                val derivedPub = KeyGenerator.deriveEd25519PublicKey(seedBytes)
                if (derivedPub.joinToString("") { "%02x".format(it) }.equals(cleanVk, ignoreCase = true)) {
                    val canonical = canonicalOfflineQrSignInput(cleanPk, cleanVk, cleanHandle.orEmpty(), cleanName.orEmpty(), tsSec)
                    val sigHex = KeyGenerator.signEd25519(seedBytes, canonical.toByteArray(Charsets.UTF_8))
                        .joinToString("") { "%02x".format(it) }
                    sb.append("&sig=").append(sigHex)
                }
            }
        }
        val cleanBtBeacon = btBeaconCode?.trim()?.uppercase().orEmpty()
        if (cleanBtBeacon.isNotBlank()) {
            sb.append("&beacon=").append(java.net.URLEncoder.encode(cleanBtBeacon, "UTF-8"))
        }
        val cleanBtMac = btMacHint?.trim().orEmpty()
        if (cleanBtMac.isNotBlank()) {
            sb.append("&bt=").append(java.net.URLEncoder.encode(cleanBtMac, "UTF-8"))
        }
        return sb.toString()
    }

    /**
     * Генерирует Bluetooth-Connect QR (`anongram://nearby-bt?...`):
     * - Содержит эфемерный `beacon` / опциональный BT MAC для прямого подключения по Bluetooth (RFCOMM / BLE);
     * - Одновременно содержит полные оффлайн-данные контакта с Ed25519-подписью (`AG_QR|...`) для отката без Bluetooth.
     */
    fun buildNearbyBtQrPayload(
        publicKeyHex: String,
        beaconCode: String,
        btMacHint: String? = null,
        wifiIp4: String? = null,
        wifiPort: Int = 0,
        handle: String? = null,
        slot10s: Long = System.currentTimeMillis() / 10_000L,
        avatarSpec: String? = null,
        displayName: String? = null,
        masterVkHex: String? = null,
        bio: String? = null,
        offlineSignSeedHex: String? = null,
        respectLocalPrivacy: Boolean = true
    ): String {
        val baseUserUri = buildUserQrPayload(
            publicKeyHex = publicKeyHex,
            handle = handle,
            slot10s = slot10s,
            avatarSpec = avatarSpec,
            displayName = displayName,
            masterVkHex = masterVkHex,
            bio = bio,
            offlineSignSeedHex = offlineSignSeedHex,
            respectLocalPrivacy = respectLocalPrivacy
        )
        val sb = StringBuilder(baseUserUri.replaceFirst("anongram://user?", "anongram://nearby-bt?"))
        val cleanBeacon = beaconCode.trim().uppercase()
        if (cleanBeacon.isNotBlank()) {
            sb.append("&beacon=").append(java.net.URLEncoder.encode(cleanBeacon, "UTF-8"))
        }
        val cleanBt = btMacHint?.trim().orEmpty()
        if (cleanBt.isNotBlank()) {
            sb.append("&bt=").append(java.net.URLEncoder.encode(cleanBt, "UTF-8"))
        }
        val cleanIp4 = wifiIp4?.trim().orEmpty()
        if (cleanIp4.isNotBlank() && wifiPort in 1..65535) {
            sb.append("&ip4=").append(java.net.URLEncoder.encode(cleanIp4, "UTF-8"))
            sb.append("&port=").append(wifiPort)
        }
        return sb.toString()
    }

    private fun parseContactUserFromParams(params: Map<String, String>): QrScanPayload.ContactUser {
        val pid = (params["pk"] ?: params["id"] ?: params["publicid"] ?: params["public_id"] ?: params["pid"])
            ?.lowercase().orEmpty()
        val vk = (params["vk"] ?: params["mastervk"]).orEmpty().lowercase()
        val handle = (params["handle"] ?: params["u"] ?: params["username"])
            ?.trim()?.takeIf { it.isNotBlank() && !it.equals("ANONGRAM", true) && !it.equals("ANON", true) }
        val name = (params["name"] ?: params["n"] ?: params["title"])
            ?.trim()?.takeIf { it.isNotBlank() }
        val bio = (params["bio"] ?: params["about"] ?: params["info"])
            ?.trim()?.takeIf { it.isNotBlank() }
        val birthday = (params["bd"] ?: params["birthday"])
            ?.trim()?.takeIf { it.isNotBlank() && !it.equals("null", true) }
        val fp = (params["fp"] ?: params["key"] ?: vk.ifBlank { pid })
            .orEmpty()
        val av = params["av"]?.trim()?.takeIf { it.isNotBlank() && !it.equals("null", true) }
        val tsSec = params["ts"]?.toLongOrNull() ?: 0L
        val sigHex = params["sig"]?.trim()?.lowercase().orEmpty()
        return QrScanPayload.ContactUser(
            publicIdHex = pid,
            masterVkHex = vk,
            handle = handle,
            displayName = name,
            bio = bio,
            birthday = birthday,
            fingerprintHex = fp,
            avatarSpec = av,
            tsSec = tsSec,
            offlineSigHex = sigHex
        )
    }

    private fun canonicalOfflineQrSignInput(
        pkHex: String,
        vkHex: String,
        handle: String,
        name: String,
        tsSec: Long
    ): String = "AG_QR|$pkHex|$vkHex|$handle|$name|$tsSec"

    fun verifyOfflineQrPayloadSignature(payload: QrScanPayload.ContactUser): Boolean {
        if (payload.masterVkHex.length != 64 || payload.offlineSigHex.length != 128) return false
        return runCatching {
            val pubBytes = KeyGenerator.hexToBytes(payload.masterVkHex)
            val sigBytes = KeyGenerator.hexToBytes(payload.offlineSigHex)
            val cleanHandle = payload.handle?.removePrefix("@")?.trim().orEmpty()
            val cleanName = payload.displayName?.trim().orEmpty()
            val canonical = canonicalOfflineQrSignInput(
                pkHex = payload.publicIdHex.removePrefix("0x").trim().lowercase(),
                vkHex = payload.masterVkHex.lowercase(),
                handle = cleanHandle,
                name = cleanName,
                tsSec = payload.tsSec
            )
            KeyGenerator.verifyEd25519Signature(pubBytes, canonical.toByteArray(Charsets.UTF_8), sigBytes)
        }.getOrDefault(false)
    }

    private fun hasValidatedInternet(context: Context): Boolean {
        if (!com.anongram.app.features.settings.dev.data.DevModeStore.isNetworkEnabled(context)) {
            return false
        }
        return runCatching {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }.getOrDefault(true)
    }

    private suspend fun resolveContactUser(
        context: Context,
        payload: QrScanPayload.ContactUser
    ): ResolvedQrTarget {
        val query = payload.publicIdHex.takeIf { it.isNotBlank() }
            ?: payload.handle?.removePrefix("@")?.takeIf { it.isNotBlank() }
            ?: payload.fingerprintHex.takeIf { it.isNotBlank() }
            ?: return ResolvedQrTarget.Error("Пустые данные контакта в QR")

        var matchedPublicId = payload.publicIdHex.removePrefix("0x").trim().lowercase()
        var matchedHandle = payload.handle
        var matchedDisplayName = payload.displayName
        var matchedBio = payload.bio
        var matchedBirthday = payload.birthday
        var matchedKeyHex = payload.masterVkHex.removePrefix("0x").trim().lowercase()
        var matchedAvatar = payload.avatarSpec?.takeIf { it.isNotBlank() && !it.equals("null", true) }
        var serverReached = false
        val hasNet = hasValidatedInternet(context)

        // 1. Быстрый запрос профиля только если есть сеть (строго с таймаутом 1.4с, чтобы оффлайн не зависал!)
        val hexCandidate = matchedPublicId.ifBlank {
            payload.fingerprintHex.removePrefix("0x").trim().lowercase()
                .takeIf { it.length >= 16 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }.orEmpty()
        }
        if (hasNet && hexCandidate.isNotBlank()) {
            val metaRes = withTimeoutOrNull(1400L) {
                AuthRemoteApi.fetchAccountProfileMeta(context, hexCandidate)
            }
            metaRes?.getOrNull()?.let { meta ->
                serverReached = true
                if (meta.publicId.isNotBlank()) matchedPublicId = meta.publicId
                if (meta.masterVkHex.isNotBlank()) matchedKeyHex = meta.masterVkHex
                if (meta.handle.isNotBlank()) matchedHandle = meta.handle
                if (meta.displayName.isNotBlank()) matchedDisplayName = meta.displayName
                matchedBio = if (meta.hideBio) null else meta.bio.takeIf { it.isNotBlank() }
                matchedBirthday = if (meta.hideBirthday) null else meta.birthday.takeIf { it.isNotBlank() }
                matchedAvatar = if (meta.hideAvatar) null else meta.avatarSpec.takeIf { it.isNotBlank() }
            }
        }

        // 2. Directory search fallback (только если сеть есть)
        val searchRes = if (hasNet && (!serverReached || matchedPublicId.isBlank())) {
            withTimeoutOrNull(1400L) {
                AuthRemoteApi.searchDirectory(context, query)
            } ?: Result.failure(IllegalStateException("offline_timeout"))
        } else {
            Result.success(null)
        }
        val hits = searchRes.getOrNull()
        if (hits != null && hits.length() > 0) {
            serverReached = true
            for (i in 0 until hits.length()) {
                val obj = hits.optJSONObject(i) ?: continue
                val pid = obj.optCleanString("publicId")
                val h = obj.optCleanString("handle").takeIf { it.isNotBlank() }
                val dn = obj.optCleanString("displayName").takeIf { it.isNotBlank() }
                val mk = obj.optCleanString("masterEd25519Hex", obj.optCleanString("masterVkHex"))
                val av = obj.optCleanString("avatarSpec").takeIf { it.isNotBlank() }
                val pidMatch = payload.publicIdHex.isNotBlank() && (
                    pid.equals(payload.publicIdHex, ignoreCase = true) ||
                        mk.equals(payload.publicIdHex, ignoreCase = true)
                    )
                val handleMatch = !payload.handle.isNullOrBlank() &&
                    h?.removePrefix("@").equals(payload.handle.removePrefix("@"), ignoreCase = true)
                if (pidMatch || handleMatch || i == 0) {
                    matchedPublicId = pid.ifBlank { matchedPublicId }
                    matchedHandle = h ?: matchedHandle
                    if (dn != null) matchedDisplayName = dn
                    matchedKeyHex = mk.ifBlank { matchedKeyHex }
                    if (av != null) matchedAvatar = av
                    if (pidMatch || handleMatch) break
                }
            }
        }

        if (hasNet && matchedPublicId.isNotBlank() && !serverReached) {
            withTimeoutOrNull(1200L) {
                AuthRemoteApi.fetchAccountProfileMeta(context, matchedPublicId)
            }?.getOrNull()?.let { meta ->
                serverReached = true
                if (meta.publicId.isNotBlank()) matchedPublicId = meta.publicId
                if (meta.masterVkHex.isNotBlank()) matchedKeyHex = meta.masterVkHex
                if (meta.displayName.isNotBlank()) matchedDisplayName = meta.displayName
                if (meta.handle.isNotBlank()) matchedHandle = meta.handle
                matchedBio = if (meta.hideBio) null else meta.bio.takeIf { it.isNotBlank() }
                matchedBirthday = if (meta.hideBirthday) null else meta.birthday.takeIf { it.isNotBlank() }
                matchedAvatar = if (meta.hideAvatar) null else meta.avatarSpec.takeIf { it.isNotBlank() }
            }
        }

        val computedFp = when {
            matchedKeyHex.isNotBlank() -> formatShortFingerprint(matchedKeyHex)
            matchedPublicId.isNotBlank() -> formatShortFingerprint(matchedPublicId)
            else -> formatShortFingerprint(payload.fingerprintHex)
        }

        val suppliedFpRaw = payload.fingerprintHex.removePrefix("0x").lowercase()
        val suppliedPidRaw = payload.publicIdHex.removePrefix("0x").lowercase()
        val keyCheckRaw = (matchedKeyHex.ifBlank { matchedPublicId }).lowercase()
        val pidMatchesServer = matchedPublicId.isNotBlank() && suppliedPidRaw.isNotBlank() && (
            matchedPublicId.equals(suppliedPidRaw, ignoreCase = true) ||
                matchedKeyHex.equals(suppliedPidRaw, ignoreCase = true)
            )
        val fpMatchesServer = suppliedFpRaw.isNotBlank() && (
            matchedPublicId.equals(suppliedFpRaw, ignoreCase = true) ||
                matchedKeyHex.equals(suppliedFpRaw, ignoreCase = true) ||
                keyCheckRaw.startsWith(suppliedFpRaw) ||
                suppliedFpRaw.startsWith(keyCheckRaw) ||
                sha256Hex(keyCheckRaw).startsWith(suppliedFpRaw) ||
                computedFp.removePrefix("0x").equals(suppliedFpRaw, ignoreCase = true)
            )
        val offlineSigOk = verifyOfflineQrPayloadSignature(payload)
        val mitm = when {
            serverReached && (pidMatchesServer || fpMatchesServer) -> MitmStatus.VERIFIED
            serverReached && suppliedFpRaw.isBlank() && matchedPublicId.isNotBlank() -> MitmStatus.VERIFIED
            serverReached -> MitmStatus.MISMATCH
            offlineSigOk -> MitmStatus.VERIFIED_OFFLINE
            payload.offlineSigHex.isNotBlank() -> MitmStatus.MISMATCH
            else -> MitmStatus.UNVERIFIED_OFFLINE
        }

        val cleanDisplay = matchedDisplayName?.takeIf { it.isNotBlank() && !it.equals("null", true) }
        val cleanHandle = matchedHandle?.takeIf { it.isNotBlank() && !it.equals("null", true) && !it.equals("@null", true) }
        val isRu = com.anongram.app.core.i18n.LanguageSettingsStore.language.value == com.anongram.app.core.i18n.AppLanguage.RU

        val myIdentity = com.anongram.app.features.auth.data.crypto.KeystoreVault(context).loadIdentity()
        val myPublicId = myIdentity?.publicId?.removePrefix("0x")?.trim()?.lowercase().orEmpty()
        val myMasterVk = (myIdentity?.masterVkHex?.takeIf { it.isNotBlank() } ?: myPublicId)
            .removePrefix("0x").trim().lowercase()
        val myHandle = myIdentity?.handle?.removePrefix("@")?.trim()?.lowercase().orEmpty()
        val cleanTargetHandle = cleanHandle?.removePrefix("@")?.trim()?.lowercase().orEmpty()
        val isOwnAccount = (matchedPublicId.isNotBlank() && (matchedPublicId == myPublicId || matchedPublicId == myMasterVk)) ||
            (matchedKeyHex.isNotBlank() && (matchedKeyHex == myMasterVk || matchedKeyHex == myPublicId)) ||
            (matchedPublicId.isBlank() && matchedKeyHex.isBlank() && myHandle.isNotBlank() && cleanTargetHandle == myHandle)
        if (isOwnAccount) {
            return ResolvedQrTarget.Error(
                if (isRu) "Нельзя сканировать собственный QR-код" else "Cannot scan your own QR code"
            )
        }

        val resolvedName = cleanDisplay
            ?: cleanHandle?.removePrefix("@")
            ?: if (isRu) "Анон" else "Anon"

        return ResolvedQrTarget.ContactProfile(
            VerifiedContactProfile(
                publicIdHex = matchedPublicId,
                displayName = resolvedName,
                handle = cleanHandle?.let { if (it.startsWith("@")) it else "@$it" },
                bio = matchedBio?.takeIf { it.isNotBlank() && !it.equals("null", true) },
                birthday = matchedBirthday?.takeIf { it.isNotBlank() && !it.equals("null", true) },
                fingerprintHex = computedFp,
                mitmStatus = mitm,
                avatarUri = matchedAvatar,
                masterVkHex = matchedKeyHex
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
