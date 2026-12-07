package com.anongram.app.features.settings.devices.remote.data

import android.content.Context
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.transfer.DeviceLinkCoordinator
import com.anongram.app.features.settings.devices.remote.domain.DeviceRemotePolicy
import com.anongram.app.features.transfer.MultiDeviceChatSyncManager
import com.anongram.app.features.transfer.offline.crypto.OfflineCertSigner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Оффлайн-очередь изменений политик устройств на Master-устройстве.
 *
 * Если Master меняет права связанного устройства без интернета:
 * 1) Последнее состояние сохраняется локально в [PendingDevicePolicyQueue] (last-write-wins).
 * 2) UI сразу отображает новое состояние + статус «Ожидает сети для синхронизации».
 * 3) При восстановлении интернета / WebSocket-подключения [flushIfNeeded] автоматически
 *    отправляет все отложенные политики на сервер, а сервер пушит их целевым устройствам.
 */
object PendingDevicePolicyQueue {
    private const val PREFS = "anongram_pending_device_policy_queue_v1"
    private const val KEY_QUEUE = "queue_map_json"

    private val flushMutex = Mutex()
    private val _pendingDeviceIds = MutableStateFlow<Set<String>>(emptySet())
    val pendingDeviceIds: StateFlow<Set<String>> = _pendingDeviceIds.asStateFlow()

    data class PendingPolicyEntry(
        val publicId: String,
        val targetDeviceIdHex: String,
        val targetDevicePkHex: String,
        val policy: DeviceRemotePolicy
    )

    private fun entryKey(publicId: String, targetDeviceIdHex: String): String =
        "${publicId.trim().lowercase()}:${targetDeviceIdHex.trim().lowercase()}"

    fun reloadForActiveAccount(context: Context) {
        val appCtx = context.applicationContext
        val activePub = KeystoreVault(appCtx).loadIdentity()?.publicId?.trim()?.lowercase().orEmpty()
        val all = readAll(appCtx)
        _pendingDeviceIds.value = all.values
            .filter { activePub.isBlank() || it.publicId.equals(activePub, ignoreCase = true) }
            .map { it.targetDeviceIdHex.lowercase() }
            .toSet()
    }

    fun getPendingPolicy(
        context: Context,
        publicId: String,
        targetDeviceIdHex: String
    ): DeviceRemotePolicy? {
        val key = entryKey(publicId, targetDeviceIdHex)
        return readAll(context.applicationContext)[key]?.policy
    }

    fun enqueue(
        context: Context,
        publicId: String,
        targetDeviceIdHex: String,
        targetDevicePkHex: String,
        policy: DeviceRemotePolicy
    ) {
        val appCtx = context.applicationContext
        val pub = publicId.trim().lowercase()
        val dev = targetDeviceIdHex.trim().lowercase()
        if (pub.isBlank() || dev.isBlank()) return
        val all = readAll(appCtx).toMutableMap()
        all[entryKey(pub, dev)] = PendingPolicyEntry(
            publicId = pub,
            targetDeviceIdHex = dev,
            targetDevicePkHex = targetDevicePkHex.trim().lowercase(),
            policy = policy
        )
        writeAll(appCtx, all)
        reloadForActiveAccount(appCtx)
    }

    fun remove(context: Context, publicId: String, targetDeviceIdHex: String) {
        val appCtx = context.applicationContext
        val key = entryKey(publicId, targetDeviceIdHex)
        val all = readAll(appCtx).toMutableMap()
        if (all.remove(key) != null) {
            writeAll(appCtx, all)
            reloadForActiveAccount(appCtx)
        }
    }

    suspend fun flushIfNeeded(context: Context): Int = withContext(Dispatchers.IO) {
        flushMutex.withLock {
            val appCtx = context.applicationContext
            val vault = KeystoreVault(appCtx)
            if (!vault.isMasterDevice()) return@withLock 0
            val identity = vault.loadIdentity() ?: return@withLock 0
            val masterSeed = vault.loadSeedPhrase() ?: return@withLock 0
            val activePub = identity.publicId.trim().lowercase()

            val all = readAll(appCtx).toMutableMap()
            val toFlush = all.values.filter { it.publicId.equals(activePub, ignoreCase = true) }
            if (toFlush.isEmpty()) {
                reloadForActiveAccount(appCtx)
                return@withLock 0
            }

            var syncedCount = 0
            for (entry in toFlush) {
                val res = DeviceLinkCoordinator.updateDeviceRemotePolicy(
                    context = appCtx,
                    deviceIdHex = entry.targetDeviceIdHex,
                    policy = entry.policy,
                    targetDevicePkHex = entry.targetDevicePkHex,
                    enqueueOnNetworkError = false
                )
                if (res.isSuccess) {
                    all.remove(entryKey(entry.publicId, entry.targetDeviceIdHex))
                    syncedCount++
                    // Обновляем / очищаем DelegationCert для целевого устройства
                    val certJson = if (entry.policy.canManageDevices && entry.targetDevicePkHex.isNotBlank()) {
                        runCatching {
                            OfflineCertSigner.signDelegationCert(
                                seedPhrase = masterSeed,
                                publicId = identity.publicId,
                                targetDeviceIdHex = entry.targetDeviceIdHex,
                                targetDevicePkHex = entry.targetDevicePkHex
                            ).toJson().toString()
                        }.getOrNull()
                    } else null
                    runCatching {
                        MultiDeviceChatSyncManager.sendDeviceDelegationUpdate(
                            appCtx,
                            entry.targetDeviceIdHex,
                            certJson
                        )
                    }
                }
            }
            if (syncedCount > 0) {
                writeAll(appCtx, all)
            }
            reloadForActiveAccount(appCtx)
            syncedCount
        }
    }

    private fun readAll(context: Context): Map<String, PendingPolicyEntry> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_QUEUE, null)
            ?.trim()
            .orEmpty()
        if (raw.isEmpty()) return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            val map = LinkedHashMap<String, PendingPolicyEntry>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val item = root.optJSONObject(k) ?: continue
                val pub = item.optString("publicId", "")
                val dev = item.optString("targetDeviceIdHex", "")
                val pk = item.optString("targetDevicePkHex", "")
                val pol = DeviceRemotePolicy.fromJson(item.optJSONObject("policy"))
                if (pub.isNotBlank() && dev.isNotBlank()) {
                    map[k] = PendingPolicyEntry(pub, dev, pk, pol)
                }
            }
            map
        }.getOrDefault(emptyMap())
    }

    private fun writeAll(context: Context, entries: Map<String, PendingPolicyEntry>) {
        val root = JSONObject()
        entries.forEach { (k, v) ->
            root.put(k, JSONObject().apply {
                put("publicId", v.publicId)
                put("targetDeviceIdHex", v.targetDeviceIdHex)
                put("targetDevicePkHex", v.targetDevicePkHex)
                put("policy", v.policy.toJson())
            })
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_QUEUE, root.toString())
            .apply()
    }
}
