package com.anongram.app.features.nearby.domain

import com.anongram.app.features.qr.domain.MitmStatus
import com.anongram.app.features.qr.domain.UniversalQrRouter
import com.anongram.app.features.qr.domain.VerifiedContactProfile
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
    val signalDbm: Int? = null
)

data class NearbyContactPacket(
    val version: Int = 1,
    val sessionNonce: String,
    val pkHex: String,
    val displayName: String,
    val handle: String? = null,
    val bio: String? = null
) {
    fun toJsonLine(): String {
        val parts = mutableListOf(
            "\"v\":$version",
            "\"nonce\":\"${escapeJson(sessionNonce)}\"",
            "\"pk\":\"${escapeJson(pkHex.lowercase())}\""
        )
        if (displayName.isNotBlank()) {
            parts.add("\"name\":\"${escapeJson(displayName.take(48))}\"")
        }
        val cleanHandle = handle?.removePrefix("@")?.trim()?.takeIf {
            it.isNotBlank() && !it.equals("ANONGRAM", true) && !it.equals("ANON", true)
        }
        if (!cleanHandle.isNullOrBlank()) {
            parts.add("\"handle\":\"@${escapeJson(cleanHandle)}\"")
        }
        if (!bio.isNullOrBlank()) {
            parts.add("\"bio\":\"${escapeJson(bio.take(120))}\"")
        }
        return "{${parts.joinToString(",")}}"
    }

    fun toVerifiedProfile(): VerifiedContactProfile {
        val cleanPk = pkHex.removePrefix("0x").trim().lowercase()
        val cleanName = displayName.trim().ifBlank {
            handle?.removePrefix("@")?.takeIf { it.isNotBlank() }
                ?: "Anon ${cleanPk.take(6).uppercase()}"
        }
        val fp = UniversalQrRouter.formatShortFingerprint(cleanPk)
        return VerifiedContactProfile(
            publicIdHex = cleanPk,
            displayName = cleanName,
            handle = handle?.takeIf { it.isNotBlank() }?.let { if (it.startsWith("@")) it else "@$it" },
            bio = bio?.takeIf { it.isNotBlank() },
            fingerprintHex = fp,
            mitmStatus = MitmStatus.VERIFIED
        )
    }

    companion object {
        fun randomNonce(): String {
            val bytes = ByteArray(8)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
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
                    displayName = map["name"]?.trim().orEmpty(),
                    handle = map["handle"]?.trim()?.takeIf { it.isNotBlank() },
                    bio = map["bio"]?.trim()?.takeIf { it.isNotBlank() }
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
            val stringFieldRegex = Regex("\"([a-zA-Z0-9_]+)\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
            for (m in stringFieldRegex.findAll(json)) {
                val k = m.groupValues[1]
                val v = unescapeJson(m.groupValues[2])
                out[k] = v
            }
            val intFieldRegex = Regex("\"([a-zA-Z0-9_]+)\"\\s*:\\s*(\\d+)")
            for (m in intFieldRegex.findAll(json)) {
                val k = m.groupValues[1]
                if (k !in out) out[k] = m.groupValues[2]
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
            val pairA = "${localPkHex.lowercase()}:${localNonce.lowercase()}"
            val pairB = "${remotePkHex.lowercase()}:${remoteNonce.lowercase()}"
            val ordered = if (pairA <= pairB) "$pairA|$pairB" else "$pairB|$pairA"
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(ordered.toByteArray(Charsets.UTF_8))
            val value = (((digest[0].toInt() and 0xFF) shl 8) or (digest[1].toInt() and 0xFF)) % 10000
            return value.toString().padStart(4, '0')
        }
    }
}

data class PendingNearbyVerification(
    val peer: NearbyDiscoveredPeer,
    val remotePacket: NearbyContactPacket,
    val sasCode: String
)
