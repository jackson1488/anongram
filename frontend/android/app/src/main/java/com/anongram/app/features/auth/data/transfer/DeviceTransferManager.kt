package com.anongram.app.features.auth.data.transfer

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.core.db.schema.chats.PersistedChatMeta
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.crypto.NativeAuthBridgeAdapter
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.auth.domain.model.DeviceRole
import com.anongram.app.features.auth.domain.model.SeedLanguage
import com.anongram.app.features.auth.domain.model.SeedPhrase
import com.anongram.app.features.auth.domain.model.UserIdentity
import com.anongram.app.features.auth.domain.repository.LinkedDeviceBundle
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.MessageDirection
import com.anongram.app.features.chats.messages.domain.MessageStatus
import com.anongram.app.features.profile.data.ProfileMetaStore
import com.anongram.app.features.transfer.StreamedTransferManager
import com.anongram.app.features.transfer.TransferArchiveSerializer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Координатор безопасного QR-переноса и управления привязанными устройствами.
 */
object DeviceLinkCoordinator {

    data class QrLinkParsed(
        val sessionId: String,
        val fingerprintHex: String
    )

    data class RemoteDeviceItem(
        val deviceIdHex: String,
        val deviceName: String,
        val role: String,
        val addedAtSec: Long,
        val revoked: Boolean,
        val ed25519VkHex: String = "",
        val platform: String = "android",
        val appVersion: String = "",
        val lastSeenAtSec: Long = addedAtSec,
        val acceptSecretChats: Boolean = true,
        val acceptCalls: Boolean = true,
        val canSend: Boolean = true,
        val canDeleteEveryone: Boolean = true,
        val canManageDevices: Boolean = false,
        val addedByDeviceId: String = "",
        val linkMethod: String = "qr",
        val isLocallyIssuedOffline: Boolean = false,
        val revokedAtSec: Long = 0L,
        val policy: com.anongram.app.features.settings.devices.remote.domain.DeviceRemotePolicy =
            com.anongram.app.features.settings.devices.remote.domain.DeviceRemotePolicy(
                canManageDevices = canManageDevices,
                acceptCalls = acceptCalls,
                canSend = canSend,
                canDeleteMessages = canDeleteEveryone
            )
    ) {
        val isMaster: Boolean get() = role.equals("master", ignoreCase = true)
    }

    data class DevicesSnapshot(
        val devices: List<RemoteDeviceItem>,
        val sessionAutoTerminateSecs: Long = 15_552_000L,
        val revokedDevices: List<RemoteDeviceItem> = emptyList()
    )

    fun buildQrLinkUri(sessionId: String, fingerprintHex: String): String {
        return "anongram://link?sid=${sessionId.trim()}&fp=${fingerprintHex.trim().lowercase()}"
    }

    /**
     * Разбирает URI вида `anongram://link?sid=<sessionId>&fp=<fingerprintHex>`.
     */
    fun parseQrLinkUri(raw: String): QrLinkParsed? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        if (!uri.scheme.equals("anongram", ignoreCase = true)) return null
        if (!uri.host.equals("link", ignoreCase = true)) return null
        val query = uri.rawQuery ?: return null

        val params = mutableMapOf<String, String>()
        for (pair in query.split("&")) {
            val idx = pair.indexOf('=')
            if (idx <= 0) continue
            val k = URLDecoder.decode(pair.substring(0, idx), "UTF-8").lowercase()
            val v = URLDecoder.decode(pair.substring(idx + 1), "UTF-8").trim()
            params[k] = v
        }

        val sessionId = (params["sid"] ?: params["sessionid"] ?: params["session_id"])
            ?.takeIf { it.isNotBlank() && it.length in 6..128 }
            ?: return null
        val fp = (params["fp"] ?: params["fingerprint"] ?: params["fingerprinthex"])
            ?.removePrefix("0x")
            ?.removePrefix("0X")
            ?.lowercase()
            ?.takeIf { it.matches(Regex("^[0-9a-f]{8,64}$")) }
            ?: return null

