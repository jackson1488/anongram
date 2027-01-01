package com.anongram.app.features.push.wake

import android.content.Context
import android.graphics.Bitmap
import com.anongram.app.features.push.messages.ChatNotificationImages
import java.io.ByteArrayOutputStream
import com.anongram.app.core.crypto.NativeCryptoBridge
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.chats.group.data.GroupRemoteApi
import com.anongram.app.features.chats.user_profile.data.BlockedUsersStore
import com.anongram.app.features.settings.security.data.PasscodeStore
import com.anongram.app.features.push.messages.ChatMessageNotifications
import com.anongram.app.features.settings.notifications.data.ChatNotificationSettings
import com.anongram.app.features.settings.notifications.data.NotificationDelivery
import com.anongram.app.features.settings.notifications.data.NotificationPreview
import com.anongram.app.features.transfer.MultiDeviceChatSyncManager
import com.anongram.app.features.transfer.MultiDeviceWsCipher
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/** Optional notification excerpts with their own keys and lifetime. Chat keys and history stay in their existing path. */
internal object LockedPreview {
    private const val CERT_LIFETIME = 7 * 86_400L
    private const val EXCERPT_LIFETIME = 900L
    private const val FAST_KEYS_LIFETIME = 900L
    private val accountPattern = Regex("[0-9a-f]{32,128}")
    private val devicePattern = Regex("[0-9a-f]{32}")
    private val messagePattern = Regex("[0-9a-f-]{36}")
    private val encoder = Base64.getEncoder()
    private val decoder = Base64.getDecoder()
    private val cache = ConcurrentHashMap<Pair<String, String>, Pair<Long, JSONArray>>()

    private val thumbnails = ConcurrentHashMap<String, String>()

