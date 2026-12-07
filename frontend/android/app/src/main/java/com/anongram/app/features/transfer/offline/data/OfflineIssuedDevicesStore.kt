package com.anongram.app.features.transfer.offline.data

import android.content.Context
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.features.transfer.offline.domain.OfflineDeviceCert
import com.anongram.app.features.transfer.offline.domain.SessionHistoryEntry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class LocallyIssuedDevice(
    val deviceIdHex: String,
    val devicePkHex: String,
    val deviceName: String,
    val platform: String,
    val appVersion: String,
    val issuedAtSec: Long,
    val linkMethod: String,
    val canManageDevices: Boolean = false,
    val pendingRevoke: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("deviceIdHex", deviceIdHex)
        put("devicePkHex", devicePkHex)
        put("deviceName", deviceName)
        put("platform", platform)
        put("appVersion", appVersion)
        put("issuedAtSec", issuedAtSec)
        put("linkMethod", linkMethod)
        put("canManageDevices", canManageDevices)
        put("pendingRevoke", pendingRevoke)
    }

    companion object {
        fun fromJson(obj: JSONObject?): LocallyIssuedDevice? {
            obj ?: return null
            val id = obj.optString("deviceIdHex", "").trim()
            if (id.isBlank()) return null
            return LocallyIssuedDevice(
                deviceIdHex = id,
                devicePkHex = obj.optString("devicePkHex", ""),
                deviceName = obj.optString("deviceName", "Linked Device"),
                platform = obj.optString("platform", "android"),
                appVersion = obj.optString("appVersion", ""),
                issuedAtSec = obj.optLong("issuedAtSec", 0L),
                linkMethod = obj.optString("linkMethod", "wifi_direct"),
                canManageDevices = obj.optBoolean("canManageDevices", false),
                pendingRevoke = obj.optBoolean("pendingRevoke", false)
            )
        }
    }
}

/**
 * Локальное хранилище оффлайн-выданных устройств, очереди отложенного отзыва (`PendingRevocations`)
 * и «Истории сеансов» (`SessionHistoryEntry`), строго изолированное по активному аккаунту.
 */
object OfflineIssuedDevicesStore {
    private const val PREFS_BASE = "anongram_offline_devices_history"
    private const val KEY_ISSUED = "issued_devices_json"
    private const val KEY_PENDING_REVOKES = "pending_revokes_json"
    private const val KEY_HISTORY = "session_history_json"
    private const val KEY_DELETED_HISTORY_IDS = "deleted_history_device_ids_json"
    private const val KEY_PENDING_HISTORY_DELETES = "pending_history_deletes_json"

    private val _issuedDevices = MutableStateFlow<List<LocallyIssuedDevice>>(emptyList())
    val issuedDevices: StateFlow<List<LocallyIssuedDevice>> = _issuedDevices.asStateFlow()

    private val _sessionHistory = MutableStateFlow<List<SessionHistoryEntry>>(emptyList())
    val sessionHistory: StateFlow<List<SessionHistoryEntry>> = _sessionHistory.asStateFlow()

    private val _pendingRevocations = MutableStateFlow<Set<String>>(emptySet())
    val pendingRevocations: StateFlow<Set<String>> = _pendingRevocations.asStateFlow()

    private val _deletedHistoryDeviceIds = MutableStateFlow<Set<String>>(emptySet())
    val deletedHistoryDeviceIds: StateFlow<Set<String>> = _deletedHistoryDeviceIds.asStateFlow()

    private val _pendingHistoryDeletes = MutableStateFlow<Set<String>>(emptySet())
    val pendingHistoryDeletes: StateFlow<Set<String>> = _pendingHistoryDeletes.asStateFlow()

    @Volatile
    private var loadedScope: String = ""

    private fun prefs(context: Context, scope: String = AnonGramEncryptedDb.activeAccountScope) =
        context.applicationContext.getSharedPreferences(
            AnonGramEncryptedDb.scopedPrefsName(PREFS_BASE, scope),
            Context.MODE_PRIVATE
        )