        return QrLinkParsed(sessionId = sessionId, fingerprintHex = fp)
    }

    suspend fun fetchDevicesSnapshot(context: Context): Result<DevicesSnapshot> =
        withContext(Dispatchers.IO) {
            val appCtx = context.applicationContext
            val vault = KeystoreVault(appCtx)
            val identity = vault.loadIdentity()
                ?: return@withContext Result.failure(IllegalStateException("Нет активной сессии"))

            val devRes = AuthRemoteApi.fetchAccountDevices(appCtx, identity.publicId)
            val devJson = devRes.getOrNull()
            if (devJson != null) {
                val arr = devJson.optJSONArray("devices")
                val revArr = devJson.optJSONArray("revokedDevices")
                val ttl = devJson.optLong("sessionAutoTerminateSecs", 15_552_000L)
                if (arr != null) {
                    val rawList = parseDevicesArray(arr)
                    val isMaster = vault.isMasterDevice()
                    val currentDevId = vault.loadDeviceIdHex()
                    val list = rawList.map { item ->
                        if (isMaster && !item.isMaster) {
                            val pending = com.anongram.app.features.settings.devices.remote.data.PendingDevicePolicyQueue
                                .getPendingPolicy(appCtx, identity.publicId, item.deviceIdHex)
                            if (pending != null) {
                                item.copy(
                                    canManageDevices = pending.canManageDevices,
                                    acceptCalls = pending.acceptCalls,
                                    canSend = pending.canSend,
                                    canDeleteEveryone = pending.canDeleteMessages,
                                    policy = pending
                                )
                            } else item
                        } else item
                    }
                    // На не-мастер устройстве сразу синхронизируем локальную политику текущего устройства
                    if (!isMaster && currentDevId.isNotBlank()) {
                        list.firstOrNull { it.deviceIdHex.equals(currentDevId, ignoreCase = true) }
                            ?.let { selfDev ->
                                com.anongram.app.features.settings.devices.remote.data.LocalDevicePermissionsStore
                                    .applyRemotePolicy(appCtx, identity.publicId, selfDev.policy)
                            }
                    }
                    val revList = if (revArr != null) parseDevicesArray(revArr, defaultRevoked = true) else emptyList()
                    return@withContext Result.success(
                        DevicesSnapshot(
                            devices = list,
                            sessionAutoTerminateSecs = ttl,
                            revokedDevices = revList
                        )
                    )
                }
            }

            val fallbackList = fetchMyDevices(appCtx).getOrDefault(emptyList())
            val ttl = AuthRemoteApi.fetchPassport(appCtx, identity.publicId).getOrNull()
                ?.optLong("sessionAutoTerminateSecs", 15_552_000L) ?: 15_552_000L
            Result.success(DevicesSnapshot(devices = fallbackList, sessionAutoTerminateSecs = ttl))
        }

    suspend fun fetchMyDevices(context: Context): Result<List<RemoteDeviceItem>> =
        withContext(Dispatchers.IO) {
            val appCtx = context.applicationContext
            val vault = KeystoreVault(appCtx)
            val identity = vault.loadIdentity()
                ?: return@withContext Result.failure(IllegalStateException("Нет активной сессии"))

            val passportRes = AuthRemoteApi.fetchPassport(appCtx, identity.publicId)
            val json = passportRes.getOrNull()
            if (json != null) {
                val parsed = parseDevicesFromPassportResponse(json)
                if (parsed.isNotEmpty()) {
                    return@withContext Result.success(parsed)
                }
            }

            val currentName = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"
            val fallback = listOf(
                RemoteDeviceItem(
                    deviceIdHex = vault.loadDeviceIdHex().ifBlank { identity.publicId.take(32) },
                    deviceName = currentName,
                    role = if (vault.isMasterDevice()) "master" else "linked",
                    addedAtSec = System.currentTimeMillis() / 1000L,
                    revoked = false,
                    platform = "android",
                    appVersion = "1.0.1"
                )
            )
            Result.success(fallback)
        }

    suspend fun approveQrLink(
        context: Context,
        parsed: QrLinkParsed,
        includeChatsHistory: Boolean = true,
        acceptSecretChats: Boolean = true,
        acceptCalls: Boolean = true,
        localRegionLabel: String = "",
        localLat: Double = 0.0,
        localLon: Double = 0.0,
        onProgress: (String) -> Unit = {}
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val vault = KeystoreVault(appCtx)
        val identity = vault.loadIdentity()
            ?: return@withContext Result.failure(IllegalStateException("Нет активной сессии"))
        val seedPhrase = vault.loadSeedPhrase()
        val isDelegatedApprover = seedPhrase == null
        val approverDeviceIdHex = vault.loadDeviceIdHex().trim().lowercase()
        val approverDeviceSeedHex = vault.loadDeviceSeedHex()?.trim().orEmpty()
        if (isDelegatedApprover) {
            val canDelegateNow = vault.loadDelegationCert() != null ||
                com.anongram.app.features.settings.devices.remote.data.LocalDevicePermissionsStore.current().canManageDevices
            if (!canDelegateNow || approverDeviceIdHex.isBlank() || approverDeviceSeedHex.length != 64) {
                return@withContext Result.failure(
                    IllegalStateException("Подключение новых устройств не разрешено Master-устройством")
                )
            }
        }

        onProgress("session")
        val sessionRes = AuthRemoteApi.fetchLinkSession(appCtx, parsed.sessionId)
        val sessionJson = sessionRes.getOrElse { return@withContext Result.failure(it) }
        val ephemeralPkB64 = sessionJson.optString(
            "ephemeralKemPkB64",
            sessionJson.optString("ephemeralPkB64", "")
        )
        val remoteDeviceName = sessionJson.optString("deviceName", "AnonGram Linked Device")
        val remotePlatform = sessionJson.optString("platform", "")
        val remoteAppVer = sessionJson.optString("appVersion", "")
        if (ephemeralPkB64.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Сервер не вернул эфемерный ключ сессии"))
        }

        // Сверка отпечатка публичного ключа сессии с QR-кодом (защита от MITM)
        val serverFp = sessionJson.optString("fingerprintHex", "")
        val computedFp = TransferCipher.fingerprintHex(ephemeralPkB64)
        val matchesQrFp = computedFp.startsWith(parsed.fingerprintHex, ignoreCase = true) ||
            parsed.fingerprintHex.startsWith(computedFp, ignoreCase = true) ||
            (serverFp.isNotBlank() && serverFp.equals(parsed.fingerprintHex, ignoreCase = true))
        if (!matchesQrFp) {
            return@withContext Result.failure(SecurityException("Отпечаток QR-сессии не совпадает"))
        }

        onProgress("pack")
        val linkedSeedHex = KeyGenerator.generateLocalLinkedDeviceSeedHex()
        val linkedVkHex = KeyGenerator.deriveEd25519PublicKeyFromSeedHex(linkedSeedHex)
        val linkedDeviceIdHex = KeyGenerator.deriveDeviceIdHex(linkedVkHex)

        val linkedBundle = LinkedDeviceBundle(
            publicId = identity.publicId,
            masterVkHex = identity.masterVkHex,
            pqMasterVkHex = identity.pqMasterVkHex,
            mldsaVkBase64 = identity.mldsaVkBase64,
            handle = identity.handle,
            nickname = identity.nickname,
            deviceIdHex = linkedDeviceIdHex,
            deviceSeedHex = linkedSeedHex,
            avatarUri = identity.avatarUri
        )
        val transferPlan = StreamedTransferManager.buildTransferPayload(
            context = appCtx,
            bundle = linkedBundle,
            includeChatsHistory = includeChatsHistory,
            acceptSecretChats = acceptSecretChats
        )
        val archiveBytes = TransferArchiveSerializer
            .serializeBootstrap(transferPlan.bootstrap)
            .toByteArray(StandardCharsets.UTF_8)

        onProgress("encrypt")
        val sealedBytes = NativeAuthBridgeAdapter.sealTransferArchive(ephemeralPkB64, archiveBytes)
            ?: TransferCipher.sealForEphemeralPublicKey(ephemeralPkB64, archiveBytes)
        val sealedB64 = Base64.getEncoder().encodeToString(sealedBytes)

        onProgress("passport")
        val approveResult: Result<Unit> = if (seedPhrase != null) {
            val currentPassport = AuthRemoteApi.fetchPassport(appCtx, identity.publicId).getOrNull()
            val currentVersion = currentPassport?.optLong("version", 1L) ?: 1L
            val nextVersion = currentVersion + 1L
            val existingDevices = fetchDevicesSnapshot(appCtx).getOrNull()?.devices
                ?: currentPassport?.let { parseDevicesFromPassportResponse(it) }.orEmpty()

            val newDevice = RemoteDeviceItem(
                deviceIdHex = linkedDeviceIdHex,
                deviceName = remoteDeviceName,
                role = "linked",
                addedAtSec = System.currentTimeMillis() / 1000L,
                revoked = false,
                ed25519VkHex = linkedVkHex,
                platform = remotePlatform.ifBlank { "desktop" },
                appVersion = remoteAppVer,
                acceptSecretChats = acceptSecretChats,
                acceptCalls = acceptCalls
            )
            val updatedDevices = (existingDevices.filterNot { it.deviceIdHex == linkedDeviceIdHex } + newDevice)
            val passportBlobB64 = buildSignedPassportBlobB64(
                identity = identity,
                seedPhrase = seedPhrase,
                version = nextVersion,
                devices = updatedDevices
            )

            val nonce = AuthRemoteApi.fetchChallenge(appCtx, identity.publicId, "update_passport")
                .getOrElse { return@withContext Result.failure(it) }
            val signPayload = KeyGenerator.buildAuthSigningMessage(
                action = "update_passport",
                publicId = identity.publicId,
                nonce = nonce,
                extra = nextVersion.toString()
            )
            val hybridSig = KeyGenerator.signHybridWithSeedPhrase(seedPhrase, signPayload)

            onProgress("upload")
            AuthRemoteApi.approveDeviceLink(
                context = appCtx,
                sessionId = parsed.sessionId,
                publicId = identity.publicId,
                nonce = nonce,
                ed25519Hex = hybridSig.ed25519Hex,
                mldsaBase64 = hybridSig.mldsaBase64,
                passportBlobBase64 = passportBlobB64,
                newDeviceIdHex = linkedDeviceIdHex,
                newDevicePkHex = linkedVkHex,
                newDeviceName = remoteDeviceName,
                encryptedArchiveB64 = sealedB64,
                platform = remotePlatform,
                appVersion = remoteAppVer,
                acceptSecretChats = acceptSecretChats,
                acceptCalls = acceptCalls
            )
        } else {
            // Делегированное подключение (Master -> B -> C, глубина 1; C получает canManageDevices = false)
            val nonce = AuthRemoteApi.fetchChallenge(appCtx, identity.publicId, "approve_link_delegated")
                .getOrElse { return@withContext Result.failure(it) }
            val extra = "${parsed.sessionId.trim().lowercase()}|${linkedDeviceIdHex.lowercase()}|${linkedVkHex.lowercase()}"
            val signPayload = KeyGenerator.buildAuthSigningMessage(
                action = "approve_link_delegated",
                publicId = identity.publicId,
                nonce = nonce,
                extra = extra
            )
            val sigBytes = KeyGenerator.signEd25519(KeyGenerator.hexToBytes(approverDeviceSeedHex), signPayload)
            val sigHex = KeyGenerator.bytesToHex(sigBytes)

            onProgress("upload")
            AuthRemoteApi.approveDeviceLinkDelegated(
                context = appCtx,
                sessionId = parsed.sessionId,
                publicId = identity.publicId,
                nonce = nonce,
                approverDeviceIdHex = approverDeviceIdHex,
                approverEd25519Hex = sigHex,
                newDeviceIdHex = linkedDeviceIdHex,
                newDevicePkHex = linkedVkHex,
                newDeviceName = remoteDeviceName,
                encryptedArchiveB64 = sealedB64,
                platform = remotePlatform,
                appVersion = remoteAppVer,
                acceptSecretChats = acceptSecretChats,
                acceptCalls = acceptCalls
            )
        }

        approveResult.onSuccess {
            // Сохраняем регион ТОЛЬКО локально на устройстве — сервер об этом не знает
            if (localRegionLabel.isNotBlank()) {
                LocalDeviceGeoStore.saveRegion(
                    appCtx,
                    linkedDeviceIdHex,
                    localRegionLabel,
                    localLat,
                    localLon
                )
            }
            // Мастер остаётся открытым и шлёт историю и медиафайлы чанками в фоне
            StreamedTransferManager.startBackgroundStream(
                context = appCtx,
                sessionId = parsed.sessionId,
                publicId = identity.publicId,
                plan = transferPlan
            )
        }
    }

    suspend fun rejectQrLink(context: Context, sessionId: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            LocalDeviceGeoStore.clearSessionTemp(context.applicationContext, sessionId)
            AuthRemoteApi.rejectDeviceLink(context.applicationContext, sessionId)
        }

    suspend fun updateDeviceCapabilities(
        context: Context,
        deviceIdHex: String,
        acceptSecretChats: Boolean,
        acceptCalls: Boolean
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val vault = KeystoreVault(appCtx)
        val identity = vault.loadIdentity()
            ?: return@withContext Result.failure(IllegalStateException("Нет активной сессии"))
        val seedPhrase = vault.loadSeedPhrase()
            ?: return@withContext Result.failure(IllegalStateException("Только Master-устройство может менять права сеанса"))
        val nonce = AuthRemoteApi.fetchChallenge(appCtx, identity.publicId, "device_cap")
            .getOrElse { return@withContext Result.failure(it) }
        val extra = "${deviceIdHex}:${if (acceptSecretChats) 1 else 0}:${if (acceptCalls) 1 else 0}"
        val msg = KeyGenerator.buildAuthSigningMessage("device_cap", identity.publicId, nonce, extra)
        val sig = KeyGenerator.signHybridWithSeedPhrase(seedPhrase, msg)
        AuthRemoteApi.updateDeviceCapabilities(
            appCtx, identity.publicId, deviceIdHex, acceptSecretChats, acceptCalls,
            nonce, sig.ed25519Hex, sig.mldsaBase64
        )
    }

    suspend fun updateDevicePermissions(
        context: Context,
        deviceIdHex: String,
        canSend: Boolean,
        canDeleteEveryone: Boolean,
        canManageDevices: Boolean
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val vault = KeystoreVault(appCtx)
        val identity = vault.loadIdentity()
            ?: return@withContext Result.failure(IllegalStateException("Нет активной сессии"))
        val seedPhrase = vault.loadSeedPhrase()
            ?: return@withContext Result.failure(IllegalStateException("Только Master-устройство может менять права сеанса"))
        val nonce = AuthRemoteApi.fetchChallenge(appCtx, identity.publicId, "device_permissions")
            .getOrElse { return@withContext Result.failure(it) }
        val msg = KeyGenerator.buildAuthSigningMessage(
            action = "device_permissions",
            publicId = identity.publicId,
            nonce = nonce,
            extra = deviceIdHex.trim().lowercase()
        )
        val sig = KeyGenerator.signHybridWithSeedPhrase(seedPhrase, msg)
        AuthRemoteApi.setDevicePermissions(
            context = appCtx,
            publicId = identity.publicId,
            targetDeviceIdHex = deviceIdHex.trim().lowercase(),
            canSend = canSend,
            canDeleteEveryone = canDeleteEveryone,
            canManageDevices = canManageDevices,
            nonce = nonce,
            ed25519Hex = sig.ed25519Hex,
            mldsaBase64 = sig.mldsaBase64
        )
    }

    /**
     * Обновляет полную гранулярную политику [DeviceRemotePolicy] для связанного устройства.
     * Возвращает `Result.success(true)` при немедленной отправке на сервер,
     * либо `Result.success(false)` если Master сейчас оффлайн и изменение поставлено в [PendingDevicePolicyQueue].
     */
    suspend fun updateDeviceRemotePolicy(
        context: Context,
        deviceIdHex: String,
        policy: com.anongram.app.features.settings.devices.remote.domain.DeviceRemotePolicy,
        targetDevicePkHex: String = "",
        enqueueOnNetworkError: Boolean = true
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val vault = KeystoreVault(appCtx)
        val identity = vault.loadIdentity()
            ?: return@withContext Result.failure(IllegalStateException("Нет активной сессии"))
        val seedPhrase = vault.loadSeedPhrase()
            ?: return@withContext Result.failure(IllegalStateException("Только Master-устройство может менять права сеанса"))
        val targetId = deviceIdHex.trim().lowercase()
        val stampedPolicy = policy.copy(
            policyVersion = maxOf(policy.policyVersion + 1L, System.currentTimeMillis() / 1000L)
        )

        val nonceRes = AuthRemoteApi.fetchChallenge(appCtx, identity.publicId, "device_permissions")
        val nonce = nonceRes.getOrElse { err ->
            if (enqueueOnNetworkError && AuthRemoteApi.isNetworkFailure(err)) {
                com.anongram.app.features.settings.devices.remote.data.PendingDevicePolicyQueue.enqueue(
                    context = appCtx,
                    publicId = identity.publicId,
                    targetDeviceIdHex = targetId,
                    targetDevicePkHex = targetDevicePkHex,
                    policy = stampedPolicy
                )
                return@withContext Result.success(false)
            }
            return@withContext Result.failure(err)
        }

        val msg = KeyGenerator.buildAuthSigningMessage(
            action = "device_permissions",
            publicId = identity.publicId,
            nonce = nonce,
            extra = targetId
        )
        val sig = KeyGenerator.signHybridWithSeedPhrase(seedPhrase, msg)
        val sendRes = AuthRemoteApi.setDevicePermissions(
            context = appCtx,
            publicId = identity.publicId,
            targetDeviceIdHex = targetId,
            canSend = stampedPolicy.canSend,
            canDeleteEveryone = stampedPolicy.canDeleteMessages,
            canManageDevices = stampedPolicy.canManageDevices,
            nonce = nonce,
            ed25519Hex = sig.ed25519Hex,
            mldsaBase64 = sig.mldsaBase64,
            policy = stampedPolicy
        )
        sendRes.fold(
            onSuccess = {
                com.anongram.app.features.settings.devices.remote.data.PendingDevicePolicyQueue.remove(
                    appCtx,
                    identity.publicId,
                    targetId
                )
                Result.success(true)
            },
            onFailure = { err ->
                if (enqueueOnNetworkError && AuthRemoteApi.isNetworkFailure(err)) {
                    com.anongram.app.features.settings.devices.remote.data.PendingDevicePolicyQueue.enqueue(
                        context = appCtx,
                        publicId = identity.publicId,
                        targetDeviceIdHex = targetId,
                        targetDevicePkHex = targetDevicePkHex,
                        policy = stampedPolicy
                    )
                    Result.success(false)
                } else {
                    Result.failure(err)
                }
            }
        )
    }

    /**
     * Добровольный выход связанного (не-мастер) устройства с уведомлением сервера (`POST /api/v1/device/self-logout`),
     * чтобы Master-устройство сразу увидело завершение сеанса и его переход в «Историю сеансов».
     */
    suspend fun selfLogoutLinkedDevice(context: Context): Result<Unit> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val vault = KeystoreVault(appCtx)
        if (vault.isMasterDevice()) return@withContext Result.success(Unit)
        val identity = vault.loadIdentity()
            ?: return@withContext Result.failure(IllegalStateException("Нет активной сессии"))
        val deviceIdHex = vault.loadDeviceIdHex().trim().lowercase()
        val deviceSeedHex = vault.loadDeviceSeedHex()?.trim().orEmpty()
        if (deviceIdHex.isBlank() || deviceSeedHex.length != 64) {
            return@withContext Result.failure(IllegalStateException("Отсутствует ключ устройства"))
        }
        val nonce = AuthRemoteApi.fetchChallenge(appCtx, identity.publicId, "device_self_logout")
            .getOrElse { return@withContext Result.failure(it) }
        val signPayload = KeyGenerator.buildAuthSigningMessage(
            action = "device_self_logout",
            publicId = identity.publicId,
            nonce = nonce,
            extra = deviceIdHex
        )
        val sigHex = KeyGenerator.bytesToHex(
            KeyGenerator.signEd25519(KeyGenerator.hexToBytes(deviceSeedHex), signPayload)
        )
        AuthRemoteApi.selfLogoutLinkedDevice(
            context = appCtx,
            publicId = identity.publicId,
            deviceIdHex = deviceIdHex,
            nonce = nonce,
            ed25519Hex = sigHex
        )
    }

    suspend fun revokeOtherDevices(context: Context): Result<Unit> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val vault = KeystoreVault(appCtx)
        val identity = vault.loadIdentity()
            ?: return@withContext Result.failure(IllegalStateException("Нет активной сессии"))
        val seedPhrase = vault.loadSeedPhrase()
            ?: return@withContext Result.failure(IllegalStateException("Доступно только с Master-устройства"))
        val keepId = vault.loadDeviceIdHex().ifBlank { identity.publicId.take(32) }

        val currentPassport = AuthRemoteApi.fetchPassport(appCtx, identity.publicId).getOrNull()
        val nextVer = (currentPassport?.optLong("version", 1L) ?: 1L) + 1L
        val existingDevices = fetchDevicesSnapshot(appCtx).getOrNull()?.devices
            ?: currentPassport?.let { parseDevicesFromPassportResponse(it) }.orEmpty()
        val updatedDevices = existingDevices.map { d ->
            if (d.deviceIdHex.equals(keepId, true) || d.isMaster) d else d.copy(revoked = true)
        }
        val blobB64 = buildSignedPassportBlobB64(identity, seedPhrase, nextVer, updatedDevices)
        val nonce = AuthRemoteApi.fetchChallenge(appCtx, identity.publicId, "device_revoke_others")
            .getOrElse { return@withContext Result.failure(it) }
        val msg = KeyGenerator.buildAuthSigningMessage("device_revoke_others", identity.publicId, nonce, keepId)
        val sig = KeyGenerator.signHybridWithSeedPhrase(seedPhrase, msg)

        AuthRemoteApi.revokeOtherDevices(
            appCtx, identity.publicId, keepId, nonce, sig.ed25519Hex, sig.mldsaBase64, blobB64
        )
    }

    suspend fun updateSessionAutoTerminateTtl(context: Context, ttlSecs: Long): Result<Unit> =
        withContext(Dispatchers.IO) {
            val appCtx = context.applicationContext
            val vault = KeystoreVault(appCtx)
            val identity = vault.loadIdentity()
                ?: return@withContext Result.failure(IllegalStateException("Нет активной сессии"))
            val seedPhrase = vault.loadSeedPhrase()
                ?: return@withContext Result.failure(IllegalStateException("Доступно только с Master-устройства"))
            val nonce = AuthRemoteApi.fetchChallenge(appCtx, identity.publicId, "session_ttl")
                .getOrElse { return@withContext Result.failure(it) }
            val msg = KeyGenerator.buildAuthSigningMessage("session_ttl", identity.publicId, nonce, ttlSecs.toString())
            val sig = KeyGenerator.signHybridWithSeedPhrase(seedPhrase, msg)
            AuthRemoteApi.updateSessionAutoTerminateTtl(
                appCtx, identity.publicId, ttlSecs, nonce, sig.ed25519Hex, sig.mldsaBase64
            )
        }

    /**
     * Физически удаляет отозванные сеансы (`revoked = 1`) из БД сервера и рассылает
     * WS-событие `session_history_deleted` всем активным устройствам аккаунта.
     */
    suspend fun deleteRevokedSessionHistory(
        context: Context,
        deviceIds: Set<String>
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val sortedIds = deviceIds.map { it.trim().lowercase() }
            .filter { it.isNotBlank() }
            .distinct()
            .sorted()
        if (sortedIds.isEmpty()) return@withContext Result.success(Unit)
        val vault = KeystoreVault(appCtx)
        val identity = vault.loadIdentity()
            ?: return@withContext Result.failure(IllegalStateException("no_active_session"))
        val seedPhrase = vault.loadSeedPhrase()
            ?: return@withContext Result.failure(IllegalStateException("master_only"))
        val nonce = AuthRemoteApi.fetchChallenge(appCtx, identity.publicId, "delete_session_history")
            .getOrElse { return@withContext Result.failure(it) }
        val msg = KeyGenerator.buildAuthSigningMessage(
            action = "delete_session_history",
            publicId = identity.publicId,
            nonce = nonce,
            extra = sortedIds.joinToString(",")
        )
        val sig = KeyGenerator.signHybridWithSeedPhrase(seedPhrase, msg)
        AuthRemoteApi.deleteSessionHistory(
            context = appCtx,
            publicId = identity.publicId,
            deviceIds = sortedIds,
            nonce = nonce,
            ed25519Hex = sig.ed25519Hex,
            mldsaBase64 = sig.mldsaBase64
        )
    }

    suspend fun revokeLinkedDevice(
        context: Context,
        targetDeviceIdHex: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val vault = KeystoreVault(appCtx)
        val identity = vault.loadIdentity()
            ?: return@withContext Result.failure(IllegalStateException("Нет активной сессии"))
        val seedPhrase = vault.loadSeedPhrase()
            ?: return@withContext Result.failure(
                IllegalStateException("Отзыв устройств доступен только на Master-устройстве")
            )

        val currentPassport = AuthRemoteApi.fetchPassport(appCtx, identity.publicId).getOrNull()
        val currentVersion = currentPassport?.optLong("version", 1L) ?: 1L
        val nextVersion = currentVersion + 1L
        val existingDevices = fetchDevicesSnapshot(appCtx).getOrNull()?.devices
            ?: currentPassport?.let { parseDevicesFromPassportResponse(it) }.orEmpty()

        val updatedDevices = existingDevices.map { dev ->
            if (dev.deviceIdHex.equals(targetDeviceIdHex, ignoreCase = true)) {
                dev.copy(revoked = true)
            } else {
                dev
            }
        }
        val passportBlobB64 = buildSignedPassportBlobB64(
            identity = identity,
            seedPhrase = seedPhrase,
            version = nextVersion,
            devices = updatedDevices
        )

        val nonce = AuthRemoteApi.fetchChallenge(appCtx, identity.publicId, "device_revoke")
            .getOrElse { return@withContext Result.failure(it) }
        val signPayload = KeyGenerator.buildAuthSigningMessage(
            action = "device_revoke",
            publicId = identity.publicId,
            nonce = nonce,
            extra = targetDeviceIdHex
        )
        val hybridSig = KeyGenerator.signHybridWithSeedPhrase(seedPhrase, signPayload)

        AuthRemoteApi.revokeDevice(
            context = appCtx,
            publicId = identity.publicId,
            revokedDeviceIdHex = targetDeviceIdHex,
            nonce = nonce,
            ed25519Hex = hybridSig.ed25519Hex,
            mldsaBase64 = hybridSig.mldsaBase64,
            passportBlobBase64 = passportBlobB64
        )
    }

    internal fun buildSignedPassportBlobB64(
        identity: UserIdentity,
        seedPhrase: SeedPhrase,
        version: Long,
        devices: List<RemoteDeviceItem>
    ): String {
        val devicesArr = JSONArray().apply {
            devices.forEach { d ->
                put(JSONObject().apply {
                    put("deviceIdHex", d.deviceIdHex)
                    put("ed25519VkHex", when {
                        d.ed25519VkHex.isNotBlank() -> d.ed25519VkHex
                        d.isMaster -> identity.masterVkHex
                        else -> d.deviceIdHex.padEnd(64, '0').take(64)
                    })
                    put("mldsaVkBase64", if (d.isMaster) identity.mldsaVkBase64.orEmpty() else "")
                    put("deviceName", d.deviceName)
                    put("role", d.role)
                    put("addedAtSec", d.addedAtSec)
                    put("revoked", d.revoked)
                })
            }
        }
        val profilePlain = JSONObject().apply {
            identity.handle?.let { put("handle", it) }
            put("nickname", identity.nickname)
        }.toString().toByteArray(StandardCharsets.UTF_8)

        val nativePassport = NativeAuthBridgeAdapter.buildSignedPassport(
            phraseText = seedPhrase.text,
            version = version,
            devicesJson = devicesArr.toString(),
            profilePlain = profilePlain
        )
        if (nativePassport != null && nativePassport.isNotEmpty()) {
            return Base64.getEncoder().encodeToString(nativePassport)
        }

        // Фолбэк для JVM unit-тестов без libanongram_ffi.so
        val bodyJson = JSONObject().apply {
            put("version", version)
            put("publicId", identity.publicId)
            put("masterVkHex", identity.masterVkHex)
            identity.pqMasterVkHex?.let { put("pqMasterVkHex", it) }
            identity.mldsaVkBase64?.let { put("mldsaVkBase64", it) }
            identity.handle?.let { put("handle", it) }
            put("nickname", identity.nickname)
            put("devices", devicesArr)
        }
        val bodyBytes = bodyJson.toString().toByteArray(StandardCharsets.UTF_8)
        val sigHex = KeyGenerator.bytesToHex(KeyGenerator.signWithSeedPhrase(seedPhrase, "ANONGRAM_LEGACY_PASSPORT_V1|".toByteArray() + bodyBytes))
        val envelope = JSONObject().apply {
            put("body", bodyJson)
            put("signatureHex", sigHex)
        }
        return Base64.getEncoder().encodeToString(envelope.toString().toByteArray(StandardCharsets.UTF_8))
    }

    internal fun parseDevicesFromPassportResponse(json: JSONObject): List<RemoteDeviceItem> {
        val direct = json.optJSONArray("devices")
        if (direct != null) {
            return parseDevicesArray(direct)
        }
        val blobB64 = json.optString("blobBase64", "")
        if (blobB64.isNotBlank()) {
            val decoded = runCatching {
                String(Base64.getDecoder().decode(blobB64), StandardCharsets.UTF_8)
            }.getOrNull()
            val blobObj = decoded?.let { runCatching { JSONObject(it) }.getOrNull() }
            val arr = blobObj?.optJSONObject("body")?.optJSONArray("devices")
                ?: blobObj?.optJSONArray("devices")
            if (arr != null) return parseDevicesArray(arr)
        }
        return emptyList()
    }

    private fun parseDevicesArray(arr: JSONArray, defaultRevoked: Boolean = false): List<RemoteDeviceItem> {
        val out = ArrayList<RemoteDeviceItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("deviceIdHex", o.optString("device_id", ""))
            if (id.isBlank()) continue
            val addedAt = o.optLong("addedAtSec", o.optLong("addedAt", o.optLong("added_at", 0L)))
            val revokedAt = o.optLong("revokedAt", o.optLong("revoked_at", 0L))
            val lastSeen = o.optLong("lastSeenAt", if (revokedAt > 0L) revokedAt else addedAt)
            val roleStr = o.optString("role", "linked")
            val isMaster = roleStr.equals("master", true)
            val acceptCalls = o.optBoolean("acceptCalls", true)
            val canSend = o.optBoolean("canSend", true)
            val canDel = o.optBoolean("canDeleteEveryone", true)
            val canManage = if (isMaster) true else o.optBoolean("canManageDevices", false)
            val parsedPolicy = if (isMaster) {
                com.anongram.app.features.settings.devices.remote.domain.DeviceRemotePolicy.ALL_ALLOWED
            } else {
                val polObj = o.optJSONObject("policy")
                if (polObj != null) {
                    com.anongram.app.features.settings.devices.remote.domain.DeviceRemotePolicy.fromJson(
                        obj = polObj,
                        fallbackCanManage = canManage,
                        fallbackAcceptCalls = acceptCalls,
                        fallbackCanSend = canSend,
                        fallbackCanDeleteEveryone = canDel
                    )
                } else {
                    com.anongram.app.features.settings.devices.remote.domain.DeviceRemotePolicy.fromJsonString(
                        raw = o.optString("policyJson", ""),
                        fallbackCanManage = canManage,
                        fallbackAcceptCalls = acceptCalls,
                        fallbackCanSend = canSend,
                        fallbackCanDeleteEveryone = canDel
                    )
                }
            }
            out += RemoteDeviceItem(
                deviceIdHex = id,
                deviceName = o.optString("deviceName", o.optString("device_name", "Device")),
                role = roleStr,
                addedAtSec = if (addedAt > 0L) addedAt else lastSeen,
                revoked = o.optBoolean("revoked", defaultRevoked),
                ed25519VkHex = o.optString("devicePkHex", o.optString("ed25519VkHex", "")),
                platform = o.optString("platform", "android"),
                appVersion = o.optString("appVersion", ""),
                lastSeenAtSec = lastSeen,
                acceptSecretChats = o.optBoolean("acceptSecretChats", true),
                acceptCalls = parsedPolicy.acceptCalls,
                canSend = parsedPolicy.canSend,
                canDeleteEveryone = parsedPolicy.canDeleteMessages,
                canManageDevices = parsedPolicy.canManageDevices,
                addedByDeviceId = o.optString("addedByDeviceId", ""),
                revokedAtSec = revokedAt,
                policy = parsedPolicy
            )
        }
        return out
    }
}

