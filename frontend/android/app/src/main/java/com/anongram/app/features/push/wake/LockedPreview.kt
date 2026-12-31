package com.anongram.app.features.push.wake

import android.content.Context
import com.anongram.app.core.crypto.NativeCryptoBridge
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.chats.group.data.GroupRemoteApi
import com.anongram.app.features.push.messages.ChatMessageNotifications
import com.anongram.app.features.settings.notifications.data.ChatNotificationSettings
import com.anongram.app.features.settings.notifications.data.NotificationDelivery
import com.anongram.app.features.settings.notifications.data.NotificationPreview
import com.anongram.app.features.transfer.MultiDeviceChatSyncManager
import com.anongram.app.features.transfer.MultiDeviceWsCipher
import org.json.JSONArray
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/** Optional notification excerpts with their own keys and lifetime. Chat keys and history stay in their existing path. */
internal object LockedPreview {
    private const val CERT_LIFETIME = 7 * 86_400L
    private const val EXCERPT_LIFETIME = 900L
    private val accountPattern = Regex("[0-9a-f]{32,128}")
    private val devicePattern = Regex("[0-9a-f]{32}")
    private val messagePattern = Regex("[0-9a-f-]{36}")
    private val encoder = Base64.getEncoder()
    private val decoder = Base64.getDecoder()
    private val cache = ConcurrentHashMap<Pair<String, String>, Pair<Long, JSONArray>>()

    private fun now() = System.currentTimeMillis() / 1000

    private fun keyTranscript(account: String, device: String, expiry: Long, key: String) =
        "anongram/notification-preview-key/v1|$account|$device|$expiry|$key".toByteArray()

    private fun aad(sender: String, senderDevice: String, recipient: String, target: String, msg: String, time: Long) =
        "anongram/notification-preview/v1|$sender|$senderDevice|$recipient|$target|$msg|$time".toByteArray()

    private fun signedPayload(aad: ByteArray, ct: String, wrap: String) =
        aad + "|$ct|$wrap".toByteArray()

    private fun policy(context: Context, account: String) = context.getSharedPreferences(
        AnonGramEncryptedDb.scopedPrefsName("anongram_preview_policy", account), Context.MODE_PRIVATE
    )

    private fun digest(value: String) =
        KeyGenerator.bytesToHex(MessageDigest.getInstance("SHA-256").digest(value.toByteArray()))

    fun capturePolicy(context: Context) {
        if (!FcmWakeSettings.lockedPreview(context)) return
        val account = KeystoreVault(context).loadIdentity()?.publicId ?: return
        val event = AnonGramEncryptedDb.scopeStateFlow.value
        if (event.scope != AnonGramEncryptedDb.normalizeScope(account)) return
        AnonGramEncryptedDb.withNotificationSession(event) {
            val allowed = ChatsDbDao.loadAllChatMeta().values.mapNotNull { meta ->
                val peer = meta.chatId.removePrefix("dm_")
                if (!meta.chatId.startsWith("dm_") || !peer.matches(accountPattern) ||
                    meta.chatType != "direct" || ChatMessageNotifications.playMode(context, meta) == NotificationDelivery.OFF ||
                    ChatMessageNotifications.preview(context, meta) != NotificationPreview.FULL) null
                else digest(peer)
            }.toSet()
            policy(context, account).edit().putStringSet("allowed", allowed).apply()
        }
    }

    fun clear(context: Context) {
        val vault = KeystoreVault(context)
        val account = vault.loadIdentity()?.publicId ?: return
        vault.clearNotificationPreviewKey(account)
        policy(context, account).edit().clear().apply()
    }

    fun certificate(context: Context, account: String, device: String): String? = runCatching {
        val vault = KeystoreVault(context)
        if (vault.loadIdentity()?.publicId != account || vault.loadDeviceIdHex().lowercase() != device) return null
        val (pk, sk) = vault.notificationPreviewKey(account, create = true) ?: return null
        sk.fill(0)
        val publicKey = encoder.encodeToString(pk)
        val expiry = now() + CERT_LIFETIME
        val seed = MultiDeviceChatSyncManager.loadMyEd25519Seed(context) ?: return null
        val signature = try {
            NativeCryptoBridge.signGroupDevice(seed, keyTranscript(account, device, expiry, publicKey))
        } finally {
            seed.fill(0)
        } ?: return null
        "$expiry|$publicKey|${encoder.encodeToString(signature)}"
    }.getOrNull()

