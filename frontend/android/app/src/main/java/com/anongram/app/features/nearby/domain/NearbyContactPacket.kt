package com.anongram.app.features.nearby.domain

import android.content.Context
import android.util.Base64
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.contacts.data.InMemoryContactRepository
import com.anongram.app.features.profile.avatar.ProfileAvatarStore
import com.anongram.app.features.profile.data.ProfileMetaStore
import com.anongram.app.features.qr.domain.MitmStatus
import com.anongram.app.features.qr.domain.UniversalQrRouter
import com.anongram.app.features.qr.domain.VerifiedContactProfile
import com.anongram.app.features.settings.dev.data.DevModeStore
import com.anongram.app.features.settings.privacy.data.PrivacyAudience
import com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore
import com.anongram.app.features.settings.privacy.data.PrivacyRuleKey
import com.anongram.app.features.transfer.Ed25519ToX25519
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

enum class NearbyTransportKind {
    BLUETOOTH,
    WIFI
}

enum class NearbyTransportFilter {
    ALL,
    BLUETOOTH,
    WIFI
}

data class NearbyDiscoveredPeer(
    val id: String,
    val beaconCode: String,
    val label: String,
    val transport: NearbyTransportKind,
    val host: String? = null,
    val port: Int = 0,
    val bleAddress: String? = null,
    val signalDbm: Int? = null,
    val previewName: String? = null,
    val previewHandle: String? = null,
    val previewAvatarSpec: String? = null,
    val previewBio: String? = null,
    val previewPkHex: String? = null,
    val ephemeralX25519Hex: String? = null
) {
    fun effectiveDisplayName(isRu: Boolean): String {
        val raw = previewName?.trim()?.takeIf {
            it.isNotBlank() &&
                !it.equals("null", true) &&
                !it.equals("Anonymous", true)
        }
        return raw
            ?: previewHandle?.removePrefix("@")?.trim()?.takeIf { it.isNotBlank() }
            ?: if (isRu) "Анон" else "Anon"
    }
}