/**
 * Локальное хранилище приблизительного региона устройств ТОЛЬКО на стороне клиента
 * (сервер никогда не получает и не хранит геолокацию / IP пользователя).
 */
object LocalDeviceGeoStore {
    private const val PREFS = "anongram_device_local_geo"

    data class LocalRegion(val label: String, val lat: Double, val lon: Double)

    fun saveRegion(context: Context, deviceIdHex: String, label: String, lat: Double, lon: Double) {
        val json = JSONObject()
            .put("label", label)
            .put("lat", lat)
            .put("lon", lon)
            .toString()
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString("dev_$deviceIdHex", json).apply()
    }

    fun getRegion(context: Context, deviceIdHex: String): LocalRegion {
        val raw = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("dev_$deviceIdHex", null)
        if (!raw.isNullOrBlank()) {
            runCatching {
                val o = JSONObject(raw)
                return LocalRegion(
                    label = o.optString("label", ""),
                    lat = o.optDouble("lat", 0.0),
                    lon = o.optDouble("lon", 0.0)
                )
            }
        }
        return LocalRegion("", 0.0, 0.0)
    }

    fun clearSessionTemp(context: Context, sessionId: String) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove("sess_$sessionId").apply()
    }

    fun clearDevice(context: Context, deviceIdHex: String) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove("dev_$deviceIdHex").apply()
    }
}

