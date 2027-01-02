package com.anongram.app.features.transfer.sync

import android.content.Context
import android.os.SystemClock
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.auth.data.remote.ServerConfigStore
import com.anongram.app.features.settings.dev.data.DevModeStore
import com.anongram.app.features.transfer.RelayWsSyncClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/** Serializes HTTP inbox pulls and confirms only the envelopes accepted by the shared receive pipeline. */
internal class RelayInbox(
    private val backgroundScope: CoroutineScope,
    private val loadCredentials: (Context) -> RelayWsSyncClient.Credentials?,
    private val applyEnvelope: suspend (Context, JSONObject) -> Long?,
    private val acknowledgeOverWebSocket: (List<Long>) -> Boolean,
    private val onPullResult: (Boolean) -> Unit
) {
    private companion object {
        const val MAX_PAGES = 25
        const val MAX_ACKS = 200
        const val NONCE_REUSE_MS = 90_000L
        const val ACK_DELAY_MS = 100L
    }

    private class Cursor(
        val credentials: RelayWsSyncClient.Credentials,
        val endpoint: String,
        var nextNonce: String? = null,
        var nonceDeadline: Long = 0L,
        val acks: MutableSet<Long> = linkedSetOf()
    )

    private val pullMutex = Mutex()
    private var currentCursor: Cursor? = null

    private suspend fun signAndPull(
        context: Context, cursor: Cursor, ackOnly: Boolean = false
    ): AuthRemoteApi.RelayPullPage? {
        val creds = cursor.credentials
        if (loadCredentials(context) != creds ||
            ServerConfigStore.getApiBaseUrl(context) != cursor.endpoint) return null
        val vault = KeystoreVault(context)
        val deviceIdHex = if (creds.isMaster) "" else creds.deviceId.lowercase()
        val nonce = cursor.nextNonce?.takeIf {
            SystemClock.elapsedRealtime() < cursor.nonceDeadline
        } ?: AuthRemoteApi.fetchChallenge(context, creds.publicId, "relay_pull").getOrNull() ?: return null
        cursor.nextNonce = null
        if (loadCredentials(context) != creds ||
            ServerConfigStore.getApiBaseUrl(context) != cursor.endpoint) return null
        val payload = KeyGenerator.buildAuthSigningMessage(
            action = "relay_pull",
            publicId = creds.publicId,
            nonce = nonce,
            extra = deviceIdHex.ifBlank { "master" }
        )
        val edHex: String
        val mlB64: String
        if (creds.isMaster) {
            val phrase = vault.loadSeedPhrase() ?: return null
            val hybrid = KeyGenerator.signHybridWithSeedPhrase(phrase, payload)
            edHex = hybrid.ed25519Hex
            mlB64 = hybrid.mldsaBase64
        } else {
            val seedHex = vault.loadDeviceSeedHex() ?: return null
            val bytes = runCatching { KeyGenerator.hexToBytes(seedHex) }.getOrNull() ?: return null
            try { edHex = KeyGenerator.bytesToHex(KeyGenerator.signEd25519(bytes, payload)) }
            finally { bytes.fill(0) }
            mlB64 = ""
        }
        val sentAcks = cursor.acks.take(MAX_ACKS)
        return AuthRemoteApi.pullRelayEnvelopesHttp(
            context, creds.publicId, deviceIdHex, nonce, edHex, mlB64,
            sinceSeq = 0L, ackSeqs = sentAcks, ackOnly = ackOnly
        ).getOrNull()?.also { response ->
            cursor.nextNonce = response.nextNonce
            cursor.nonceDeadline = SystemClock.elapsedRealtime() + NONCE_REUSE_MS
            cursor.acks.removeAll(sentAcks.toSet())
        }
    }

    suspend fun pull(context: Context): Boolean = pullMutex.withLock {
        if (!DevModeStore.isNetworkEnabled(context)) return@withLock true
        if (!AnonGramEncryptedDb.isUnlocked()) return@withLock false
        val creds = loadCredentials(context) ?: return@withLock false
        val scope = AnonGramEncryptedDb.scopeStateFlow.value
        val endpoint = ServerConfigStore.getApiBaseUrl(context)
        val cursor = currentCursor?.takeIf { it.credentials == creds && it.endpoint == endpoint }
            ?: Cursor(creds, endpoint).also { currentCursor = it }

        for (pageIndex in 0 until MAX_PAGES) {
            val page = signAndPull(context, cursor)
            if (page == null) {
                onPullResult(false)
                return@withLock false
            }
            if (loadCredentials(context) != creds || AnonGramEncryptedDb.scopeStateFlow.value != scope) break
            onPullResult(true)
            if (page.envelopes.isEmpty()) break

            val acked = mutableListOf<Long>()
            for (envelope in page.envelopes) {
                if (AnonGramEncryptedDb.scopeStateFlow.value != scope) break
                try {
                    applyEnvelope(context, envelope)?.takeIf { it > 0L }?.let(acked::add)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // An unapplied envelope stays queued for the next sync.
                }
            }
            if (acked.isEmpty()) break
            if (!acknowledgeOverWebSocket(acked)) cursor.acks.addAll(acked)
            if (!page.hasMore) break
        }
        if (cursor.acks.isNotEmpty()) {
            backgroundScope.launch {
                delay(ACK_DELAY_MS)
                pullMutex.withLock {
                    if (currentCursor === cursor && cursor.acks.isNotEmpty()) {
                        signAndPull(context, cursor, ackOnly = true)
                    }
                }
            }
        }
        true
    }
}