data class NearbyContactPacket(
    val version: Int = 2,
    val sessionNonce: String,
    val pkHex: String,
    val masterVkHex: String = "",
    val displayName: String,
    val handle: String? = null,
    val bio: String? = null,
    val birthday: String? = null,
    val avatarSpec: String? = null,
    val isPreviewOnly: Boolean = false,
    val sigHex: String = ""
) {
    fun toJsonLine(): String {
        val parts = mutableListOf(
            "\"v\":$version",
            "\"nonce\":\"${escapeJson(sessionNonce)}\"",
            "\"pk\":\"${escapeJson(pkHex.lowercase())}\""
        )
        if (isPreviewOnly) {
            parts.add("\"peek\":1")
        }
        val cleanVk = masterVkHex.removePrefix("0x").trim().lowercase()
        if (cleanVk.isNotBlank()) {
            parts.add("\"vk\":\"${escapeJson(cleanVk)}\"")
        }
        val cleanName = displayName.trim().takeIf {
            it.isNotBlank() && !it.equals("Anonymous", true) && !it.equals("null", true)
        }
        if (!cleanName.isNullOrBlank()) {
            parts.add("\"name\":\"${escapeJson(cleanName.take(48))}\"")
        }
        val cleanHandle = handle?.removePrefix("@")?.trim()?.takeIf {
            it.isNotBlank() && !it.equals("ANONGRAM", true) && !it.equals("ANON", true) && !it.equals("null", true)
        }
        if (!cleanHandle.isNullOrBlank()) {
            parts.add("\"handle\":\"@${escapeJson(cleanHandle)}\"")
        }
        if (!isPreviewOnly && !bio.isNullOrBlank()) {
            parts.add("\"bio\":\"${escapeJson(bio.take(512))}\"")
        }
        if (!isPreviewOnly && !birthday.isNullOrBlank()) {
            parts.add("\"bd\":\"${escapeJson(birthday.take(32))}\"")
        }
        val cleanAv = avatarSpec?.trim()?.takeIf {
            it.isNotBlank() && !it.equals("null", true) && it.length <= 16_384
        }
        if (!cleanAv.isNullOrBlank()) {
            parts.add("\"av\":\"${escapeJson(cleanAv)}\"")
        }
        val cleanSig = sigHex.trim().lowercase()
        if (!isPreviewOnly && cleanSig.isNotBlank()) {
            parts.add("\"sig\":\"${escapeJson(cleanSig)}\"")
        }
        return "{${parts.joinToString(",")}}"
    }

    fun toPreviewCopy(): NearbyContactPacket {
        val photoAudience = PrivacyPolicyStore.state.value.ruleOf(PrivacyRuleKey.PROFILE_PHOTOS).audience
        val compactAvatar = avatarSpec?.takeIf { it.isNotBlank() && it.length <= 600 }
        return copy(
            bio = null,
            birthday = null,
            avatarSpec = if (photoAudience == PrivacyAudience.EVERYBODY) compactAvatar else null,
            isPreviewOnly = true,
            sigHex = ""
        )
    }

    /**
     * Динамически применяет локальные настройки конфиденциальности (Все / Контакты / Никто + Исключения)
     * конкретно для данного собеседника [peerPublicId] перед отправкой полного профиля.
     */
    fun filteredForPeer(context: Context, peerPublicId: String): NearbyContactPacket {
        PrivacyPolicyStore.load(context)
        val cleanPeerId = peerPublicId.removePrefix("0x").trim().lowercase()
        val isContact = cleanPeerId.isNotBlank() && InMemoryContactRepository.findByKeyOrId(cleanPeerId) != null
        val allowAvatar = PrivacyPolicyStore.isAllowedForPeer(PrivacyRuleKey.PROFILE_PHOTOS, cleanPeerId, isContact)
        val allowBio = PrivacyPolicyStore.isAllowedForPeer(PrivacyRuleKey.BIO, cleanPeerId, isContact)
        val allowBirthday = PrivacyPolicyStore.isAllowedForPeer(PrivacyRuleKey.BIRTHDAY, cleanPeerId, isContact)
        return copy(
            avatarSpec = if (allowAvatar) avatarSpec else null,
            bio = if (allowBio) bio else null,
            birthday = if (allowBirthday) birthday else null
        )
    }

    fun verifyOfflineSignature(): Boolean {
        val cleanVk = masterVkHex.removePrefix("0x").trim().lowercase()
        val cleanSig = sigHex.trim().lowercase()
        if (cleanVk.length != 64 || cleanSig.length != 128) return false
        return runCatching {
            val pub = KeyGenerator.hexToBytes(cleanVk)
            val sig = KeyGenerator.hexToBytes(cleanSig)
            val input = canonicalSignInput(
                sessionNonce = sessionNonce,
                pkHex = pkHex.removePrefix("0x").trim().lowercase(),
                masterVkHex = cleanVk,
                handle = handle?.removePrefix("@")?.trim().orEmpty(),
                displayName = displayName.trim()
            )
            KeyGenerator.verifyEd25519Signature(pub, input.toByteArray(Charsets.UTF_8), sig)
        }.getOrDefault(false)
    }

    fun toVerifiedProfile(isRu: Boolean = LanguageSettingsStore.language.value == AppLanguage.RU): VerifiedContactProfile {
        val offlineSigValid = verifyOfflineSignature()
        val status = when {
            offlineSigValid -> MitmStatus.VERIFIED_OFFLINE
            sigHex.isNotBlank() -> MitmStatus.MISMATCH
            else -> MitmStatus.UNVERIFIED_OFFLINE
        }
        return buildProfile(status = status, isRu = isRu)
    }

    suspend fun toVerifiedProfileAsync(
        context: Context,
        isRu: Boolean = LanguageSettingsStore.language.value == AppLanguage.RU
    ): VerifiedContactProfile = withContext(Dispatchers.IO) {
        val cleanPk = pkHex.removePrefix("0x").trim().lowercase()
        val cleanVk = masterVkHex.removePrefix("0x").trim().lowercase()
        val offlineSigValid = verifyOfflineSignature()

        var serverMeta = if (DevModeStore.isNetworkEnabled(context) && cleanPk.isNotBlank()) {
            withTimeoutOrNull(1400L) {
                AuthRemoteApi.fetchAccountProfileMeta(context, cleanPk).getOrNull()
            }
        } else null

        val status = when {
            serverMeta != null -> {
                val srvVk = serverMeta.masterVkHex.removePrefix("0x").trim().lowercase()
                val keyMatches = (srvVk.isBlank() || cleanVk.isBlank() || srvVk == cleanVk) &&
                    (serverMeta.publicId.isBlank() || serverMeta.publicId.equals(cleanPk, ignoreCase = true))
                if (keyMatches && (offlineSigValid || sigHex.isBlank())) {
                    MitmStatus.VERIFIED
                } else {
                    MitmStatus.MISMATCH
                }
            }
            offlineSigValid -> MitmStatus.VERIFIED_OFFLINE
            sigHex.isNotBlank() -> MitmStatus.MISMATCH
            else -> MitmStatus.UNVERIFIED_OFFLINE
        }
        buildProfile(
            status = status,
            isRu = isRu,
            overridePublicId = serverMeta?.publicId?.takeIf { it.isNotBlank() },
            overrideMasterVk = serverMeta?.masterVkHex?.takeIf { it.isNotBlank() },
            overrideBio = if (serverMeta != null) {
                if (serverMeta.hideBio) null else serverMeta.bio.takeIf { it.isNotBlank() } ?: bio
            } else bio,
            overrideBirthday = if (serverMeta != null) {
                if (serverMeta.hideBirthday) null else serverMeta.birthday.takeIf { it.isNotBlank() } ?: birthday
            } else birthday,
            overrideAvatar = if (serverMeta != null) {
                if (serverMeta.hideAvatar) null else serverMeta.avatarSpec.takeIf { it.isNotBlank() } ?: avatarSpec
            } else avatarSpec
        )
    }

    private fun buildProfile(
        status: MitmStatus,
        isRu: Boolean,
        overridePublicId: String? = null,
        overrideMasterVk: String? = null,
        overrideBio: String? = bio,
        overrideBirthday: String? = birthday,
        overrideAvatar: String? = avatarSpec
    ): VerifiedContactProfile {
        val cleanPk = (overridePublicId ?: pkHex).removePrefix("0x").trim().lowercase()
        val cleanVk = (overrideMasterVk ?: masterVkHex).removePrefix("0x").trim().lowercase()
        val cleanName = displayName.trim().takeIf {
            it.isNotBlank() && !it.equals("Anonymous", true) && !it.equals("null", true)
        }
            ?: handle?.removePrefix("@")?.trim()?.takeIf { it.isNotBlank() }
            ?: if (isRu) "Анон" else "Anon"
        val fp = UniversalQrRouter.formatShortFingerprint(cleanVk.ifBlank { cleanPk })
        return VerifiedContactProfile(
            publicIdHex = cleanPk,
            displayName = cleanName,
            handle = handle?.takeIf { it.isNotBlank() }?.let { if (it.startsWith("@")) it else "@$it" },
            bio = overrideBio?.takeIf { it.isNotBlank() },
            birthday = overrideBirthday?.takeIf { it.isNotBlank() && !it.equals("null", true) },
            fingerprintHex = fp,
            mitmStatus = status,
            avatarUri = overrideAvatar?.takeIf { it.isNotBlank() && !it.equals("null", true) },
            masterVkHex = cleanVk
        )
    }

    companion object {
        fun randomNonce(): String {
            val bytes = ByteArray(8)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }

        /**
         * Собирает локальный пакет с учётом настроек конфиденциальности (`PrivacyPolicyStore`):
         * загружает актуальные правила и метаданные (полную биографию, дату рождения, аватар).
         */
        fun buildLocal(
            context: Context,
            sessionNonce: String = randomNonce(),
            respectPrivacy: Boolean = true
        ): NearbyContactPacket {
            val appCtx = context.applicationContext
            PrivacyPolicyStore.load(appCtx)
            ProfileMetaStore.ensureLoaded(appCtx)
            ProfileAvatarStore.ensureLoaded(appCtx)
            val vault = KeystoreVault(appCtx)
            val identity = vault.loadIdentity()
            val storedMeta = ProfileMetaStore.profileFlow.value
            val accountPrefs = appCtx.getSharedPreferences("anongram_account_settings", Context.MODE_PRIVATE)
            val pkHex = identity?.publicId?.takeIf { it.isNotBlank() }
                ?: identity?.masterVkHex?.takeIf { it.isNotBlank() }
                ?: "8f91c2a0b47d12e8903fa12b94c8e391"
            val vkHex = identity?.masterVkHex?.trim()?.lowercase().orEmpty()
            val cleanHandle = (storedMeta?.username?.takeIf { it.isNotBlank() } ?: identity?.handle ?: vault.loadHandle())
                ?.removePrefix("@")?.trim()
                ?.takeIf { it.isNotBlank() && !it.equals("ANONGRAM", true) && !it.equals("ANON", true) && !it.equals("null", true) }
            val rawNick = (storedMeta?.displayName?.takeIf { it.isNotBlank() } ?: identity?.nickname)?.trim()?.takeIf {
                it.isNotBlank() &&
                    !it.equals("Anonymous", true) &&
                    !it.equals("Анон", true) &&
                    !it.equals("Anon", true) &&
                    !it.equals("null", true)
            }
            val hideAvatar = respectPrivacy && PrivacyPolicyStore.shouldStripFromServerPassport(PrivacyRuleKey.PROFILE_PHOTOS)
            val hideBio = respectPrivacy && PrivacyPolicyStore.shouldStripFromServerPassport(PrivacyRuleKey.BIO)
            val hideBirthday = respectPrivacy && PrivacyPolicyStore.shouldStripFromServerPassport(PrivacyRuleKey.BIRTHDAY)
            val compactAvatar = if (hideAvatar) {
                null
            } else {
                ProfileAvatarStore.encodeCompactNearbyAvatarSpec(ProfileAvatarStore.avatar.value, appCtx)
            }
            val rawBio = if (hideBio) {
                null
            } else {
                (storedMeta?.bio?.takeIf { it.isNotBlank() } ?: accountPrefs.getString("bio", null))
                    ?.trim()
                    ?.takeIf { it.isNotBlank() && !it.equals("null", true) }
                    ?.take(512)
            }
            val rawBirthday = if (hideBirthday) {
                null
            } else {
                (storedMeta?.birthday?.takeIf { it.isNotBlank() } ?: accountPrefs.getString("birthday", null))
                    ?.trim()
                    ?.takeIf { it.isNotBlank() && !it.equals("null", true) }
                    ?.take(32)
            }
            val sigHex = computePacketSignature(
                seedHex = vault.resolveMasterSigningSeedHex(),
                sessionNonce = sessionNonce,
                pkHex = pkHex,
                masterVkHex = vkHex,
                handle = cleanHandle.orEmpty(),
                displayName = rawNick.orEmpty()
            )
            return NearbyContactPacket(
                version = 2,
                sessionNonce = sessionNonce,
                pkHex = pkHex,
                masterVkHex = vkHex,
                displayName = rawNick.orEmpty(),
                handle = cleanHandle?.let { "@$it" },
                bio = rawBio,
                birthday = rawBirthday,
                avatarSpec = compactAvatar,
                sigHex = sigHex
            )
        }

        fun canonicalSignInput(
            sessionNonce: String,
            pkHex: String,
            masterVkHex: String,
            handle: String,
            displayName: String
        ): String = "AG_NB|$sessionNonce|${pkHex.lowercase()}|${masterVkHex.lowercase()}|$handle|$displayName"

        fun computePacketSignature(
            seedHex: String?,
            sessionNonce: String,
            pkHex: String,
            masterVkHex: String,
            handle: String,
            displayName: String
        ): String {
            val cleanSeed = seedHex?.trim()?.lowercase()?.takeIf { it.length == 64 } ?: return ""
            val cleanVk = masterVkHex.removePrefix("0x").trim().lowercase().takeIf { it.length == 64 } ?: return ""
            return runCatching {
                val seedBytes = KeyGenerator.hexToBytes(cleanSeed)
                try {
                    val pubHex = KeyGenerator.deriveEd25519PublicKey(seedBytes).joinToString("") { "%02x".format(it) }
                    if (!pubHex.equals(cleanVk, ignoreCase = true)) return@runCatching ""
                    val canonical = canonicalSignInput(
                        sessionNonce = sessionNonce,
                        pkHex = pkHex.removePrefix("0x").trim().lowercase(),
                        masterVkHex = cleanVk,
                        handle = handle.removePrefix("@").trim(),
                        displayName = displayName.trim()
                    )
                    KeyGenerator.signEd25519(seedBytes, canonical.toByteArray(Charsets.UTF_8))
                        .joinToString("") { "%02x".format(it) }
                } finally {
                    seedBytes.fill(0)
                }
            }.getOrDefault("")
        }

        fun parseJsonOrNull(raw: String): NearbyContactPacket? {
            return runCatching {
                val trimmed = raw.trim()
                if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null
                val map = parseFlatJsonObject(trimmed)
                val pk = map["pk"]?.removePrefix("0x")?.trim()?.lowercase().orEmpty()
                val nonce = map["nonce"]?.trim().orEmpty()
                if (pk.length < 8 || nonce.isBlank()) return null
                NearbyContactPacket(
                    version = map["v"]?.toIntOrNull() ?: 1,
                    sessionNonce = nonce,
                    pkHex = pk,
                    masterVkHex = map["vk"]?.removePrefix("0x")?.trim()?.lowercase().orEmpty(),
                    displayName = map["name"]?.trim().orEmpty(),
                    handle = map["handle"]?.trim()?.takeIf { it.isNotBlank() },
                    bio = map["bio"]?.trim()?.takeIf { it.isNotBlank() },
                    birthday = map["bd"]?.trim()?.takeIf { it.isNotBlank() && !it.equals("null", true) },
                    avatarSpec = map["av"]?.trim()?.takeIf { it.isNotBlank() && !it.equals("null", true) },
                    isPreviewOnly = map["peek"] == "1",
                    sigHex = map["sig"]?.trim()?.lowercase().orEmpty()
                )
            }.getOrNull()
        }

        private fun escapeJson(value: String): String = buildString(value.length) {
            for (ch in value) {
                when (ch) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (ch.code >= 0x20) append(ch)
                }
            }
        }

        private fun parseFlatJsonObject(json: String): Map<String, String> {
            val out = mutableMapOf<String, String>()
            val n = json.length
            var i = 0
            fun skipWs() {
                while (i < n && (json[i] == ' ' || json[i] == '\t' || json[i] == '\r' || json[i] == '\n' || json[i] == ',' || json[i] == '{' || json[i] == '}')) {
                    i++
                }
            }
            fun readQuoted(): String? {
                if (i >= n || json[i] != '"') return null
                i++ // skip opening quote
                val sb = StringBuilder()
                while (i < n) {
                    val ch = json[i++]
                    if (ch == '\\' && i < n) {
                        when (val next = json[i++]) {
                            '\\' -> sb.append('\\')
                            '"' -> sb.append('"')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            else -> sb.append(next)
                        }
                    } else if (ch == '"') {
                        return sb.toString()
                    } else {
                        sb.append(ch)
                    }
                }
                return null
            }

            while (i < n) {
                skipWs()
                if (i >= n) break
                val key = readQuoted()
                if (key == null) {
                    i++
                    continue
                }
                while (i < n && json[i] != ':') {
                    if (json[i] == ',' || json[i] == '}') break
                    i++
                }
                if (i >= n || json[i] != ':') continue
                i++ // skip ':'
                while (i < n && json[i].isWhitespace()) i++
                if (i >= n) break
                if (json[i] == '"') {
                    val value = readQuoted() ?: break
                    out[key] = value
                } else {
                    val start = i
                    while (i < n && (json[i].isLetterOrDigit() || json[i] == '-' || json[i] == '.')) {
                        i++
                    }
                    if (i > start) {
                        out[key] = json.substring(start, i)
                    }
                }
            }
            return out
        }

        private fun unescapeJson(value: String): String = buildString(value.length) {
            var i = 0
            while (i < value.length) {
                val c = value[i]
                if (c == '\\' && i + 1 < value.length) {
                    when (val next = value[i + 1]) {
                        '\\' -> append('\\')
                        '"' -> append('"')
                        'n' -> append('\n')
                        'r' -> append('\r')
                        't' -> append('\t')
                        else -> append(next)
                    }
                    i += 2
                } else {
                    append(c)
                    i++
                }
            }
        }

        /**
         * Детерминированный 4-значный SAS-код для взаимной сверки двумя устройствами поблизости.
         */
        fun computeSasCode(
            localNonce: String,
            localPkHex: String,
            remoteNonce: String,
            remotePkHex: String
        ): String {
            val a = "${localNonce.trim().lowercase()}:${localPkHex.trim().lowercase()}"
            val b = "${remoteNonce.trim().lowercase()}:${remotePkHex.trim().lowercase()}"
            val pair = if (a <= b) "$a|$b" else "$b|$a"
            val hash = MessageDigest.getInstance("SHA-256").digest(pair.toByteArray(Charsets.UTF_8))
            val num = ((hash[0].toInt() and 0xFF) shl 8) or (hash[1].toInt() and 0xFF)
            return "%04d".format(num % 10_000)
        }

        /** Детерминированный выбор инициатора GATT-сеанса для предотвращения гонки при встречном подключении. */
        fun isPreferredInitiator(localBeacon: String, remoteBeacon: String): Boolean =
            localBeacon.uppercase() < remoteBeacon.uppercase()

        /** Разбивает payload на чанки для быстрой передачи по BLE GATT (учитывая лимит UTF-8 байт под MTU). */
        fun splitChunks(payload: String, maxChunkChars: Int = 380): List<String> {
            if (payload.isEmpty()) return emptyList()
            val safeByteLimit = maxChunkChars.coerceIn(6, 480)
            val totalUtf8 = payload.toByteArray(Charsets.UTF_8).size
            if (totalUtf8 <= safeByteLimit && payload.startsWith("{")) {
                return listOf(payload)
            }
            val slices = mutableListOf<String>()
            var idx = 0
            val len = payload.length
            while (idx < len) {
                var end = idx
                var bytesCount = 0
                while (end < len) {
                    val cp = payload.codePointAt(end)
                    val charCount = Character.charCount(cp)
                    val cpBytes = when {
                        cp <= 0x7F -> 1
                        cp <= 0x7FF -> 2
                        cp <= 0xFFFF -> 3
                        else -> 4
                    }
                    if (bytesCount > 0 && bytesCount + cpBytes > safeByteLimit) break
                    bytesCount += cpBytes
                    end += charCount
                }
                if (end == idx) {
                    end += Character.charCount(payload.codePointAt(idx))
                }
                slices.add(payload.substring(idx, end))
                idx = end
            }
            val total = slices.size
            return slices.mapIndexed { partIdx, slice ->
                "AGF|$partIdx|$total|$slice"
            }
        }
    }
}