/**
 * Архив переноса профиля, контактов, чатов и сообщений на привязанное устройство.
 * Жёсткий инвариант AnonGram: `forwardedFrom` ВСЕГДА принудительно сбрасывается в `null`.
 */
data class TransferContactEntry(
    val userId: String,
    val displayName: String,
    val username: String,
    val bio: String,
    val publicKey: String,
    val isBlocked: Boolean
)

data class TransferChatBundle(
    val meta: PersistedChatMeta,
    val messages: List<ChatMessage>
)

data class DeviceTransferArchive(
    val bundle: LinkedDeviceBundle,
    val displayName: String,
    val bio: String,
    val birthday: String,
    val contacts: List<TransferContactEntry>,
    val chats: List<TransferChatBundle>
) {
    fun toJsonString(): String {
        val root = linkedMapOf<String, Any?>(
            "formatVersion" to 1,
            "credentials" to linkedMapOf<String, Any?>(
                "publicId" to bundle.publicId,
                "masterVkHex" to bundle.masterVkHex,
                "pqMasterVkHex" to bundle.pqMasterVkHex,
                "mldsaVkBase64" to bundle.mldsaVkBase64,
                "handle" to bundle.handle,
                "nickname" to bundle.nickname,
                "deviceIdHex" to bundle.deviceIdHex,
                "deviceSeedHex" to bundle.deviceSeedHex,
                "avatarUri" to bundle.avatarUri
            ),
            "profile" to linkedMapOf<String, Any?>(
                "displayName" to displayName,
                "username" to bundle.handle.orEmpty(),
                "bio" to bio,
                "birthday" to birthday
            ),
            "contacts" to contacts.map { c ->
                linkedMapOf<String, Any?>(
                    "userId" to c.userId,
                    "displayName" to c.displayName,
                    "username" to c.username,
                    "bio" to c.bio,
                    "publicKey" to c.publicKey,
                    "isBlocked" to c.isBlocked
                )
            },
            "chats" to chats.map { chat ->
                linkedMapOf<String, Any?>(
                    "chatId" to chat.meta.chatId,
                    "title" to chat.meta.title,
                    "chatType" to chat.meta.chatType,
                    "fingerprint" to chat.meta.fingerprint,
                    "lastPreview" to chat.meta.lastPreview,
                    "lastTs" to chat.meta.lastTs,
                    "unreadCount" to chat.meta.unreadCount,
                    "isPinned" to chat.meta.isPinned,
                    "isArchived" to chat.meta.isArchived,
                    "mutedUntilMs" to chat.meta.mutedUntilMs,
                    "messages" to chat.messages.map { rawMsg ->
                        // Абсолютная анонимность: forwardedFrom всегда null
                        val msg = rawMsg.copy(forwardedFrom = null)
                        linkedMapOf<String, Any?>(
                            "id" to msg.id,
                            "direction" to msg.direction.name,
                            "text" to msg.text,
                            "epochMs" to msg.epochMs,
                            "status" to msg.status.name,
                            "replyToId" to msg.replyToId,
                            "replyToSubIndex" to msg.replyToSubIndex,
                            "isEdited" to msg.isEdited,
                            "isUnread" to msg.isUnread,
                            "forwardedFrom" to null
                        )
                    }
                )
            }
        )
        return PureJson.stringify(root)
    }

    fun applyToLocalDevice(context: Context) {
        val appCtx = context.applicationContext
        val targetScope = AnonGramEncryptedDb.normalizeScope(bundle.publicId)
        if (targetScope != "default") {
            AnonGramEncryptedDb.setActiveAccountScope(appCtx, targetScope, lockCurrent = false)
        }
        AnonGramEncryptedDb.ensureOpenWithoutPasscode(appCtx)

        ProfileMetaStore.saveFields(
            context = appCtx,
            displayName = displayName.ifBlank { bundle.nickname },
            username = bundle.handle.orEmpty(),
            bio = bio,
            birthday = birthday
        )

        val db = AnonGramEncryptedDb.getDbOrNull()
        if (db != null) {
            runCatching {
                db.beginTransaction()
                try {
                    val now = System.currentTimeMillis()
                    for (c in contacts) {
                        val cv = ContentValues().apply {
                            put("user_id", c.userId)
                            put("display_name", c.displayName)
                            put("username", c.username)
                            put("bio", c.bio)
                            put("public_key", c.publicKey)
                            put("is_blocked", if (c.isBlocked) 1 else 0)
                            put("updated_at", now)
                        }
                        db.insert("contacts", SQLiteDatabase.CONFLICT_REPLACE, cv)
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
        }

        for (chat in chats) {
            ChatsDbDao.upsertChatMeta(chat.meta)
            val sanitizedMessages = chat.messages.map { it.copy(forwardedFrom = null) }
            if (sanitizedMessages.isNotEmpty()) {
                ChatsDbDao.upsertMessagesBatch(chat.meta.chatId, sanitizedMessages)
            }
        }
    }

    companion object {
        @Suppress("UNCHECKED_CAST")
        fun fromJsonString(raw: String): DeviceTransferArchive {
            val root = PureJson.parseObject(raw)
            val cred = root["credentials"] as? Map<String, Any?> ?: error("Missing credentials")
            val profile = root["profile"] as? Map<String, Any?>
            val bundle = LinkedDeviceBundle(
                publicId = cred["publicId"] as String,
                masterVkHex = cred["masterVkHex"] as String,
                pqMasterVkHex = (cred["pqMasterVkHex"] as? String)?.ifBlank { null },
                mldsaVkBase64 = (cred["mldsaVkBase64"] as? String)?.ifBlank { null },
                handle = (cred["handle"] as? String)?.ifBlank { null },
                nickname = (cred["nickname"] as? String)?.ifBlank { null } ?: "AnonUser",
                deviceIdHex = cred["deviceIdHex"] as String,
                deviceSeedHex = cred["deviceSeedHex"] as String,
                avatarUri = (cred["avatarUri"] as? String)?.ifBlank { null }
            )

            val contactsList = root["contacts"] as? List<Any?> ?: emptyList()
            val contacts = contactsList.mapNotNull { item ->
                val o = item as? Map<String, Any?> ?: return@mapNotNull null
                TransferContactEntry(
                    userId = o["userId"] as? String ?: "",
                    displayName = o["displayName"] as? String ?: "",
                    username = o["username"] as? String ?: "",
                    bio = o["bio"] as? String ?: "",
                    publicKey = o["publicKey"] as? String ?: "",
                    isBlocked = o["isBlocked"] as? Boolean ?: false
                )
            }

            val chatsList = root["chats"] as? List<Any?> ?: emptyList()
            val chats = chatsList.mapNotNull { item ->
                val co = item as? Map<String, Any?> ?: return@mapNotNull null
                val meta = PersistedChatMeta(
                    chatId = co["chatId"] as String,
                    title = co["title"] as? String ?: "",
                    chatType = co["chatType"] as? String ?: "direct",
                    fingerprint = co["fingerprint"] as? String ?: "",
                    lastPreview = co["lastPreview"] as? String ?: "",
                    lastTs = (co["lastTs"] as? Number)?.toLong() ?: 0L,
                    unreadCount = (co["unreadCount"] as? Number)?.toInt() ?: 0,
                    isPinned = co["isPinned"] as? Boolean ?: false,
                    isArchived = co["isArchived"] as? Boolean ?: false,
                    mutedUntilMs = (co["mutedUntilMs"] as? Number)?.toLong(),
                    isDeleted = false
                )
                val msgsList = co["messages"] as? List<Any?> ?: emptyList()
                val msgs = msgsList.mapNotNull { mItem ->
                    val mo = mItem as? Map<String, Any?> ?: return@mapNotNull null
                    val dir = runCatching {
                        MessageDirection.valueOf(mo["direction"] as? String ?: MessageDirection.INCOMING.name)
                    }.getOrDefault(MessageDirection.INCOMING)
                    val st = runCatching {
                        MessageStatus.valueOf(mo["status"] as? String ?: MessageStatus.READ.name)
                    }.getOrDefault(MessageStatus.READ)
                    ChatMessage(
                        id = mo["id"] as String,
                        direction = dir,
                        text = mo["text"] as? String ?: "",
                        epochMs = (mo["epochMs"] as? Number)?.toLong() ?: 0L,
                        status = st,
                        replyToId = (mo["replyToId"] as? String)?.ifBlank { null },
                        replyToSubIndex = (mo["replyToSubIndex"] as? Number)?.toInt(),
                        isEdited = mo["isEdited"] as? Boolean ?: false,
                        isUnread = mo["isUnread"] as? Boolean ?: false,
                        forwardedFrom = null // Жёсткий сброс при распаковке
                    )
                }
                TransferChatBundle(meta = meta, messages = msgs)
            }

            return DeviceTransferArchive(
                bundle = bundle,
                displayName = (profile?.get("displayName") as? String) ?: bundle.nickname,
                bio = profile?.get("bio") as? String ?: "",
                birthday = profile?.get("birthday") as? String ?: "",
                contacts = contacts,
                chats = chats
            )
        }

        fun buildFromLocalDevice(
            context: Context,
            identity: UserIdentity,
            linkedDeviceIdHex: String,
            linkedDeviceSeedHex: String,
            includeChatsHistory: Boolean = true
        ): DeviceTransferArchive {
            val appCtx = context.applicationContext
            ProfileMetaStore.ensureLoaded(appCtx)
            val profile = ProfileMetaStore.profileFlow.value

            val contacts = mutableListOf<TransferContactEntry>()
            val db = AnonGramEncryptedDb.getDbOrNull()
            if (db != null) {
                runCatching {
                    db.query(
                        "SELECT user_id, display_name, username, bio, public_key, is_blocked FROM contacts",
                        emptyArray()
                    ).use { c ->
                        while (c.moveToNext()) {
                            contacts += TransferContactEntry(
                                userId = c.getString(0),
                                displayName = c.getString(1),
                                username = c.getString(2),
                                bio = c.getString(3),
                                publicKey = c.getString(4),
                                isBlocked = c.getInt(5) != 0
                            )
                        }
                    }
                }
            }

            val chatBundles = if (includeChatsHistory) {
                ChatsDbDao.loadAllChatMeta().values
                    .filter { !it.isDeleted }
                    .map { meta ->
                        val messages = ChatsDbDao.loadMessages(meta.chatId, 2000)
                            .map { it.copy(forwardedFrom = null) }
                        TransferChatBundle(meta = meta, messages = messages)
                    }
            } else {
                emptyList()
            }

            return DeviceTransferArchive(
                bundle = LinkedDeviceBundle(
                    publicId = identity.publicId,
                    masterVkHex = identity.masterVkHex,
                    pqMasterVkHex = identity.pqMasterVkHex,
                    mldsaVkBase64 = identity.mldsaVkBase64,
                    handle = identity.handle,
                    nickname = profile?.displayName?.ifBlank { identity.nickname } ?: identity.nickname,
                    deviceIdHex = linkedDeviceIdHex,
                    deviceSeedHex = linkedDeviceSeedHex,
                    avatarUri = identity.avatarUri
                ),
                displayName = profile?.displayName?.ifBlank { identity.nickname } ?: identity.nickname,
                bio = profile?.bio.orEmpty(),
                birthday = profile?.birthday.orEmpty(),
                contacts = contacts,
                chats = chatBundles
            )
        }
    }
}

/**
 * Помощник E2EE-обёртки для эфемерного QR-переноса и мультидевайсной рассылки.
 * Использует ECDH (secp256r1 / P-256) + HKDF-SHA256 + AES-256-GCM, совместимый
 * как с Android API 28+, так и с чистой JVM в unit-тестах.
 */
object TransferCipher {

    data class EphemeralKeyPair(
        val publicKeyB64: String,
        val privateKeyB64: String,
        val fingerprintHex: String
    )

    private val secureRandom = SecureRandom()

    fun generateEphemeralKeyPair(): EphemeralKeyPair {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"), secureRandom)
        val kp = kpg.generateKeyPair()
        val pubB64 = Base64.getEncoder().encodeToString(kp.public.encoded)
        val privB64 = Base64.getEncoder().encodeToString(kp.private.encoded)
        return EphemeralKeyPair(
            publicKeyB64 = pubB64,
            privateKeyB64 = privB64,
            fingerprintHex = fingerprintHex(pubB64)
        )
    }

    fun fingerprintHex(publicKeyB64: String): String {
        val bytes = Base64.getDecoder().decode(publicKeyB64)
        return KeyGenerator.sha256Hex(bytes).take(16)
    }

    /**
     * Запечатывает [plaintext] для получателя [recipientPkB64].
     * Формат: `[2-byte pubLen BE][senderEphemeralX509Pub][12-byte GCM IV][AES-GCM ciphertext+tag]`.
     */
    fun sealForEphemeralPublicKey(recipientPkB64: String, plaintext: ByteArray): ByteArray {
        val kf = KeyFactory.getInstance("EC")
        val recipientPub = kf.generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(recipientPkB64)))

        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"), secureRandom)
        val ephKp = kpg.generateKeyPair()
        val ephPubBytes = ephKp.public.encoded

        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(ephKp.private)
        ka.doPhase(recipientPub, true)
        val sharedSecret = ka.generateSecret()

        val aesKey = hkdfSha256(
            salt = ephPubBytes,
            ikm = sharedSecret,
            info = "anongram/transfer-seal/v1".toByteArray(StandardCharsets.UTF_8),
            length = 32
        )
        sharedSecret.fill(0)

        val iv = ByteArray(12).also { secureRandom.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(ephPubBytes)
        val ct = cipher.doFinal(plaintext)
        aesKey.fill(0)

        val out = ByteArray(2 + ephPubBytes.size + iv.size + ct.size)
        out[0] = ((ephPubBytes.size ushr 8) and 0xFF).toByte()
        out[1] = (ephPubBytes.size and 0xFF).toByte()
        System.arraycopy(ephPubBytes, 0, out, 2, ephPubBytes.size)
        System.arraycopy(iv, 0, out, 2 + ephPubBytes.size, iv.size)
        System.arraycopy(ct, 0, out, 2 + ephPubBytes.size + iv.size, ct.size)
        return out
    }

    fun openWithEphemeralPrivateKey(recipientSkB64: String, sealed: ByteArray): ByteArray {
        require(sealed.size > 16) { "Слишком короткий sealed payload" }
        val pubLen = ((sealed[0].toInt() and 0xFF) shl 8) or (sealed[1].toInt() and 0xFF)
        require(pubLen in 32..512 && sealed.size > 2 + pubLen + 12) { "Некорректный заголовок sealed payload" }

        val ephPubBytes = sealed.copyOfRange(2, 2 + pubLen)
        val iv = sealed.copyOfRange(2 + pubLen, 2 + pubLen + 12)
        val ct = sealed.copyOfRange(2 + pubLen + 12, sealed.size)

        val kf = KeyFactory.getInstance("EC")
        val ephPub = kf.generatePublic(X509EncodedKeySpec(ephPubBytes))
        val priv = kf.generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(recipientSkB64)))

        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(priv)
        ka.doPhase(ephPub, true)
        val sharedSecret = ka.generateSecret()

        val aesKey = hkdfSha256(
            salt = ephPubBytes,
            ikm = sharedSecret,
            info = "anongram/transfer-seal/v1".toByteArray(StandardCharsets.UTF_8),
            length = 32
        )
        sharedSecret.fill(0)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(ephPubBytes)
        val plain = cipher.doFinal(ct)
        aesKey.fill(0)
        return plain
    }

    private fun hkdfSha256(salt: ByteArray, ikm: ByteArray, info: ByteArray, length: Int): ByteArray {
        val extractMac = Mac.getInstance("HmacSHA256")
        extractMac.init(SecretKeySpec(salt, "HmacSHA256"))
        val prk = extractMac.doFinal(ikm)

        val expandMac = Mac.getInstance("HmacSHA256")
        expandMac.init(SecretKeySpec(prk, "HmacSHA256"))
        val t = ByteArray(0)
        expandMac.update(t)
        expandMac.update(info)
        expandMac.update(1.toByte())
        val okm = expandMac.doFinal()
        prk.fill(0)
        return okm.copyOfRange(0, length)
    }
}

