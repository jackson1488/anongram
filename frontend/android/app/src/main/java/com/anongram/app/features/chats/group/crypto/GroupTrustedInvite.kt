package com.anongram.app.features.chats.group.crypto

import android.content.Context
import com.anongram.app.core.crypto.NativeCryptoBridge
import com.anongram.app.core.db.schema.core.SecureKvDao
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.chats.group.domain.GroupDetailsUi
import com.anongram.app.features.transfer.MultiDeviceChatSyncManager
import org.json.JSONObject
import java.net.URI
import java.security.SecureRandom

/** The link carries a bearer signing key. Only signatures leave this device during redemption. */
internal object GroupTrustedInvite {
    private const val HOST = "group-invite"
    private const val SCHEME = "anongram://$HOST/"
    private const val PREFIX = "group_invite_anchor."
    private val codePattern = Regex("[0-9a-f]{24}")
    private val groupPattern = Regex("[0-9a-f]{32}")
    private val digestPattern = Regex("[0-9a-f]{64}")
    private val signaturePattern = Regex("[0-9a-f]{128}")

    data class Anchor(val owner: String, val epoch: Int, val digest: String)

    data class Link(
        val code: String,
        val groupId: String,
        val anchor: Anchor,
        val issuer: String,
        val device: String,
        private val seed: String,
        private val grantSignature: String
    ) {
        fun claim(publicId: String, previousDigest: String, passportDigest: String): JSONObject {
            require(digestPattern.matches(publicId) && digestPattern.matches(previousDigest) &&
                digestPattern.matches(passportDigest))
            val secret = KeyGenerator.hexToBytes(seed)
            return try {
                val key = KeyGenerator.bytesToHex(KeyGenerator.deriveEd25519PublicKey(secret))
                val transcript = "ANONGRAM_GROUP_INVITE_JOIN_V1|$groupId|$code|$previousDigest|$publicId|$passportDigest"
                val signature = NativeCryptoBridge.signGroupDevice(secret, transcript.toByteArray())
                    ?: error("group_invite_sign_failed")
                JSONObject().put("previousDigest", previousDigest)
                    .put("signature", KeyGenerator.bytesToHex(signature))
                    .put("grant", JSONObject().put("code", code).put("issuerId", issuer).put("deviceId", device)
                        .put("ownerId", anchor.owner).put("anchorEpoch", anchor.epoch).put("anchorDigest", anchor.digest)
                        .put("bearerKey", key).put("signature", grantSignature))
            } finally {
                secret.fill(0)
            }
        }

        override fun toString(): String = "GroupInvite($groupId)"
    }

    fun parse(raw: String): Link? {
        if (!isTrustedLink(raw)) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (uri.host != HOST || uri.rawQuery != null || uri.rawUserInfo != null) return null
        val code = uri.rawPath?.removePrefix("/")?.takeIf(codePattern::matches) ?: return null
        val parts = uri.rawFragment?.takeIf { it.length <= 480 }?.split('.') ?: return null
        if (parts.size != 9 || parts[0] != "1") return null
        val group = parts[1]
        val owner = parts[2]
        val digest = parts[4]
        val issuer = parts[5]
        val device = parts[6]
        val seed = parts[7]
        val signature = parts[8]
        val epoch = parts[3].toIntOrNull()?.takeIf { it > 0 } ?: return null
        if (!groupPattern.matches(group) || !digestPattern.matches(owner) || !digestPattern.matches(digest) ||
            !digestPattern.matches(issuer) || !groupPattern.matches(device) || !digestPattern.matches(seed) ||
            !signaturePattern.matches(signature)
        ) return null
        return Link(code, group, Anchor(owner, epoch, digest), issuer, device, seed, signature)
    }

    fun isTrustedLink(raw: String): Boolean = raw.startsWith(SCHEME)

    fun code(raw: String): String = if (isTrustedLink(raw)) {
        parse(raw)?.code ?: error("invalid_invite_code")
    } else raw.trim().removePrefix("+")

    fun forSharing(context: Context, group: GroupDetailsUi, raw: String): String {
        if (isTrustedLink(raw)) return raw
        val code = runCatching { URI(raw).path.substringAfterLast('/') }.getOrNull()
            ?.removePrefix("+")?.takeIf(codePattern::matches) ?: return raw
        val roster = GroupRosterTrust.current(group) ?: return raw
        val vault = KeystoreVault(context)
        val issuer = vault.loadIdentity()?.publicId ?: return raw
        val device = vault.loadDeviceIdHex().lowercase()
        val member = roster.body.optJSONArray("members") ?: return raw
        val authorized = (0 until member.length()).map(member::getJSONObject).any {
            it.optString("publicId") == issuer && (it.optString("role") == "OWNER" || it.optInt("grants") and 1 != 0)
        }
        if (!authorized || roster.key(issuer, device) == null) return raw
        val owner = roster.body.getString("ownerId")
        val signer = MultiDeviceChatSyncManager.loadMyEd25519Seed(context) ?: return raw
        val secret = ByteArray(32).also(SecureRandom()::nextBytes)
        return try {
            val seed = KeyGenerator.bytesToHex(secret)
            val key = KeyGenerator.bytesToHex(KeyGenerator.deriveEd25519PublicKey(secret))
            val transcript = "ANONGRAM_GROUP_INVITE_V1|${group.groupId}|$code|$issuer|$device|$owner|${roster.epoch}|${roster.digest}|$key"
            val signed = NativeCryptoBridge.signGroupDevice(signer, transcript.toByteArray()) ?: return raw
            val signature = KeyGenerator.bytesToHex(signed)
            "$SCHEME$code#1.${group.groupId}.$owner.${roster.epoch}.${roster.digest}.$issuer.$device.$seed.$signature"
        } finally {
            signer.fill(0)
            secret.fill(0)
        }
    }

    fun remember(link: Link) {
        val anchor = link.anchor
        SecureKvDao.put(PREFIX + link.groupId, "${anchor.owner}:${anchor.epoch}:${anchor.digest}")
    }

    fun anchor(groupId: String): Anchor? {
        val fields = SecureKvDao.get(PREFIX + groupId)?.split(':') ?: return null
        if (fields.size != 3 || !digestPattern.matches(fields[0]) || !digestPattern.matches(fields[2])) return null
        val epoch = fields[1].toIntOrNull()?.takeIf { it > 0 } ?: return null
        return Anchor(fields[0], epoch, fields[2])
    }

    fun forget(groupId: String) = SecureKvDao.remove(PREFIX + groupId)
}