    suspend fun attach(context: Context, recipient: String, messageId: String, rawText: String, wraps: JSONArray) {
        val excerpt = rawText.trim().replace(Regex("[\\p{Cntrl}\\p{Cf}]+"), " ").take(240)
        if (excerpt.isBlank() || !recipient.matches(accountPattern) || !messageId.matches(messagePattern)) return
        val vault = KeystoreVault(context)
        val sender = vault.loadIdentity()?.publicId ?: return
        val senderDevice = vault.loadDeviceIdHex().lowercase()
        if (recipient == sender || !senderDevice.matches(devicePattern)) return
        val cacheKey = sender to recipient
        val cached = cache[cacheKey]?.takeIf { now() - it.first in 0..60 }
        val certificates = cached?.second ?: GroupRemoteApi.fetchPreviewKeys(context, recipient)?.also {
            if (cache.size >= 128) cache.clear()
            cache[cacheKey] = now() to it
        } ?: return
        if (certificates.length() == 0) return
        val verified = MultiDeviceChatSyncManager.verifiedDeviceKeys(context, recipient) ?: return
        val timestamp = now()
        val allowed = buildMap {
            for (index in 0 until certificates.length()) {
                val entry = certificates.optJSONObject(index) ?: continue
                val device = entry.optString("deviceId")
                val certificate = entry.optString("certificate").split('|', limit = 3)
                if (certificate.size != 3 || !device.matches(devicePattern)) continue
                val expires = certificate[0].toLongOrNull() ?: continue
                if (expires - timestamp !in 1..CERT_LIFETIME + 300) continue
                val vk = verified.optString(device).takeIf { it.length == 64 } ?: continue
                val publicKey = runCatching { decoder.decode(certificate[1]) }.getOrNull() ?: continue
                val signature = runCatching { decoder.decode(certificate[2]) }.getOrNull() ?: continue
                if (publicKey.size == 1600 && signature.size == 64 && NativeCryptoBridge.verifyGroupDevice(
                    KeyGenerator.hexToBytes(vk), keyTranscript(recipient, device, expires, certificate[1]), signature
                )) put(device, publicKey)
            }
        }
        if (allowed.isEmpty() || vault.loadIdentity()?.publicId != sender) return
        val seed = MultiDeviceChatSyncManager.loadMyEd25519Seed(context) ?: return
        val bytes = excerpt.toByteArray()
        try {
            for (i in 0 until wraps.length()) {
                val item = wraps.optJSONObject(i) ?: continue
                val target = item.optString("targetDeviceId")
                val pk = allowed[target] ?: continue
                val binding = aad(sender, senderDevice, recipient, target, messageId, timestamp)
                val sealed = MultiDeviceWsCipher.sealForHybridTargets(bytes, binding, listOf(target to pk)) ?: continue
                val ct = sealed.ciphertextB64
                val wrap = sealed.wraps.single().wrappedCekB64
                val signature = NativeCryptoBridge.signGroupDevice(seed, signedPayload(binding, ct, wrap)) ?: continue
                val preview = "$senderDevice|$timestamp|$ct|$wrap|${encoder.encodeToString(signature)}"
                if (preview.length <= 4096) item.put("preview", preview)
            }
        } finally {
            bytes.fill(0)
            seed.fill(0)
        }
    }

    suspend fun latest(context: Context): String? {
        if (!FcmWakeSettings.lockedPreview(context) ||
            !ChatNotificationSettings.isCategoryEnabled(context, group = false)) return null
        val vault = KeystoreVault(context)
        val recipient = vault.loadIdentity()?.publicId ?: return null
        val device = vault.loadDeviceIdHex().lowercase()
        val allowed = policy(context, recipient).getStringSet("allowed", null).orEmpty()
        if (allowed.isEmpty()) return null
        val list = GroupRemoteApi.pullNotificationPreviews(context) ?: return null
        val (pk, sk) = vault.notificationPreviewKey(recipient, create = false) ?: return null
        return try {
            for (i in 0 until list.length()) {
                val row = list.optJSONObject(i) ?: continue
                val sender = row.optString("sender")
                val msg = row.optString("messageId")
                if (!sender.matches(accountPattern) || !msg.matches(messagePattern) || digest(sender) !in allowed) continue
                val payload = row.optString("payload")
                if (payload.length > 4096) continue
                val fields = payload.split('|', limit = 5)
                if (fields.size != 5 || !fields[0].matches(devicePattern)) continue
                val timestamp = fields[1].toLongOrNull() ?: continue
                if (now() - timestamp !in -120L..EXCERPT_LIFETIME) continue
                val keys = MultiDeviceChatSyncManager.verifiedDeviceKeys(context, sender) ?: continue
                val key = keys.optString(fields[0]).takeIf { it.length == 64 } ?: continue
                val binding = aad(sender, fields[0], recipient, device, msg, timestamp)
                val signature = runCatching { decoder.decode(fields[4]) }.getOrNull() ?: continue
                if (signature.size != 64 || !NativeCryptoBridge.verifyGroupDevice(
                    KeyGenerator.hexToBytes(key), signedPayload(binding, fields[2], fields[3]), signature
                )) continue
                val chatId = "dm_$sender"
                val global = ChatNotificationSettings.get(context)
                val settings = ChatNotificationSettings.get(context, chatId)
                if (ChatNotificationSettings.delivery(global.delivery, settings.delivery) == NotificationDelivery.OFF ||
                    ChatNotificationSettings.preview(global.preview, settings.preview) != NotificationPreview.FULL) continue
                val plain = MultiDeviceWsCipher.openWithHybridSecret(device, sk, pk, fields[3], fields[2], binding) ?: continue
                try {
                    if (plain.size <= 1024 && vault.loadIdentity()?.publicId == recipient &&
                        FcmWakeSettings.lockedPreview(context)) {
                        return plain.toString(Charsets.UTF_8).replace(Regex("[\\p{Cntrl}\\p{Cf}]+"), " ").take(240).ifBlank { null }
                    }
                } finally {
                    plain.fill(0)
                }
            }
            null
        } finally {
            sk.fill(0)
        }
    }
}