/**
 * Помощник мультидевайсного шифрования сообщений (`1x CEK` + `Nx wrappedCek`).
 * Исключает отозванные (`revoked = true`) устройства из списка получателей.
 */
object MultiDeviceEnvelopeHelper {

    data class DeviceTarget(
        val deviceIdHex: String,
        val publicKeyB64: String,
        val revoked: Boolean = false
    )

    data class WrappedDeviceKey(
        val deviceIdHex: String,
        val wrappedCekB64: String
    )

    data class MultiDeviceEnvelope(
        val ciphertextB64: String,
        val ivB64: String,
        val wrappedKeys: List<WrappedDeviceKey>
    )

    private val secureRandom = SecureRandom()

    fun encryptForActiveDevices(
        plaintext: ByteArray,
        devices: List<DeviceTarget>,
        aad: ByteArray = ByteArray(0)
    ): MultiDeviceEnvelope {
        val activeDevices = devices.filter { !it.revoked }
        require(activeDevices.isNotEmpty()) { "Нет активных (неоотозванных) устройств для шифрования" }

        // 1x Content Encryption Key (CEK) на всю полезную нагрузку
        val cek = ByteArray(32).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(12).also { secureRandom.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(cek, "AES"), GCMParameterSpec(128, iv))
        if (aad.isNotEmpty()) cipher.updateAAD(aad)
        val ct = cipher.doFinal(plaintext)

        // Nx обёрток CEK строго для активных устройств
        val wrapped = activeDevices.map { dev ->
            val wrappedCek = TransferCipher.sealForEphemeralPublicKey(dev.publicKeyB64, cek)
            WrappedDeviceKey(
                deviceIdHex = dev.deviceIdHex,
                wrappedCekB64 = Base64.getEncoder().encodeToString(wrappedCek)
            )
        }
        cek.fill(0)

        return MultiDeviceEnvelope(
            ciphertextB64 = Base64.getEncoder().encodeToString(ct),
            ivB64 = Base64.getEncoder().encodeToString(iv),
            wrappedKeys = wrapped
        )
    }