    fun reloadForActiveAccount(context: Context) {
        val scope = AnonGramEncryptedDb.activeAccountScope
        synchronized(this) {
            val p = prefs(context, scope)
            _issuedDevices.value = parseIssued(p.getString(KEY_ISSUED, null))
            val deletedIds = parseStringSet(p.getString(KEY_DELETED_HISTORY_IDS, null))
                .map { it.lowercase() }.toSet()
            _deletedHistoryDeviceIds.value = deletedIds
            _pendingHistoryDeletes.value = parseStringSet(p.getString(KEY_PENDING_HISTORY_DELETES, null))
                .map { it.lowercase() }.toSet()
            _sessionHistory.value = parseHistory(p.getString(KEY_HISTORY, null))
                .filterNot { it.deviceIdHex.lowercase() in deletedIds }
            _pendingRevocations.value = parseStringSet(p.getString(KEY_PENDING_REVOKES, null))
            loadedScope = scope
        }
    }

    fun ensureLoaded(context: Context) {
        if (loadedScope != AnonGramEncryptedDb.activeAccountScope) {
            reloadForActiveAccount(context)
        }
    }

    fun recordOfflineIssuedDevice(
        context: Context,
        cert: OfflineDeviceCert,
        linkMethod: String
    ) {
        ensureLoaded(context)
        synchronized(this) {
            val item = LocallyIssuedDevice(
                deviceIdHex = cert.deviceIdHex.lowercase(),
                devicePkHex = cert.devicePkHex.lowercase(),
                deviceName = cert.deviceName,
                platform = cert.platform,
                appVersion = cert.appVersion,
                issuedAtSec = cert.issuedAtSec,
                linkMethod = linkMethod,
                canManageDevices = cert.canManageDevices,
                pendingRevoke = false
            )
            val updated = _issuedDevices.value.filterNot { it.deviceIdHex.equals(item.deviceIdHex, true) } + item
            _issuedDevices.value = updated
            saveIssuedLocked(context, updated)
        }
    }

    fun enqueueOfflineRevocation(
        context: Context,
        deviceIdHex: String,
        deviceName: String,
        platform: String,
        appVersion: String,
        startedAtSec: Long,
        linkMethod: String = "wifi_direct",
        addedByDeviceName: String = ""
    ) {
        ensureLoaded(context)
        val cleanId = deviceIdHex.trim().lowercase()
        if (cleanId.isBlank()) return
        val nowSec = System.currentTimeMillis() / 1000L
        synchronized(this) {
            val nextPending = _pendingRevocations.value + cleanId
            _pendingRevocations.value = nextPending
            saveStringSetLocked(context, KEY_PENDING_REVOKES, nextPending)

            val updatedIssued = _issuedDevices.value.filterNot { it.deviceIdHex.equals(cleanId, true) }
            _issuedDevices.value = updatedIssued
            saveIssuedLocked(context, updatedIssued)

            val entry = SessionHistoryEntry(
                id = "${cleanId}_${nowSec}",
                deviceIdHex = cleanId,
                deviceName = deviceName,
                platform = platform,
                appVersion = appVersion,
                startedAtSec = if (startedAtSec > 0L) startedAtSec else nowSec,
                endedAtSec = nowSec,
                pendingOfflineRevoke = true,
                linkMethod = linkMethod,
                addedByDeviceName = addedByDeviceName,
                revokeReason = "pending_offline_revoke"
            )
            val updatedHist = listOf(entry) + _sessionHistory.value.filterNot {
                it.deviceIdHex.equals(cleanId, true) && it.pendingOfflineRevoke
            }
            _sessionHistory.value = updatedHist.take(200)
            saveHistoryLocked(context, _sessionHistory.value)
        }
    }