    private fun thumbnail(spec: String?): String? {
        if (spec.isNullOrBlank()) return null
        val key = digest(spec)
        thumbnails[key]?.let { return it }
        val photo = ChatNotificationImages.profilePhoto(spec) ?: return null
        val size = maxOf(photo.width, photo.height)
        val output = if (size > 96) Bitmap.createScaledBitmap(
            photo, (96 * photo.width / size).coerceAtLeast(1), (96 * photo.height / size).coerceAtLeast(1), true
        ) else photo
        val buffer = ByteArrayOutputStream()
        if (!output.compress(Bitmap.CompressFormat.PNG, 100, buffer)) return null
        val encoded = "img|${encoder.encodeToString(buffer.toByteArray())}"
        if (thumbnails.size >= 64) thumbnails.clear()
        thumbnails[key] = encoded
        return encoded
    }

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
        val vault = KeystoreVault(context)
        val account = vault.loadIdentity()?.publicId ?: return
        val event = AnonGramEncryptedDb.scopeStateFlow.value
        if (event.scope != AnonGramEncryptedDb.normalizeScope(account)) return
        AnonGramEncryptedDb.withNotificationSession(event) {
            val store = policy(context, account)
            val snapshot = JSONObject()
            val suppressed = JSONObject()
            if (!ChatNotificationSettings.isEnabled(context)) suppressed.put("*", 0)
            ChatsDbDao.loadAllChatMeta().values.take(999).forEach { meta ->
                val group = meta.chatType == "group"
                val id = meta.chatId
                if (!group && (!id.startsWith("dm_") || !id.removePrefix("dm_").matches(accountPattern))) return@forEach
                val groupDetails = if (group) com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[id] else null
                val entry = JSONObject().put("mutedUntil", meta.mutedUntilMs ?: -1L)
                    .put("hidden", meta.isDeleted || groupDetails?.isMuted == true || groupDetails?.viewerBanned == true)
                if (!group && FcmWakeSettings.lockedPreview(context) &&
                    ChatMessageNotifications.preview(context, meta) != NotificationPreview.GENERIC) {
                    val hidesAvatar = com.anongram.app.features.chats.direct.PeerPresenceStore
                        .getPeerState(meta.fingerprint, meta.fingerprint).peerHidesAvatar
                    entry.put("name", meta.title.take(160))
                    if (!hidesAvatar) entry.put("avatar", thumbnail(meta.avatarUri))
                }
                snapshot.put(digest(id), entry)
                if (id.removePrefix("dm_").matches(accountPattern)) {
                    val prefs = ChatNotificationSettings.get(context, id)
                    val global = ChatNotificationSettings.get(context)
                    val mutedUntil = meta.mutedUntilMs ?: -1L
                    if (!ChatNotificationSettings.isCategoryEnabled(context, group) ||
                        ChatNotificationSettings.effectiveDelivery(global, prefs) == NotificationDelivery.OFF ||
                        entry.optBoolean("hidden")
                    ) suppressed.put(id, 0)
                    else if (mutedUntil == 0L) suppressed.put(id, 0)
                    else if (mutedUntil > System.currentTimeMillis()) suppressed.put(id, (mutedUntil - 1) / 1000 + 1)
                }
            }
            val wire = suppressed.toString()
            if (suppression(context, account) != wire) {
                runCatching { vault.sealNotificationProfile(wire) }.getOrNull()?.let {
                    store.edit().putString("sealedSuppression", it).apply()
                    FcmWakeSettings.scheduleRegistration(context, replace = true)
                }
            }
            runCatching { vault.sealNotificationProfile(snapshot.toString()) }.getOrNull()?.let {
                store.edit().putString("snapshot", it).apply()
            }
        }
    }

    fun suppression(context: Context, account: String): String =
        policy(context, account).getString("sealedSuppression", null)
            ?.let(KeystoreVault(context)::openNotificationProfile).orEmpty()

    private fun trustedKeysScope(context: Context, account: String) = context.getSharedPreferences(
        AnonGramEncryptedDb.scopedPrefsName("anongram_preview_signers", account), Context.MODE_PRIVATE
    )

    fun rememberVerifiedDevices(context: Context, peer: String, keys: JSONObject) {
        if (!FcmWakeSettings.lockedPreview(context) || !peer.matches(accountPattern)) return
        val vault = KeystoreVault(context)
        val account = vault.loadIdentity()?.publicId ?: return
        val event = AnonGramEncryptedDb.scopeStateFlow.value
        if (account == peer || event.scope != AnonGramEncryptedDb.normalizeScope(account)) return
        AnonGramEncryptedDb.withNotificationSession(event) {
            if (ChatsDbDao.loadAllChatMeta()["dm_$peer"] == null) return@withNotificationSession
            val devices = JSONObject()
            keys.keys().forEach { if (it.matches(devicePattern)) devices.put(it, keys.getString(it)) }
            val store = trustedKeysScope(context, account)
            val key = digest(peer)
            val record = JSONObject().put("saved", now()).put("devices", devices)
            val sealed = runCatching { vault.sealNotificationProfile(record.toString()) }.getOrNull()
                ?: return@withNotificationSession
            val edit = store.edit()
            if (!store.contains(key) && store.all.size >= 128) edit.clear()
            edit.putString(key, sealed).apply()
        }
    }

    fun showFast(context: Context, scope: String, payload: String) {
        if (AnonGramEncryptedDb.activeAccountScope != scope || !ChatNotificationSettings.isEnabled(context) ||
            !ChatNotificationSettings.isCategoryEnabled(context, group = false) || !FcmWakeSettings.lockedPreview(context)
        ) return
        val vault = KeystoreVault(context)
        val account = vault.loadIdentity()?.publicId ?: return
        if (AnonGramEncryptedDb.normalizeScope(account) != scope) return
        val device = vault.loadDeviceIdHex().lowercase()
        val (pk, sk) = vault.notificationPreviewKey(account, create = false) ?: return
        val opened = try {
            FcmPreviewEnvelope.open(payload, account, device, pk, sk)
        } finally {
            sk.fill(0)
        } ?: return
        val excerpt = opened.excerpt
        val keys = trustedKeysScope(context, account).getString(digest(excerpt.sender), null)
            ?.let(vault::openNotificationProfile)?.let { JSONObject(it) } ?: return
        if (now() - keys.optLong("saved") !in 0..FAST_KEYS_LIFETIME ||
            !opened.verify(account, device, keys.optJSONObject("devices")?.optString(excerpt.device).orEmpty())) return
        BlockedUsersStore.ensureInitialized(context)
        if (BlockedUsersStore.isBlocked(excerpt.sender)) return
        val chatId = "dm_${excerpt.sender}"
        val store = policy(context, account)
        val cached = store.getString("snapshot", null)?.let(vault::openNotificationProfile)
            ?.let { JSONObject(it).optJSONObject(digest(chatId)) } ?: return
        val muted = cached.optLong("mutedUntil", -1)
        if (cached.optBoolean("hidden") || muted == 0L || muted > System.currentTimeMillis()) return
        val global = ChatNotificationSettings.get(context)
        val chat = ChatNotificationSettings.get(context, chatId)
        val mode = ChatNotificationSettings.effectiveDelivery(global, chat)
        if (mode == NotificationDelivery.OFF ||
            ChatNotificationSettings.preview(global.preview, chat.preview) != NotificationPreview.FULL) return
        val name = cached.optString("name").ifBlank { return }
        val avatar = cached.optString("avatar").takeIf(String::isNotBlank)
        val replayKey = "fastPreviewSeen"
        val fingerprint = digest("${excerpt.sender}|${excerpt.message}")
        val seen = store.getStringSet(replayKey, emptySet()).orEmpty()
            .filterTo(linkedSetOf()) { now() - (it.substringBefore(':').toLongOrNull() ?: 0) in -120L..EXCERPT_LIFETIME }
        if (seen.any { it.substringAfter(':') == fingerprint }) return
        if (AnonGramEncryptedDb.activeAccountScope != scope || vault.loadIdentity()?.publicId != account ||
            !FcmWakeSettings.lockedPreview(context)) return

        if (!AnonGramEncryptedDb.isUnlocked() && !PasscodeStore.isPasscodeEnabled(context, scope)) {
            AnonGramEncryptedDb.ensureOpenWithoutPasscode(context) ?: return
        }
        val unlocked = AnonGramEncryptedDb.scopeStateFlow.value
        val posted = if (unlocked.unlocked) {
            AnonGramEncryptedDb.withNotificationSession(unlocked) {
                val meta = ChatsDbDao.loadAllChatMeta()[chatId] ?: return@withNotificationSession false
                val actualMode = ChatMessageNotifications.playMode(context, meta)
                if (actualMode == NotificationDelivery.OFF || MultiDeviceChatSyncManager.isUiForeground() ||
                    ChatMessageNotifications.preview(context, meta) != NotificationPreview.FULL ||
                    ChatsDbDao.hasMessageInChat(chatId, excerpt.message)) return@withNotificationSession false
                LockedWakeNotification.show(context, actualMode, name, avatar, excerpt.text, chatId = chatId, unlocked = true)
            } ?: false
        } else {
            LockedWakeNotification.show(context, mode, name, avatar, excerpt.text, chatId = chatId)
        }
        if (posted) {
            seen.add("${now()}:$fingerprint")
            store.edit().putStringSet(replayKey, seen.sortedDescending().take(256).toSet()).apply()
        }
    }

    fun clear(context: Context) {
        val vault = KeystoreVault(context)
        val account = vault.loadIdentity()?.publicId ?: return
        vault.clearNotificationPreviewKey(account)
        thumbnails.clear()
        trustedKeysScope(context, account).edit().clear().apply()
        policy(context, account).edit().remove("snapshot").remove("fastPreviewSeen").apply()
    }

    suspend fun showPending(context: Context, expectedScope: String): Boolean {
        if (!ChatNotificationSettings.isEnabled(context)) return true
        val vault = KeystoreVault(context)
        val account = vault.loadIdentity()?.publicId ?: return true
        val store = policy(context, account)
        val pending = GroupRemoteApi.pullNotificationPreviews(context) ?: return false
        val rows = pending.optJSONArray("pending") ?: return true
        val snapshot = store.getString("snapshot", null)?.let(vault::openNotificationProfile)
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
        val global = ChatNotificationSettings.get(context)
        val last = store.getLong("shownSequence", 0)
        for (index in 0 until rows.length()) {
            val row = rows.optJSONObject(index) ?: continue
            val sequence = row.optLong("sequence")
            if (sequence <= last) break
            val sender = row.optString("sender")
            val group = row.optString("group")
            if (!sender.matches(accountPattern) || !ChatNotificationSettings.isCategoryEnabled(context, group.isNotEmpty()) ||
                (group.isEmpty() && BlockedUsersStore.isBlocked(sender))) continue
            val chatId = group.ifEmpty { "dm_$sender" }
            val cached = snapshot?.optJSONObject(digest(chatId))
            val mutedUntil = cached?.optLong("mutedUntil", -1L) ?: -1L
            if (cached?.optBoolean("hidden") == true || mutedUntil == 0L || mutedUntil > System.currentTimeMillis()) continue
            val settings = ChatNotificationSettings.get(context, chatId)
            val mode = ChatNotificationSettings.effectiveDelivery(global, settings)
            if (mode == NotificationDelivery.OFF) continue
            val rich = group.isEmpty() && cached != null && FcmWakeSettings.lockedPreview(context) &&
                ChatNotificationSettings.preview(global.preview, settings.preview) != NotificationPreview.GENERIC
            if (AnonGramEncryptedDb.activeAccountScope != expectedScope || AnonGramEncryptedDb.isUnlocked() ||
                vault.loadIdentity()?.publicId != account) return true
            val name = if (rich) cached?.optString("name")?.takeIf(String::isNotBlank) else null
            val avatar = if (name != null) cached?.optString("avatar")?.takeIf(String::isNotBlank) else null
            val fingerprint = digest("$sender|${row.optString("messageId")}")
            val shownFast = store.getStringSet("fastPreviewSeen", emptySet()).orEmpty()
                .any { it.substringAfter(':') == fingerprint }
            if (!shownFast && !LockedWakeNotification.show(context, mode, name, avatar, chatId = chatId)) return true
            store.edit().putLong("shownSequence", sequence).apply()
            if (shownFast) return true
            if (rich && ChatNotificationSettings.preview(global.preview, settings.preview) == NotificationPreview.FULL) {
                val excerpt = latest(context, pending.optJSONArray("previews"), sender, row.optString("messageId"))
                if (excerpt != null && AnonGramEncryptedDb.activeAccountScope == expectedScope &&
                    !AnonGramEncryptedDb.isUnlocked() && vault.loadIdentity()?.publicId == account &&
                    FcmWakeSettings.lockedPreview(context)) {
                    val currentGlobal = ChatNotificationSettings.get(context)
                    val currentChat = ChatNotificationSettings.get(context, chatId)
                    val currentMode = ChatNotificationSettings.effectiveDelivery(currentGlobal, currentChat)
                    if (currentMode != NotificationDelivery.OFF &&
                        ChatNotificationSettings.preview(currentGlobal.preview, currentChat.preview) == NotificationPreview.FULL) {
                        LockedWakeNotification.show(context, currentMode, name, avatar, excerpt, chatId = chatId, enrich = true)
                    }
                }
            }
            return true
        }
        return true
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
                )) put(device, publicKey to (entry.optInt("previewFormat") == 2))
            }
        }
        if (allowed.isEmpty() || vault.loadIdentity()?.publicId != sender) return
        val seed = MultiDeviceChatSyncManager.loadMyEd25519Seed(context) ?: return
        val bytes = excerpt.toByteArray()
        try {
            for (i in 0 until wraps.length()) {
                val item = wraps.optJSONObject(i) ?: continue
                val target = item.optString("targetDeviceId")
                val (pk, fast) = allowed[target] ?: continue
                if (fast) {
                    val preview = FcmPreviewEnvelope.seal(
                        FcmPreviewEnvelope.Excerpt(sender, senderDevice, messageId, timestamp, excerpt),
                        recipient, target, pk, seed
                    )
                    if (preview != null) {
                        item.put("preview", preview)
                        continue
                    }
                }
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

    private suspend fun latest(context: Context, list: JSONArray?, peer: String, messageId: String): String? {
        if (!FcmWakeSettings.lockedPreview(context) ||
            !ChatNotificationSettings.isCategoryEnabled(context, group = false)) return null
        val vault = KeystoreVault(context)
        val recipient = vault.loadIdentity()?.publicId ?: return null
        val device = vault.loadDeviceIdHex().lowercase()
        if (list == null) return null
        val (pk, sk) = vault.notificationPreviewKey(recipient, create = false) ?: return null
        return try {
            for (i in 0 until list.length()) {
                val row = list.optJSONObject(i) ?: continue
                val sender = row.optString("sender")
                val msg = row.optString("messageId")
                if (sender != peer || msg != messageId || !msg.matches(messagePattern)) continue
                val payload = row.optString("payload")
                if (payload.length > 4096) continue
                if (payload.startsWith("v2|")) {
                    val opened = FcmPreviewEnvelope.open(payload, recipient, device, pk, sk) ?: continue
                    if (opened.excerpt.sender != sender || opened.excerpt.message != msg) continue
                    val keys = MultiDeviceChatSyncManager.verifiedDeviceKeys(context, sender) ?: continue
                    if (opened.verify(recipient, device, keys.optString(opened.excerpt.device))) return opened.excerpt.text
                    continue
                }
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
                if (ChatNotificationSettings.effectiveDelivery(global, settings) == NotificationDelivery.OFF ||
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