    fun decryptForDevice(
        envelope: MultiDeviceEnvelope,
        deviceIdHex: String,
        devicePrivateKeyB64: String,
        aad: ByteArray = ByteArray(0)
    ): ByteArray? {
        val entry = envelope.wrappedKeys.firstOrNull {
            it.deviceIdHex.equals(deviceIdHex, ignoreCase = true)
        } ?: return null

        val cek = runCatching {
            TransferCipher.openWithEphemeralPrivateKey(
                recipientSkB64 = devicePrivateKeyB64,
                sealed = Base64.getDecoder().decode(entry.wrappedCekB64)
            )
        }.getOrNull() ?: return null

        return try {
            val iv = Base64.getDecoder().decode(envelope.ivB64)
            val ct = Base64.getDecoder().decode(envelope.ciphertextB64)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(cek, "AES"), GCMParameterSpec(128, iv))
            if (aad.isNotEmpty()) cipher.updateAAD(aad)
            cipher.doFinal(ct)
        } catch (_: Exception) {
            null
        } finally {
            cek.fill(0)
        }
    }
}

/**
 * Минимальный RFC 8259 JSON-сериализатор/парсер без зависимости от Android `org.json`
 * (для полной совместимости [DeviceTransferArchive] в JVM unit-тестах и на Android).
 */