    fun recordRevokedSession(
        context: Context,
        deviceIdHex: String,
        deviceName: String,
        platform: String,
        appVersion: String,
        startedAtSec: Long,
        endedAtSec: Long = System.currentTimeMillis() / 1000L,
        linkMethod: String = "qr",
        addedByDeviceName: String = "",
        revokeReason: String = "revoked_by_master"
    ) {
        ensureLoaded(context)
        val cleanId = deviceIdHex.trim().lowercase()
        if (cleanId.isBlank()) return
        synchronized(this) {
            val nextPending = _pendingRevocations.value - cleanId
            _pendingRevocations.value = nextPending
            saveStringSetLocked(context, KEY_PENDING_REVOKES, nextPending)

            val updatedIssued = _issuedDevices.value.filterNot { it.deviceIdHex.equals(cleanId, true) }
            _issuedDevices.value = updatedIssued
            saveIssuedLocked(context, updatedIssued)

            val entry = SessionHistoryEntry(
                id = "${cleanId}_${endedAtSec}",
                deviceIdHex = cleanId,
                deviceName = deviceName,
                platform = platform,
                appVersion = appVersion,
                startedAtSec = if (startedAtSec > 0L) startedAtSec else endedAtSec,
                endedAtSec = endedAtSec,
                pendingOfflineRevoke = false,
                linkMethod = linkMethod,
                addedByDeviceName = addedByDeviceName,
                revokeReason = revokeReason
            )
            val updatedHist = listOf(entry) + _sessionHistory.value.filterNot {
                it.deviceIdHex.equals(cleanId, true) && it.pendingOfflineRevoke
            }
            _sessionHistory.value = updatedHist.take(200)
            saveHistoryLocked(context, _sessionHistory.value)
        }
    }

    fun markOfflineRevocationConfirmed(context: Context, deviceIdHex: String) {
        ensureLoaded(context)
        val cleanId = deviceIdHex.trim().lowercase()
        synchronized(this) {
            val nextPending = _pendingRevocations.value - cleanId
            _pendingRevocations.value = nextPending
            saveStringSetLocked(context, KEY_PENDING_REVOKES, nextPending)

            val updatedHist = _sessionHistory.value.map { entry ->
                if (entry.deviceIdHex.equals(cleanId, true) && entry.pendingOfflineRevoke) {
                    entry.copy(
                        pendingOfflineRevoke = false,
                        endedAtSec = System.currentTimeMillis() / 1000L,
                        revokeReason = "revoked_by_master"
                    )
                } else entry
            }
            _sessionHistory.value = updatedHist
            saveHistoryLocked(context, updatedHist)
        }
    }

    fun isHistoryDeviceDeleted(deviceIdHex: String): Boolean {
        val clean = deviceIdHex.trim().lowercase()
        if (clean.isBlank()) return false
        return clean in _deletedHistoryDeviceIds.value
    }

    /**
     * Физически удаляет выбранные записи из «Истории сеансов» и сохраняет их `deviceIdHex`
     * в локальный tombstone-список, чтобы они никогда не восстанавливались после перезагрузки.
     * Возвращает множество `deviceIdHex` для физического удаления на сервере и других устройствах.
     */
    fun deleteHistoryEntries(context: Context, entryIds: Set<String>): Set<String> {
        if (entryIds.isEmpty()) return emptySet()
        ensureLoaded(context)
        return synchronized(this) {
            val removedDevIds = _sessionHistory.value
                .filter { it.id in entryIds }
                .map { it.deviceIdHex.trim().lowercase() }
                .filter { it.isNotBlank() }
                .toSet()
            val updated = _sessionHistory.value.filterNot {
                it.id in entryIds || it.deviceIdHex.trim().lowercase() in removedDevIds
            }
            _sessionHistory.value = updated
            saveHistoryLocked(context, updated)

            if (removedDevIds.isNotEmpty()) {
                val nextDeleted = _deletedHistoryDeviceIds.value + removedDevIds
                _deletedHistoryDeviceIds.value = nextDeleted
                saveStringSetLocked(context, KEY_DELETED_HISTORY_IDS, nextDeleted)
            }
            removedDevIds
        }
    }

