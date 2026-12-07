package com.anongram.app.features.settings.devices.remote.data

import android.content.Context
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.settings.devices.remote.domain.DeviceRemotePolicy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * Реактивное локальное хранилище эффективных прав ТЕКУЩЕГО устройства.
 *
 * - На Master-устройстве всегда возвращает [DeviceRemotePolicy.ALL_ALLOWED].
 * - На связанном (non-master) устройстве обновляется мгновенно при получении
 *   WS-фрейма `device_permissions_updated`, `auth_ack.policy` или ответа `GET /devices`.
 * - Все UI-экраны (чаты, контакты, профиль, конфиденциальность, звонки) подписаны на [state]
 *   и физически скрывают/возвращают кнопки без перезапуска приложения.
 */
object LocalDevicePermissionsStore {
    private const val PREFS = "anongram_local_device_perms_v1"

    private val _state = MutableStateFlow(DeviceRemotePolicy.ALL_ALLOWED)
    val state: StateFlow<DeviceRemotePolicy> = _state.asStateFlow()

    @Volatile
    private var activeScopeKey: String = ""

    fun refreshForActiveAccount(context: Context) {
        val appCtx = context.applicationContext
        val vault = KeystoreVault(appCtx)
        val identity = vault.loadIdentity()
        if (identity == null || vault.isMasterDevice()) {
            activeScopeKey = identity?.publicId?.lowercase().orEmpty()
            _state.value = DeviceRemotePolicy.ALL_ALLOWED
            return
        }
        val scope = identity.publicId.trim().lowercase()
        activeScopeKey = scope
        val prefs = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString("policy_$scope", null)
        val loaded = DeviceRemotePolicy.fromJsonString(raw)
        _state.value = loaded
    }

    fun applyRemotePolicyJson(context: Context, publicId: String, policyObj: JSONObject?) {
        if (policyObj == null) return
        applyRemotePolicy(context, publicId, DeviceRemotePolicy.fromJson(policyObj))
    }

    fun applyRemotePolicy(context: Context, publicId: String, policy: DeviceRemotePolicy) {
        val appCtx = context.applicationContext
        val vault = KeystoreVault(appCtx)
        if (vault.isMasterDevice()) {
            _state.value = DeviceRemotePolicy.ALL_ALLOWED
            return
        }
        val scope = publicId.trim().lowercase().ifBlank {
            vault.loadIdentity()?.publicId?.trim()?.lowercase().orEmpty()
        }
        if (scope.isBlank()) return

        val prefs = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val existing = DeviceRemotePolicy.fromJsonString(prefs.getString("policy_$scope", null))
        if (policy.policyVersion > 0L && existing.policyVersion > 0L && policy.policyVersion < existing.policyVersion) {
            return
        }

        prefs.edit().putString("policy_$scope", policy.toJsonString()).apply()

        // Если Master отобрал право подключения новых устройств — мгновенно стираем DelegationCert
        if (!policy.canManageDevices) {
            runCatching { vault.clearDelegationCert() }
        }

        val currentActivePublicId = vault.loadIdentity()?.publicId?.trim()?.lowercase().orEmpty()
        if (currentActivePublicId.isBlank() || currentActivePublicId == scope || activeScopeKey == scope) {
            activeScopeKey = scope
            _state.value = policy
        }
    }

    fun clearForScope(context: Context, publicId: String) {
        val scope = publicId.trim().lowercase()
        if (scope.isBlank()) return
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove("policy_$scope")
            .apply()
        if (activeScopeKey == scope) {
            _state.value = DeviceRemotePolicy.ALL_ALLOWED
        }
    }

    fun current(): DeviceRemotePolicy = _state.value
}
