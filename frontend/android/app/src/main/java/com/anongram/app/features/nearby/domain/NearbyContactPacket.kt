package com.anongram.app.features.nearby.domain

import android.content.Context
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.profile.avatar.ProfileAvatarStore
import com.anongram.app.features.qr.domain.MitmStatus
import com.anongram.app.features.qr.domain.UniversalQrRouter
import com.anongram.app.features.qr.domain.VerifiedContactProfile
import com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore
import com.anongram.app.features.settings.privacy.data.PrivacyRuleKey
import java.security.MessageDigest
import java.security.SecureRandom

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
    val previewPkHex: String? = null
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
    val avatarSpec: String? = null,
    val isPreviewOnly: Boolean = false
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
            parts.add("\"bio\":\"${escapeJson(bio.take(99))}\"")
        }
        val cleanAv = avatarSpec?.trim()?.takeIf {
            it.isNotBlank() && !it.equals("null", true) && it.length <= 16_384
        }
        if (!cleanAv.isNullOrBlank()) {
            parts.add("\"av\":\"${escapeJson(cleanAv)}\"")
        }
        return "{${parts.joinToString(",")}}"
    }

    fun toPreviewCopy(): NearbyContactPacket = copy(
        bio = null,
        isPreviewOnly = true
    )

    fun toVerifiedProfile(isRu: Boolean = LanguageSettingsStore.language.value == AppLanguage.RU): VerifiedContactProfile {
        val cleanPk = pkHex.removePrefix("0x").trim().lowercase()
        val cleanVk = masterVkHex.removePrefix("0x").trim().lowercase()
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
            bio = bio?.takeIf { it.isNotBlank() },
            fingerprintHex = fp,
            mitmStatus = MitmStatus.VERIFIED,
            avatarUri = avatarSpec?.takeIf { it.isNotBlank() && !it.equals("null", true) },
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
         * Собирает локальный пакет с учётом настроек конфиденциальности:
         * если пользователь скрыл фото или «О себе» (`PrivacyAudience.NOBODY`),
         * эти поля не попадают в пакет даже в локальном оффлайн-обмене по Bluetooth / Wi-Fi.
         */
        fun buildLocal(
            context: Context,
            sessionNonce: String = randomNonce(),
            respectPrivacy: Boolean = true
        ): NearbyContactPacket {
            val appCtx = context.applicationContext
            ProfileAvatarStore.ensureLoaded(appCtx)
            val vault = KeystoreVault(appCtx)
            val identity = vault.loadIdentity()
            val pkHex = identity?.publicId?.takeIf { it.isNotBlank() }
                ?: identity?.masterVkHex?.takeIf { it.isNotBlank() }
                ?: "8f91c2a0b47d12e8903fa12b94c8e391"
            val vkHex = identity?.masterVkHex?.trim()?.lowercase().orEmpty()
            val cleanHandle = (identity?.handle ?: vault.loadHandle())
                ?.removePrefix("@")?.trim()
                ?.takeIf { it.isNotBlank() && !it.equals("ANONGRAM", true) && !it.equals("ANON", true) && !it.equals("null", true) }
            val rawNick = identity?.nickname?.trim()?.takeIf {
                it.isNotBlank() &&
                    !it.equals("Anonymous", true) &&
                    !it.equals("Анон", true) &&
                    !it.equals("Anon", true) &&
                    !it.equals("null", true)
            }
            val hideAvatar = respectPrivacy && PrivacyPolicyStore.shouldStripFromServerPassport(PrivacyRuleKey.PROFILE_PHOTOS)
            val hideBio = respectPrivacy && PrivacyPolicyStore.shouldStripFromServerPassport(PrivacyRuleKey.BIO)
            val compactAvatar = if (hideAvatar) {
                null
            } else {
                ProfileAvatarStore.encodeCompactNearbyAvatarSpec(ProfileAvatarStore.avatar.value, appCtx)
            }
            val rawBio = if (hideBio) {
                null
            } else {
                appCtx.getSharedPreferences("anongram_account_settings", Context.MODE_PRIVATE)
                    .getString("bio", null)
                    ?.trim()
                    ?.takeIf { it.isNotBlank() && !it.equals("null", true) }
                    ?.take(99)
            }
            return NearbyContactPacket(
                version = 2,
                sessionNonce = sessionNonce,
                pkHex = pkHex,
                masterVkHex = vkHex,
                displayName = rawNick.orEmpty(),
                handle = cleanHandle?.let { "@$it" },
                bio = rawBio,
                avatarSpec = compactAvatar
            )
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
                    avatarSpec = map["av"]?.trim()?.takeIf { it.isNotBlank() && !it.equals("null", true) },
                    isPreviewOnly = map["peek"] == "1"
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

        /** Разбивает payload на чанки для быстрой передачи по BLE GATT (учитывая лимит MTU). */
        fun splitChunks(payload: String, maxChunkChars: Int = 380): List<String> {
            if (payload.isEmpty()) return emptyList()
            val safeSize = maxChunkChars.coerceIn(100, 480)
            val total = (payload.length + safeSize - 1) / safeSize
            if (total <= 1 && payload.startsWith("{") && payload.length <= safeSize) {
                return listOf(payload)
            }
            return List(total) { idx ->
                val start = idx * safeSize
                val end = minOf(payload.length, start + safeSize)
                "AGF|$idx|$total|${payload.substring(start, end)}"
            }
        }
    }
}

data class PendingNearbyVerification(
    val peer: NearbyDiscoveredPeer,
    val remotePacket: NearbyContactPacket,
    val sasCode: String
)