private object PureJson {

    fun stringify(value: Any?): String {
        val sb = StringBuilder()
        writeValue(sb, value)
        return sb.toString()
    }

    @Suppress("UNCHECKED_CAST")
    fun parseObject(raw: String): Map<String, Any?> {
        val parser = Parser(raw)
        val res = parser.parseValue() as? Map<String, Any?> ?: error("Expected JSON object")
        parser.skipWhitespace()
        require(parser.isAtEnd()) { "Trailing characters in JSON" }
        return res
    }

    private fun writeValue(sb: StringBuilder, value: Any?) {
        when (value) {
            null -> sb.append("null")
            is Boolean -> sb.append(if (value) "true" else "false")
            is Number -> sb.append(value.toString())
            is String -> writeString(sb, value)
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, v) in value) {
                    if (!first) sb.append(',')
                    first = false
                    writeString(sb, k.toString())
                    sb.append(':')
                    writeValue(sb, v)
                }
                sb.append('}')
            }
            is Iterable<*> -> {
                sb.append('[')
                var first = true
                for (item in value) {
                    if (!first) sb.append(',')
                    first = false
                    writeValue(sb, item)
                }
                sb.append(']')
            }
            else -> writeString(sb, value.toString())
        }
    }

    private fun writeString(sb: StringBuilder, s: String) {
        sb.append('"')
        for (ch in s) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append(String.format("\\u%04x", ch.code))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
    }

    private class Parser(private val src: String) {
        private var pos = 0

        fun isAtEnd(): Boolean = pos >= src.length

        fun skipWhitespace() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }

        fun parseValue(): Any? {
            skipWhitespace()
            require(pos < src.length) { "Unexpected end of JSON" }
            return when (src[pos]) {
                '{' -> parseObjectInternal()
                '[' -> parseArrayInternal()
                '"' -> parseStringInternal()
                't' -> { expectLiteral("true"); true }
                'f' -> { expectLiteral("false"); false }
                'n' -> { expectLiteral("null"); null }
                '-', in '0'..'9' -> parseNumberInternal()
                else -> error("Unexpected char '${src[pos]}' at $pos")
            }
        }

        private fun parseObjectInternal(): Map<String, Any?> {
            pos++ // '{'
            val map = linkedMapOf<String, Any?>()
            skipWhitespace()
            if (pos < src.length && src[pos] == '}') {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                require(pos < src.length && src[pos] == '"') { "Expected string key at $pos" }
                val key = parseStringInternal()
                skipWhitespace()
                require(pos < src.length && src[pos] == ':') { "Expected ':' at $pos" }
                pos++
                val value = parseValue()
                map[key] = value
                skipWhitespace()
                require(pos < src.length) { "Unterminated object" }
                when (src[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> error("Expected ',' or '}' at $pos")
                }
            }
        }

        private fun parseArrayInternal(): List<Any?> {
            pos++ // '['
            val list = mutableListOf<Any?>()
            skipWhitespace()
            if (pos < src.length && src[pos] == ']') {
                pos++
                return list
            }
            while (true) {
                list += parseValue()
                skipWhitespace()
                require(pos < src.length) { "Unterminated array" }
                when (src[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> error("Expected ',' or ']' at $pos")
                }
            }
        }

        private fun parseStringInternal(): String {
            pos++ // '"'
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        require(pos < src.length) { "Unterminated escape" }
                        when (val esc = src[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                require(pos + 4 <= src.length) { "Incomplete unicode escape" }
                                val hex = src.substring(pos, pos + 4)
                                sb.append(hex.toInt(16).toChar())
                                pos += 4
                            }
                            else -> error("Invalid escape '\\$esc'")
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            error("Unterminated string")
        }

        private fun parseNumberInternal(): Number {
            val start = pos
            if (src[pos] == '-') pos++
            while (pos < src.length && src[pos] in '0'..'9') pos++
            var isDouble = false
            if (pos < src.length && src[pos] == '.') {
                isDouble = true
                pos++
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                isDouble = true
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            val token = src.substring(start, pos)
            return if (isDouble) token.toDouble() else token.toLong()
        }

        private fun expectLiteral(lit: String) {
            require(src.startsWith(lit, pos)) { "Expected '$lit' at $pos" }
            pos += lit.length
        }
    }
}