    /**
     * Физически удаляет записи истории сеансов по списку `deviceIdHex`
     * (вызывается по WS-уведомлению `session_history_deleted` с Master на всех устройствах аккаунта).
     */
    fun deleteHistoryByDeviceIds(context: Context, deviceIds: Set<String>) {
        val clean = deviceIds.map { it.trim().lowercase() }.filter { it.isNotBlank() }.toSet()
        if (clean.isEmpty()) return
        ensureLoaded(context)
        synchronized(this) {
            val updated = _sessionHistory.value.filterNot { it.deviceIdHex.trim().lowercase() in clean }
            _sessionHistory.value = updated
            saveHistoryLocked(context, updated)

            val nextDeleted = _deletedHistoryDeviceIds.value + clean
            _deletedHistoryDeviceIds.value = nextDeleted
            saveStringSetLocked(context, KEY_DELETED_HISTORY_IDS, nextDeleted)
        }
    }

    fun enqueuePendingHistoryDeletes(context: Context, deviceIds: Set<String>) {
        val clean = deviceIds.map { it.trim().lowercase() }.filter { it.isNotBlank() }.toSet()
        if (clean.isEmpty()) return
        ensureLoaded(context)
        synchronized(this) {
            val next = _pendingHistoryDeletes.value + clean
            _pendingHistoryDeletes.value = next
            saveStringSetLocked(context, KEY_PENDING_HISTORY_DELETES, next)
        }
    }

    fun clearPendingHistoryDeletes(context: Context, deviceIds: Set<String>) {
        val clean = deviceIds.map { it.trim().lowercase() }.filter { it.isNotBlank() }.toSet()
        if (clean.isEmpty()) return
        ensureLoaded(context)
        synchronized(this) {
            val next = _pendingHistoryDeletes.value - clean
            _pendingHistoryDeletes.value = next
            saveStringSetLocked(context, KEY_PENDING_HISTORY_DELETES, next)
        }
    }

    /**
     * Синхронизирует локальную историю с актуальным списком отозванных устройств на сервере:
     * если Master физически удалил запись из БД сервера (пока это устройство было оффлайн),
     * она автоматически исчезнет и здесь.
     */
    fun reconcileWithServerRevoked(context: Context, serverRevokedDeviceIds: Set<String>) {
        ensureLoaded(context)
        val serverSet = serverRevokedDeviceIds.map { it.trim().lowercase() }.filter { it.isNotBlank() }.toSet()
        synchronized(this) {
            val current = _sessionHistory.value
            val updated = current.filter { entry ->
                entry.pendingOfflineRevoke || entry.deviceIdHex.trim().lowercase() in serverSet
            }
            if (updated.size != current.size) {
                _sessionHistory.value = updated
                saveHistoryLocked(context, updated)
            }
        }
    }

    private fun saveIssuedLocked(context: Context, list: List<LocallyIssuedDevice>) {
        val arr = JSONArray().apply { list.forEach { put(it.toJson()) } }
        prefs(context).edit().putString(KEY_ISSUED, arr.toString()).commit()
    }

    private fun saveHistoryLocked(context: Context, list: List<SessionHistoryEntry>) {
        val arr = JSONArray().apply { list.forEach { put(it.toJson()) } }
        prefs(context).edit().putString(KEY_HISTORY, arr.toString()).commit()
    }

    private fun saveStringSetLocked(context: Context, key: String, set: Set<String>) {
        val arr = JSONArray().apply { set.forEach { put(it) } }
        prefs(context).edit().putString(key, arr.toString()).commit()
    }

    private fun parseIssued(raw: String?): List<LocallyIssuedDevice> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    LocallyIssuedDevice.fromJson(arr.optJSONObject(i))?.let(::add)
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun parseHistory(raw: String?): List<SessionHistoryEntry> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    SessionHistoryEntry.fromJson(arr.optJSONObject(i))?.let(::add)
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun parseStringSet(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        return runCatching {
            val arr = JSONArray(raw)
            buildSet {
                for (i in 0 until arr.length()) {
                    arr.optString(i, "").trim().takeIf { it.isNotEmpty() }?.let(::add)
                }
            }
        }.getOrDefault(emptySet())
    }
}
