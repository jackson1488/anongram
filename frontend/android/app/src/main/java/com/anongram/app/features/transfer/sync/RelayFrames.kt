package com.anongram.app.features.transfer.sync

import android.content.Context
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.chats.group.crypto.GroupKeyReceipts
import com.anongram.app.features.chats.group.data.DbGroupRepository
import com.anongram.app.features.profile.avatar.ProfileAvatarStore
import com.anongram.app.features.profile.data.ProfileMetaStore
import com.anongram.app.features.transfer.DeviceRatchets
import com.anongram.app.features.transfer.MultiDeviceWsCipher
import com.anongram.app.features.transfer.NotificationReadReceipts
import com.anongram.app.features.transfer.RelayWsSyncClient
import java.nio.charset.StandardCharsets
import org.json.JSONArray
import org.json.JSONObject

internal const val DEVICE_ENVELOPE_SHIELD_LEVEL = "dr_v1"

/** Builds outbound envelopes and transports them over the relay. */
internal class RelayFrames(
    private val directory: DeviceDirectory,
    private val currentClient: () -> RelayWsSyncClient?,
    private val currentContext: () -> Context?,
    private val groupDeadlines: GroupSendDeadlines,
    private val onHttpSuccess: () -> Unit
) {
    internal suspend fun buildMultiEnvelopeFrame(
        recipientPublicId: String,
        aadPrefix: String,
        targets: List<Pair<String, ByteArray>>,
        body: JSONObject,
        plainBytes: ByteArray? = null,
        context: Context? = currentContext(),
        expectedSender: String? = null
    ): JSONObject? {
        if (targets.isEmpty()) return null
        val cleanRecipient = recipientPublicId.trim().lowercase()
        val aad = "$aadPrefix|$cleanRecipient".toByteArray(StandardCharsets.UTF_8)
        val plain = plainBytes ?: body.toString().toByteArray(StandardCharsets.UTF_8)
        val app = context ?: return null
        val sealed = sealDeviceFrame(app, cleanRecipient, plain, aad, targets, expectedSender)
            ?: return null
        val envelopeId = java.util.UUID.randomUUID().toString()
        return JSONObject().apply {
            put("type", "multi_envelope")
            put("clientMsgId", envelopeId)
            put("recipientId", cleanRecipient)
            put("shieldLevel", DEVICE_ENVELOPE_SHIELD_LEVEL)
            put("ciphertextB64", sealed.ciphertextB64)
            put("wraps", JSONArray().apply {
                sealed.wraps.forEach { w ->
                    put(JSONObject().apply {
                        put("targetDeviceId", w.targetDeviceId)
                        put("wrappedCekB64", w.wrappedCekB64)
                    })
                }
            })
            val kind = body.optString("kind", "")
            val bodyChatId = body.optString("chatId", "")
            if (bodyChatId.isNotBlank() && !(bodyChatId == "0" && aadPrefix == "anongram/md-sync/v1")) {
                when (kind) {
                    "chat_msg_upsert" -> {
                        val msgId = body.optJSONObject("msg")?.optString("id", "").orEmpty()
                        if (msgId.isNotBlank()) {
                            put("clientMsgTag", sha256Tag("msg|$bodyChatId|$msgId"))
                        }
                        put("chatTag", sha256Tag("chat|$bodyChatId"))
                        if (msgId.isNotBlank() && aadPrefix == "anongram/p2p-sync/v1" && bodyChatId.startsWith("dm_")) {
                            val message = body.optJSONObject("msg")
                            val payload = message?.optString("payloadRaw")?.let { raw -> runCatching { JSONObject(raw) }.getOrNull() }
                            if (message != null && payload != null && !payload.optBoolean("isSystemEvent") &&
                                !payload.has("attachment") && !message.optBoolean("isEdited")) {
                                kotlinx.coroutines.withTimeoutOrNull(2500) {
                                    try {
                                        com.anongram.app.features.push.wake.LockedPreview.attach(
                                            app, cleanRecipient, envelopeId, message.optString("text"), getJSONArray("wraps")
                                        )
                                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                        throw cancelled
                                    } catch (_: Exception) {
                                        // Preview availability must not prevent delivery of the original message.
                                    }
                                }
                            }
                        }
                    }
                    "chat_msg_delete_everyone" -> {
                        val msgId = body.optString("messageId", "")
                        if (msgId.isNotBlank()) {
                            put("retractMsgTag", sha256Tag("msg|$bodyChatId|$msgId"))
                        }
                    }
                    "chat_clear_everyone", "chat_delete_everyone" -> {
                        put("retractChatTag", sha256Tag("chat|$bodyChatId"))
                        val beforeMs = body.optLong("beforeEpochMs", System.currentTimeMillis())
                        put("retractBeforeTs", (beforeMs / 1000L) + 1L)
                    }
                }
            }
        }
    }

    fun sha256Tag(input: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    suspend fun sealDeviceFrame(
        ctx: Context, peer: String, plain: ByteArray, aad: ByteArray,
        targets: List<Pair<String,ByteArray>>, expectedSender: String? = null
    ): MultiDeviceWsCipher.SealedEnvelope? {
        val me = directory.loadCredentials(ctx) ?: return null
        if (expectedSender != null && me.publicId != expectedSender) return null
        val keys = directory.verifiedDeviceKeys(ctx,peer) ?: return null
        val verified = targets.filter { (id, vk) ->
            id.matches(Regex("[0-9a-f]{32}")) && keys.optString(id).equals(KeyGenerator.bytesToHex(vk),true)
        }
        if (verified.isEmpty() || directory.loadCredentials(ctx) != me) return null
        val seed = directory.loadMyEd25519Seed(ctx) ?: return null
        return try {
            DeviceRatchets.seal(me,seed,peer,plain,aad,verified) { id, vk ->
                if (keys.optString("_master").equals(KeyGenerator.bytesToHex(vk),true))
                    directory.fetchHybridPrekeyBytes(ctx,peer)
                else directory.fetchHybridPrekeyBytes(ctx,peer,id,vk)
            }
        } finally { seed.fill(0) }
    }

    suspend fun sendEnvelopeHttpFallback(
        context: Context,
        creds: RelayWsSyncClient.Credentials,
        envelopeFrame: JSONObject,
        requireAllTargets: Boolean = false
    ): Boolean {
        val nonce = AuthRemoteApi.fetchChallenge(context, creds.publicId, "relay_send").getOrNull() ?: return false
        val vault = KeystoreVault(context)
        val deviceIdHex = if (creds.isMaster && envelopeFrame.optString("type") != "group_envelope") ""
            else creds.deviceId.lowercase()
        val actorTag = if (deviceIdHex.isBlank()) "master" else deviceIdHex
        val payload = KeyGenerator.buildAuthSigningMessage(
            action = "relay_send",
            publicId = creds.publicId,
            nonce = nonce,
            extra = actorTag
        )
        var edHex = ""
        var mlB64 = ""
        if (creds.isMaster) {
            val phrase = vault.loadSeedPhrase() ?: return false
            val hybrid = KeyGenerator.signHybridWithSeedPhrase(phrase, payload)
            edHex = hybrid.ed25519Hex
            mlB64 = hybrid.mldsaBase64
        } else {
            val seedHex = vault.loadDeviceSeedHex() ?: return false
            val bytes = runCatching { KeyGenerator.hexToBytes(seedHex) }.getOrNull() ?: return false
            edHex = KeyGenerator.bytesToHex(KeyGenerator.signEd25519(bytes, payload))
        }
        val result = AuthRemoteApi.sendRelayEnvelopeHttp(
            context = context,
            publicId = creds.publicId,
            deviceIdHex = deviceIdHex,
            envelope = envelopeFrame,
            nonce = nonce,
            ed25519Hex = edHex,
            mldsaBase64 = mlB64
        )
        val sent = result.getOrNull()?.let { response ->
            !requireAllTargets || NotificationReadReceipts.relayAccepted(
                response, envelopeFrame.optJSONArray("wraps")?.length() ?: 0
            )
        } == true
        if (envelopeFrame.optString("type") == "group_envelope") {
            val groupId = envelopeFrame.optString("groupId")
            val error = result.exceptionOrNull() as? com.anongram.app.features.auth.data.remote.HttpApiException
            if (error?.message == "group_slow_mode") {
                groupDeadlines.updateGroupSendDeadline(creds.publicId, groupId, error.retryAfterSeconds)
            } else if (error?.message == "stale_group_epoch") {
                com.anongram.app.features.chats.group.data.DbGroupRepository.syncFromServer(context)
            } else if ((result.getOrNull()?.optInt("queuedCount") ?: 0) > 0) {
                if (envelopeFrame.optString("shieldLevel") != "pq_v2_group_control") {
                    groupDeadlines.updateGroupSendDeadline(creds.publicId, groupId)
                } else {
                    val snapshot = com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[groupId]
                    if (snapshot != null && snapshot.deliveryDevices != "LEGACY") {
                        GroupKeyReceipts.relayAccepted(groupId, snapshot.epoch, "${creds.publicId}/${creds.deviceId}", envelopeFrame.optString("clientMsgId"))
                    }
                }
            }
        }
        if (sent) {
            onHttpSuccess()
        }
        return sent
    }

    suspend fun sealAndSend(
        recipientPublicId: String,
        aadPrefix: String,
        targets: List<Pair<String, ByteArray>>,
        body: JSONObject,
        trackingId: String? = null
    ) {
        val plain = body.toString().toByteArray(StandardCharsets.UTF_8)
        val frame = buildMultiEnvelopeFrame(
            recipientPublicId = recipientPublicId,
            aadPrefix = aadPrefix,
            targets = targets,
            body = body,
            plainBytes = plain
        ) ?: return
        currentContext()?.let { ctx ->
            com.anongram.app.features.settings.data_storage.data.NetworkTrafficTracker.recordSent(
                ctx,
                com.anongram.app.features.settings.data_storage.data.TrafficCategory.MESSAGES,
                plain.size.toLong()
            )
        }
        currentClient()?.enqueueJson(frame, trackingId = trackingId)
    }

    fun buildSenderMetaJson(ctx: Context, creds: RelayWsSyncClient.Credentials): JSONObject {
        val senderProfile = ProfileMetaStore.profileFlow.value
        val senderIdentity = runCatching { KeystoreVault(ctx).loadIdentity() }.getOrNull()
        val senderName = senderProfile?.displayName?.takeIf { it.isNotBlank() && !it.equals("null", true) }
            ?: senderIdentity?.nickname?.takeIf { it.isNotBlank() && !it.equals("null", true) }
            ?: senderIdentity?.handle?.removePrefix("@")?.takeIf { it.isNotBlank() }
            ?: "Anon ${creds.publicId.take(6).uppercase()}"
        val senderHandle = senderIdentity?.handle?.takeIf { it.isNotBlank() && !it.equals("null", true) }
            ?: senderProfile?.username?.takeIf { it.isNotBlank() && !it.equals("null", true) }
        val hideMyAvatar = com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.shouldStripFromServerPassport(
            com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.PROFILE_PHOTOS
        )
        val senderAvatarSpec = if (!hideMyAvatar) {
            ProfileAvatarStore.encodeContactAvatarSpec(ProfileAvatarStore.avatar.value, ctx)?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        return JSONObject().apply {
            put("publicId", creds.publicId)
            put("name", senderName)
            if (!senderHandle.isNullOrBlank()) put("handle", senderHandle)
            if (!senderAvatarSpec.isNullOrBlank()) put("avatarSpec", senderAvatarSpec)
        }
    }
}