data class PendingNearbyVerification(
    val peer: NearbyDiscoveredPeer,
    val remotePacket: NearbyContactPacket,
    val sasCode: String
)

/**
 * Эфемерная пара ключей X25519 для одной сессии Nearby/BLE без привязки к постоянному ключу аккаунта.
 */
class NearbyEphemeralKeyPair(
    val privateScalar: ByteArray,
    val publicKeyBytes: ByteArray
) {
    val publicKeyHex: String = publicKeyBytes.joinToString("") { "%02x".format(it) }

    fun zeroize() {
        privateScalar.fill(0)
    }

    companion object {
        fun generate(): NearbyEphemeralKeyPair {
            val sk = Ed25519ToX25519.generateEphemeralX25519PrivateKey()
            val pk = Ed25519ToX25519.x25519PublicKeyFromPrivate(sk)
            return NearbyEphemeralKeyPair(sk, pk)
        }
    }
}

/**
 * Минимальный открытый ответ на PEEK/Discovery:
 * передаёт ТОЛЬКО эфемерный beaconCode, sessionNonce и эфемерный публичный ключ X25519.
 * Никакие данные профиля (имя, @handle, аватар, bio, дата рождения, publicId/masterVk) в открытом виде не передаются.
 */
data class NearbyEphemeralHello(
    val beaconCode: String,
    val sessionNonce: String,
    val ephemeralX25519Hex: String
) {
    fun toJsonLine(): String = JSONObject().apply {
        put("v", 3)
        put("peek", 1)
        put("beacon", beaconCode.trim().uppercase())
        put("nonce", sessionNonce.trim())
        put("eph", ephemeralX25519Hex.trim().lowercase())
    }.toString()

    companion object {
        fun parseJsonOrNull(raw: String): NearbyEphemeralHello? = runCatching {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null
            val obj = JSONObject(trimmed)
            if (obj.optInt("peek", 0) != 1) return null
            val eph = obj.optString("eph", "").removePrefix("0x").trim().lowercase()
            val nonce = obj.optString("nonce", "").trim()
            val beacon = obj.optString("beacon", "").trim().uppercase()
                .ifBlank { nonce.take(6).uppercase() }
            if (eph.length != 64 || !eph.all { it in '0'..'9' || it in 'a'..'f' }) return null
            if (beacon.isBlank() || nonce.isBlank()) return null
            NearbyEphemeralHello(
                beaconCode = beacon,
                sessionNonce = nonce,
                ephemeralX25519Hex = eph
            )
        }.getOrNull()
    }
}

