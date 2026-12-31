package com.anongram.app.features.transfer

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.auth.data.remote.ServerConfigStore
import com.anongram.app.features.auth.domain.model.DeviceRole
import com.anongram.app.features.auth.registration.data.PendingRegistrationSyncManager
import com.anongram.app.features.auth.registration.data.PendingSyncOutcome
import com.anongram.app.features.settings.dev.data.DevModeStore
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class DeliveredMessageNotice(
    val accountScope: String,
    val chatId: String,
    val messageId: String
)

object AnonBackgroundSyncScheduler {
    private const val UNIQUE_WORK_NAME = "anongram_background_sync_v1"
    private const val VAULT_SLOTS_PREFS = "anongram_vault_slots"

    private val callbackRegistered = AtomicBoolean(false)
    private val _deliveredFlow = MutableSharedFlow<DeliveredMessageNotice>(extraBufferCapacity = 64)
    val deliveredFlow: SharedFlow<DeliveredMessageNotice> = _deliveredFlow.asSharedFlow()

    internal fun emitDelivered(notice: DeliveredMessageNotice) {
        _deliveredFlow.tryEmit(notice)
    }

    fun ensureStarted(context: Context) {
        val appCtx = context.applicationContext
        if (callbackRegistered.compareAndSet(false, true)) {
            val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                runCatching {
                    cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                        override fun onAvailable(network: Network) {
                            MultiDeviceChatSyncManager.flushPendingOutboxNow(appCtx)
                            triggerIfAnythingPending(appCtx)
                        }

                        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                            val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                            if (hasInternet) {
                                MultiDeviceChatSyncManager.flushPendingOutboxNow(appCtx)
                                triggerIfAnythingPending(appCtx)
                            }
                        }
                    })
                }
            }
        }
        triggerIfAnythingPending(appCtx)
    }

    fun triggerIfAnythingPending(context: Context) {
        val appCtx = context.applicationContext
        if (PendingRegistrationSyncManager.isAnyPending(appCtx) ||
            PendingOutboxStore.listAll(appCtx).isNotEmpty()
        ) {
            enqueueImmediate(appCtx)
        }
    }

    fun enqueueImmediate(context: Context) {
        val appCtx = context.applicationContext
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val req = OneTimeWorkRequestBuilder<AnonBackgroundSyncWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15L, TimeUnit.SECONDS)
            .build()
        runCatching {
            WorkManager.getInstance(appCtx).enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                req
            )
        }
    }

    internal fun loadCredentialsForScope(
        context: Context,
        scope: String
    ): KeystoreVault.SnapshotCredentials? {
        val vault = KeystoreVault(context)
        val active = runCatching { vault.loadIdentity() }.getOrNull()
        if (active != null && AnonGramEncryptedDb.normalizeScope(active.publicId) == scope) {
            return KeystoreVault.SnapshotCredentials(
                identity = active,
                seedPhrase = vault.loadSeedPhrase(),
                deviceSeedHex = vault.loadDeviceSeedHex()
            )
        }
        val slotRaw = context.getSharedPreferences(VAULT_SLOTS_PREFS, Context.MODE_PRIVATE)
            .getString("slot_$scope", null) ?: return null
        val snap = runCatching { JSONObject(slotRaw) }.getOrNull() ?: return null
        return vault.parseSnapshotCredentials(snap)
    }
}

/**
 * Фоновый WorkManager-воркер AnonGram:
 * 1) Автоматически досинхронизирует все отложенные оффлайн-регистрации аккаунтов.
 * 2) Расшифровывает очередь ожидающих сообщений («часы») из Keystore-защищённого [PendingOutboxStore],
 *    получает актуальные устройства получателя/сиблингов, шифрует E2EE-конверты и ждёт серверного `ack`
 *    даже если приложение закрыто или основная БД заблокирована ПИН-кодом.
 */
class AnonBackgroundSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val appCtx = applicationContext
        DevModeStore.ensureInitialized(appCtx)
        if (!DevModeStore.isNetworkEnabled()) {
            return Result.retry()
        }

        val regOutcome = PendingRegistrationSyncManager.syncIfPending(appCtx)
        RelayMediaTransferManager.retryEligiblePendingDownloads(appCtx)
        var needsRetry = regOutcome is PendingSyncOutcome.DeferredOffline ||
            PendingRegistrationSyncManager.isAnyPending(appCtx)

        // Saved v2 needs an unlocked account database. It has its own per-device
        // revision receipts and must never be completed by this worker's server ACK.
        needsRetry = MultiDeviceChatSyncManager.syncSavedMessages(appCtx) || needsRetry
        MultiDeviceChatSyncManager.flushNotificationReadReceiptsFromWorker(appCtx)
        val queued = PendingOutboxStore.listAll(appCtx)
            .filterNot { it.messageId.startsWith(NotificationReadReceipts.ID_PREFIX) }
        if (queued.isNotEmpty()) {
            val byScope = queued.groupBy { it.accountScope }
            val wsUrl = ServerConfigStore.getWsUrl(appCtx)
            val activeVault = KeystoreVault(appCtx)
            val activePublicId = runCatching { activeVault.loadIdentity()?.publicId?.trim()?.lowercase() }.getOrNull()

            for ((scope, items) in byScope) {
                if (scope != AnonGramEncryptedDb.activeAccountScope || !AnonGramEncryptedDb.isUnlocked() ||
                    activePublicId != items.first().senderPublicId.lowercase() ||
                    PendingRegistrationSyncManager.isPending(appCtx, items.first().senderPublicId)) {
                    needsRetry = true
                    continue
                }
                val snapCreds = AnonBackgroundSyncScheduler.loadCredentialsForScope(appCtx, scope)
                if (snapCreds == null) {
                    needsRetry = true
                    continue
                }
                val senderPub = snapCreds.identity.publicId.trim().lowercase()
                val deviceId = snapCreds.identity.deviceIdHex.ifBlank {
                    KeyGenerator.deriveDeviceIdHex(snapCreds.identity.masterVkHex)
                }.lowercase()
                val wsCreds = RelayWsSyncClient.Credentials(
                    publicId = senderPub,
                    deviceId = deviceId,
                    isMaster = snapCreds.identity.deviceRole == DeviceRole.MASTER
                )

                val siblingTargets = fetchTargetsForAccount(appCtx, senderPub, excludeDeviceId = deviceId)
                val peerTargetsCache = mutableMapOf<String, List<Pair<String, ByteArray>>>()
                val envelopes = mutableListOf<Pair<String, JSONObject>>()
                val itemByTrackingId = mutableMapOf<String, PendingOutboxStore.PendingOutboxItem>()

                for (item in items) {
                    if (item.chatId == "0") {
                        // The SQLCipher source state is authoritative for legacy Saved queue entries.
                        PendingOutboxStore.removeAndMarkDelivered(appCtx,scope,"0",item.messageId,recordReceipt=false)
                        continue
                    }
                    val bodyObj = runCatching { JSONObject(item.baseBodyJson) }.getOrNull() ?: continue
                    if (bodyObj.optBoolean("_needsMediaUpload", false)) {
                        val prepared = MultiDeviceChatSyncManager.preparePendingOutboxBodyForSend(appCtx, bodyObj)
                        if (!prepared) {
                            PendingOutboxStore.markAttempt(
                                appCtx,
                                item.accountScope,
                                item.chatId,
                                item.messageId,
                                "media_upload_pending"
                            )
                            needsRetry = true
                            continue
                        }
                        PendingOutboxStore.enqueue(appCtx, item.copy(baseBodyJson = bodyObj.toString()))
                    }
                    val peerPid = item.peerPublicId?.trim()?.lowercase()?.takeIf { it.isNotBlank() }

                    var hasAnyDelivery = false
                    if (!siblingTargets.isNullOrEmpty()) {
                        val frame = MultiDeviceChatSyncManager.buildMultiEnvelopeFrame(
                            senderPub, "anongram/md-sync/v1", siblingTargets, bodyObj, context = appCtx, expectedSender = senderPub
                        )
                        if (frame != null) {
                            val tid = "${item.accountScope}|${item.chatId}|${item.messageId}|sib"
                            envelopes.add(tid to frame)
                            hasAnyDelivery = true
                        }
                    }

                    if (peerPid != null) {
                        val pTargets = peerTargetsCache.getOrPut(peerPid) {
                            fetchTargetsForAccount(appCtx, peerPid, excludeDeviceId = null).orEmpty()
                        }
                        if (pTargets.isEmpty()) {
                            PendingOutboxStore.markAttempt(
                                appCtx,
                                item.accountScope,
                                item.chatId,
                                item.messageId,
                                "peer_not_registered_or_offline"
                            )
                            needsRetry = true
                            continue
                        }
                        val frame = MultiDeviceChatSyncManager.buildMultiEnvelopeFrame(
                            peerPid, "anongram/p2p-sync/v1", pTargets, bodyObj, context = appCtx, expectedSender = senderPub
                        )
                        if (frame == null) {
                            PendingOutboxStore.markAttempt(
                                appCtx, item.accountScope, item.chatId, item.messageId, "verified_prekey_unavailable"
                            )
                            needsRetry = true
                            continue
                        }
                        val tid = "${item.accountScope}|${item.chatId}|${item.messageId}|peer"
                        envelopes.add(tid to frame)
                        itemByTrackingId[tid] = item
                    } else if (siblingTargets == null || (siblingTargets.isNotEmpty() && !hasAnyDelivery)) {
                        // An unavailable passport must not look like a successful local-only delivery.
                        needsRetry = true
                        continue
                    } else if (hasAnyDelivery) {
                        // Избранное / заметки без внешнего пира
                        val sibTid = "${item.accountScope}|${item.chatId}|${item.messageId}|sib"
                        itemByTrackingId[sibTid] = item
                    } else {
                        // Единственное устройство в «Избранном» — считать доставленным локально
                        PendingOutboxStore.removeAndMarkDelivered(
                            appCtx,
                            item.accountScope,
                            item.chatId,
                            item.messageId,
                            recordReceipt = true
                        )
                    }
                }

                if (envelopes.isNotEmpty()) {
                    val outcomes = RelayWsSyncClient.sendEnvelopesOneShot(
                        wsUrl = wsUrl,
                        creds = wsCreds,
                        challengeSigner = { creds, nonce -> signWithSnapshot(snapCreds, creds, nonce) },
                        envelopes = envelopes
                    )
                    for ((tid, res) in outcomes) {
                        val item = itemByTrackingId[tid] ?: continue
                        if (res.isSuccess) {
                            PendingOutboxStore.removeAndMarkDelivered(
                                appCtx,
                                item.accountScope,
                                item.chatId,
                                item.messageId,
                                recordReceipt = true
                            )
                            AnonBackgroundSyncScheduler.emitDelivered(
                                DeliveredMessageNotice(item.accountScope, item.chatId, item.messageId)
                            )
                        } else {
                            val err = res.exceptionOrNull()?.message ?: "delivery_failed"
                            if (err == "device_revoked" || err == "account_burned" || err == "account_not_found") {
                                PendingOutboxStore.removeAndMarkDelivered(
                                    appCtx,
                                    item.accountScope,
                                    item.chatId,
                                    item.messageId,
                                    recordReceipt = false
                                )
                            } else {
                                PendingOutboxStore.markAttempt(appCtx, item.accountScope, item.chatId, item.messageId, err)
                                needsRetry = true
                            }
                        }
                    }
                }
            }

            if (regOutcome is PendingSyncOutcome.Registered && activePublicId != null) {
                MultiDeviceChatSyncManager.triggerPostOfflineSyncIfStarted(appCtx)
            }
        }

        return if (needsRetry ||
            PendingRegistrationSyncManager.isAnyPending(appCtx) ||
            PendingOutboxStore.listAll(appCtx).isNotEmpty()
        ) {
            Result.retry()
        } else {
            Result.success()
        }
    }

    private suspend fun fetchTargetsForAccount(
        context: Context,
        publicId: String,
        excludeDeviceId: String?
    ): List<Pair<String, ByteArray>>? {
        val json = AuthRemoteApi.fetchAccountDevices(context, publicId).getOrNull() ?: return null
        val arr = json.optJSONArray("devices") ?: return null
        // Other accounts use only the routing ID. Our own copies use the device key itself.
        val signedKeys = if (excludeDeviceId == null) null else
            MultiDeviceChatSyncManager.verifiedDeviceKeys(context, publicId) ?: return null
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.optBoolean("revoked", false)) continue
                val devId = o.optString("deviceIdHex", o.optString("device_id", "")).trim().lowercase()
                if (devId.isBlank() || (excludeDeviceId != null && devId.equals(excludeDeviceId, ignoreCase = true))) {
                    continue
                }
                val pkHex = o.optString("devicePkHex", o.optString("ed25519VkHex", "")).trim()
                if (signedKeys != null && !signedKeys.optString(devId).equals(pkHex, true)) continue
                val pkBytes = runCatching { KeyGenerator.hexToBytes(pkHex) }.getOrNull()
                if (pkBytes != null && pkBytes.size == 32) {
                    add(devId to pkBytes)
                }
            }
        }
    }

    private fun signWithSnapshot(
        snapCreds: KeystoreVault.SnapshotCredentials,
        creds: RelayWsSyncClient.Credentials,
        nonce: String
    ): RelayWsSyncClient.AuthSignature? {
        val payload = KeyGenerator.buildAuthSigningMessage(
            action = "ws_auth",
            publicId = creds.publicId,
            nonce = nonce,
            extra = creds.deviceId
        )
        return if (creds.isMaster) {
            val phrase = snapCreds.seedPhrase ?: return null
            val hybrid = KeyGenerator.signHybridWithSeedPhrase(phrase, payload)
            RelayWsSyncClient.AuthSignature(hybrid.ed25519Hex, hybrid.mldsaBase64)
        } else {
            val seedHex = snapCreds.deviceSeedHex ?: return null
            val bytes = runCatching { KeyGenerator.hexToBytes(seedHex) }.getOrNull() ?: return null
            val edHex = KeyGenerator.bytesToHex(KeyGenerator.signEd25519(bytes, payload))
            RelayWsSyncClient.AuthSignature(edHex, "")
        }
    }
}