/**
 * Временный End-to-End шифрованный конверт сессии Nearby (X25519 ECDH + HKDF-SHA256 + AES-256-GCM).
 * Полная карточка контакта [NearbyContactPacket] запечатывается внутри шифротекста и привязывается к AAD и nonce сессии.
 */
data class NearbyEphemeralEnvelope(
    val beaconCode: String,
    val sessionNonce: String,
    val senderEphHex: String,
    val ivHex: String,
    val ciphertextB64: String
) {
    fun toJsonLine(): String = JSONObject().apply {
        put("v", 3)
        put("e2ee", 1)
        put("beacon", beaconCode.trim().uppercase())
        put("nonce", sessionNonce.trim())
        put("eph", senderEphHex.trim().lowercase())
        put("iv", ivHex.trim().lowercase())
        put("ct", ciphertextB64)
    }.toString()

    fun decryptPacket(recipientKeyPair: NearbyEphemeralKeyPair): NearbyContactPacket? {
        val cleanSenderEph = senderEphHex.removePrefix("0x").trim().lowercase()
        val cleanRecipientEph = recipientKeyPair.publicKeyHex.trim().lowercase()
        val cleanIv = ivHex.trim().lowercase()
        if (cleanSenderEph.length != 64 || cleanIv.length != 24 || ciphertextB64.isBlank() || sessionNonce.isBlank()) {
            return null
        }
        return runCatching {
            val senderEphBytes = KeyGenerator.hexToBytes(cleanSenderEph)
            val ivBytes = KeyGenerator.hexToBytes(cleanIv)
            val ctBytes = Base64.decode(ciphertextB64, Base64.DEFAULT)
            val sharedSecret = Ed25519ToX25519.x25519SharedSecret(recipientKeyPair.privateScalar, senderEphBytes)
                ?: return null
            val salt = buildSessionSalt(senderEphBytes, cleanSenderEph, recipientKeyPair.publicKeyBytes, cleanRecipientEph)
            val aesKey = hkdfSha256(salt = salt, ikm = sharedSecret, info = HKDF_INFO, length = 32)
            try {
                val aad = buildAad(sessionNonce, cleanSenderEph, cleanRecipientEph)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(128, ivBytes))
                cipher.updateAAD(aad)
                val plaintext = cipher.doFinal(ctBytes)
                val json = String(plaintext, Charsets.UTF_8)
                NearbyContactPacket.parseJsonOrNull(json)?.takeIf { !it.isPreviewOnly }
            } finally {
                sharedSecret.fill(0)
                aesKey.fill(0)
            }
        }.getOrNull()
    }

    companion object {
        const val AAD_CONTEXT = "anongram/nearby-e2ee/v1"
        private val HKDF_INFO = AAD_CONTEXT.toByteArray(Charsets.UTF_8)
        private val secureRandom = SecureRandom()

        fun sealPacket(
            senderKeyPair: NearbyEphemeralKeyPair,
            recipientEphHex: String,
            packet: NearbyContactPacket
        ): NearbyEphemeralEnvelope? {
            val cleanRecipientEph = recipientEphHex.removePrefix("0x").trim().lowercase()
            if (cleanRecipientEph.length != 64 || !cleanRecipientEph.all { it in '0'..'9' || it in 'a'..'f' }) {
                return null
            }
            val cleanSenderEph = senderKeyPair.publicKeyHex.trim().lowercase()
            val nonce = packet.sessionNonce.trim().ifBlank { NearbyContactPacket.randomNonce() }
            val beacon = nonce.take(6).uppercase()
            return runCatching {
                val recipientEphBytes = KeyGenerator.hexToBytes(cleanRecipientEph)
                val sharedSecret = Ed25519ToX25519.x25519SharedSecret(senderKeyPair.privateScalar, recipientEphBytes)
                    ?: return null
                val salt = buildSessionSalt(senderKeyPair.publicKeyBytes, cleanSenderEph, recipientEphBytes, cleanRecipientEph)
                val aesKey = hkdfSha256(salt = salt, ikm = sharedSecret, info = HKDF_INFO, length = 32)
                try {
                    val ivBytes = ByteArray(12).also { secureRandom.nextBytes(it) }
                    val aad = buildAad(nonce, cleanSenderEph, cleanRecipientEph)
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(128, ivBytes))
                    cipher.updateAAD(aad)
                    val ctBytes = cipher.doFinal(packet.toJsonLine().toByteArray(Charsets.UTF_8))
                    NearbyEphemeralEnvelope(
                        beaconCode = beacon,
                        sessionNonce = nonce,
                        senderEphHex = cleanSenderEph,
                        ivHex = ivBytes.joinToString("") { "%02x".format(it) },
                        ciphertextB64 = Base64.encodeToString(ctBytes, Base64.NO_WRAP)
                    )
                } finally {
                    sharedSecret.fill(0)
                    aesKey.fill(0)
                }
            }.getOrNull()
        }

        fun parseJsonOrNull(raw: String): NearbyEphemeralEnvelope? = runCatching {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null
            val obj = JSONObject(trimmed)
            if (obj.optInt("e2ee", 0) != 1) return null
            val eph = obj.optString("eph", "").removePrefix("0x").trim().lowercase()
            val nonce = obj.optString("nonce", "").trim()
            val beacon = obj.optString("beacon", "").trim().uppercase()
                .ifBlank { nonce.take(6).uppercase() }
            val iv = obj.optString("iv", "").trim().lowercase()
            val ct = obj.optString("ct", "").trim()
            if (eph.length != 64 || iv.length != 24 || ct.isBlank() || nonce.isBlank()) return null
            NearbyEphemeralEnvelope(
                beaconCode = beacon,
                sessionNonce = nonce,
                senderEphHex = eph,
                ivHex = iv,
                ciphertextB64 = ct
            )
        }.getOrNull()

        private fun buildSessionSalt(
            ephA: ByteArray,
            ephAHex: String,
            ephB: ByteArray,
            ephBHex: String
        ): ByteArray = if (ephAHex <= ephBHex) ephA + ephB else ephB + ephA

        private fun buildAad(
            sessionNonce: String,
            senderEphHex: String,
            recipientEphHex: String
        ): ByteArray = "$AAD_CONTEXT|$sessionNonce|$senderEphHex|$recipientEphHex".toByteArray(Charsets.UTF_8)

        private fun hkdfSha256(salt: ByteArray, ikm: ByteArray, info: ByteArray, length: Int): ByteArray {
            val effectiveSalt = if (salt.isNotEmpty()) salt else ByteArray(32)
            val prkMac = Mac.getInstance("HmacSHA256")
            prkMac.init(SecretKeySpec(effectiveSalt, "HmacSHA256"))
            val prk = prkMac.doFinal(ikm)

            val out = ByteArray(length)
            var t = ByteArray(0)
            var offset = 0
            var counter = 1
            while (offset < length) {
                val mac = Mac.getInstance("HmacSHA256")
                mac.init(SecretKeySpec(prk, "HmacSHA256"))
                mac.update(t)
                mac.update(info)
                mac.update(counter.toByte())
                t = mac.doFinal()
                val toCopy = minOf(t.size, length - offset)
                System.arraycopy(t, 0, out, offset, toCopy)
                offset += toCopy
                counter++
            }
            prk.fill(0)
            return out
        }
    }
}
