package com.anongram.app.features.transfer

import android.content.Context
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.features.auth.data.crypto.KeystoreVault

/**
 * Зашифрованная Android Keystore (AES-256-GCM) персистентная очередь исходящих сообщений («часы»)
 * и квитанций доставки.
 *
 * - Хранится вне PIN-блокируемого `anongram.db`, поэтому фоновый `WorkManager` может безопасно
 *   доставлять накопленные сообщения при появлении интернета даже когда приложение закрыто или заблокировано.
 * - Строго изолирована по `accountScope` / `senderPublicId`.
 */
object PendingOutboxStore {

    private const val PREFS_NAME = "anongram_pending_outbox_v1"
    private const val KEY_QUEUE_ENC = "queue_blob_enc"
    private const val KEY_DELIVERED_ENC = "delivered_blob_enc"
    private const val MAX_ITEMS_PER_ACCOUNT = 500
    private val ioLock = Any()

    data class PendingOutboxItem(
        val accountScope: String,
        val senderPublicId: String,
        val chatId: String,
        val messageId: String,
        val peerPublicId: String?,
        val baseBodyJson: String,
        val createdAtMs: Long,
        val lastAttemptAtMs: Long = 0L,
        val attemptCount: Int = 0,
        val lastError: String = ""
    )

    data class DeliveredReceipt(
        val accountScope: String,
        val chatId: String,
        val messageId: String,
        val deliveredAtMs: Long
    )

    fun enqueue(context: Context, item: PendingOutboxItem) {
        val appCtx = context.applicationContext
        val normScope = AnonGramEncryptedDb.normalizeScope(item.accountScope)
        val cleanItem = item.copy(
            accountScope = normScope,
            senderPublicId = item.senderPublicId.trim().lowercase(),
            peerPublicId = item.peerPublicId?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
        )
        synchronized(ioLock) {
            val current = readQueueLocked(appCtx).toMutableList()
            val existingIdx = current.indexOfFirst {
                it.accountScope == cleanItem.accountScope &&
                    it.chatId == cleanItem.chatId &&
                    it.messageId == cleanItem.messageId
            }
            if (existingIdx >= 0) {
                current[existingIdx] = cleanItem
            } else {
                val perAccCount = current.count {
                    it.accountScope == cleanItem.accountScope &&
                        !it.messageId.startsWith(NotificationReadReceipts.ID_PREFIX)
                }
                if (perAccCount >= MAX_ITEMS_PER_ACCOUNT) {
                    val oldestIdx = current.indexOfFirst {
                        it.accountScope == cleanItem.accountScope &&
                            !it.messageId.startsWith(NotificationReadReceipts.ID_PREFIX)
                    }
                    if (oldestIdx >= 0) current.removeAt(oldestIdx)
                }
                current.add(cleanItem)
            }
            writeQueueLocked(appCtx, current)
        }
    }

    internal fun enqueueReadReceipts(context: Context, items: List<PendingOutboxItem>): Boolean =
        synchronized(ioLock) {
            if (items.isEmpty()) return@synchronized true
            val current = readQueueLocked(context)
            val scope = items.first().accountScope
            val newItems = items.filter { item ->
                current.none { it.accountScope == scope && it.chatId == item.chatId && it.messageId == item.messageId }
            }
            val pendingReceipts = current.count {
                it.accountScope == scope && it.messageId.startsWith(NotificationReadReceipts.ID_PREFIX)
            }
            if (pendingReceipts + newItems.size > MAX_ITEMS_PER_ACCOUNT) {
                return@synchronized false
            }
            writeQueueLocked(context, current + newItems)
        }

    fun listAll(context: Context): List<PendingOutboxItem> = synchronized(ioLock) {
        readQueueLocked(context.applicationContext)
    }

    fun listForAccount(context: Context, rawAccountScope: String): List<PendingOutboxItem> {
        val scope = AnonGramEncryptedDb.normalizeScope(rawAccountScope)
        return synchronized(ioLock) {
            readQueueLocked(context.applicationContext).filter { it.accountScope == scope }
        }
    }

    fun isPending(context: Context, rawAccountScope: String, chatId: String, messageId: String): Boolean {
        val scope = AnonGramEncryptedDb.normalizeScope(rawAccountScope)
        return synchronized(ioLock) {
            readQueueLocked(context.applicationContext).any {
                it.accountScope == scope && it.chatId == chatId && it.messageId == messageId
            }
        }
    }

    fun markAttempt(
        context: Context,
        rawAccountScope: String,
        chatId: String,
        messageId: String,
        error: String
    ) {
        val scope = AnonGramEncryptedDb.normalizeScope(rawAccountScope)
        val now = System.currentTimeMillis()
        synchronized(ioLock) {
            val appCtx = context.applicationContext
            val list = readQueueLocked(appCtx).toMutableList()
            val idx = list.indexOfFirst {
                it.accountScope == scope && it.chatId == chatId && it.messageId == messageId
            }
            if (idx >= 0) {
                val prev = list[idx]
                list[idx] = prev.copy(
                    lastAttemptAtMs = now,
                    attemptCount = prev.attemptCount + 1,
                    lastError = error.take(180)
                )
                writeQueueLocked(appCtx, list)
            }
        }
    }

    fun removeAndMarkDelivered(
        context: Context,
        rawAccountScope: String,
        chatId: String,
        messageId: String,
        recordReceipt: Boolean = true
    ) {
        val scope = AnonGramEncryptedDb.normalizeScope(rawAccountScope)
        synchronized(ioLock) {
            val appCtx = context.applicationContext
            val list = readQueueLocked(appCtx).filterNot {
                it.accountScope == scope && it.chatId == chatId && it.messageId == messageId
            }
            writeQueueLocked(appCtx, list)
            if (recordReceipt) {
                val delivered = readDeliveredLocked(appCtx).toMutableList()
                if (delivered.none { it.accountScope == scope && it.chatId == chatId && it.messageId == messageId }) {
                    delivered.add(
                        DeliveredReceipt(
                            accountScope = scope,
                            chatId = chatId,
                            messageId = messageId,
                            deliveredAtMs = System.currentTimeMillis()
                        )
                    )
                    if (delivered.size > 1_000) {
                        writeDeliveredLocked(appCtx, delivered.takeLast(1_000))
                    } else {
                        writeDeliveredLocked(appCtx, delivered)
                    }
                }
            }
        }
    }

    fun consumeDeliveredReceipts(context: Context, rawAccountScope: String): List<DeliveredReceipt> {
        val scope = AnonGramEncryptedDb.normalizeScope(rawAccountScope)
        return synchronized(ioLock) {
            val appCtx = context.applicationContext
            val all = readDeliveredLocked(appCtx)
            val mine = all.filter { it.accountScope == scope }
            if (mine.isNotEmpty()) {
                writeDeliveredLocked(appCtx, all.filterNot { it.accountScope == scope })
            }
            mine
        }
    }

    fun clearForAccount(context: Context, rawAccountScope: String) {
        val scope = AnonGramEncryptedDb.normalizeScope(rawAccountScope)
        synchronized(ioLock) {
            val appCtx = context.applicationContext
            writeQueueLocked(appCtx, readQueueLocked(appCtx).filterNot { it.accountScope == scope })
            writeDeliveredLocked(appCtx, readDeliveredLocked(appCtx).filterNot { it.accountScope == scope })
        }
    }

    fun clearAll(context: Context) {
        synchronized(ioLock) {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit()
        }
    }

    private fun readQueueLocked(context: Context): List<PendingOutboxItem> {
        val enc = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_QUEUE_ENC, null) ?: return emptyList()
        val raw = KeystoreVault(context).decryptAuxString(enc) ?: return emptyList()
        return parseQueueJson(raw)
    }

    private fun writeQueueLocked(context: Context, list: List<PendingOutboxItem>): Boolean {
        val json = encodeQueueJson(list)
        val enc = KeystoreVault(context).encryptAuxString(json)
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_QUEUE_ENC, enc)
            .commit()
    }

    private fun readDeliveredLocked(context: Context): List<DeliveredReceipt> {
        val enc = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_DELIVERED_ENC, null) ?: return emptyList()
        val raw = KeystoreVault(context).decryptAuxString(enc) ?: return emptyList()
        return runCatching {
            val root = TransferJson.parseObject(raw)
            val arr = root["items"] as? List<*> ?: return@runCatching emptyList()
            arr.mapNotNull { entry ->
                val o = entry as? Map<*, *> ?: return@mapNotNull null
                val scope = o["scope"]?.toString().orEmpty()
                val chatId = o["chatId"]?.toString().orEmpty()
                val messageId = o["messageId"]?.toString().orEmpty()
                if (scope.isNotBlank() && chatId.isNotBlank() && messageId.isNotBlank()) {
                    DeliveredReceipt(
                        accountScope = scope,
                        chatId = chatId,
                        messageId = messageId,
                        deliveredAtMs = (o["ts"] as? Number)?.toLong() ?: 0L
                    )
                } else null
            }
        }.getOrDefault(emptyList())
    }

    private fun writeDeliveredLocked(context: Context, list: List<DeliveredReceipt>) {
        val items = list.map { r ->
            mapOf(
                "scope" to r.accountScope,
                "chatId" to r.chatId,
                "messageId" to r.messageId,
                "ts" to r.deliveredAtMs
            )
        }
        val enc = KeystoreVault(context).encryptAuxString(TransferJson.stringify(mapOf("items" to items)))
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_DELIVERED_ENC, enc)
            .commit()
    }

    internal fun encodeQueueJson(list: List<PendingOutboxItem>): String {
        val items = list.map { item ->
            buildMap<String, Any?> {
                put("scope", item.accountScope)
                put("senderId", item.senderPublicId)
                put("chatId", item.chatId)
                put("messageId", item.messageId)
                if (!item.peerPublicId.isNullOrBlank()) put("peerId", item.peerPublicId)
                put("body", item.baseBodyJson)
                put("createdAtMs", item.createdAtMs)
                put("lastAttemptAtMs", item.lastAttemptAtMs)
                put("attemptCount", item.attemptCount)
                put("lastError", item.lastError)
            }
        }
        return TransferJson.stringify(mapOf("items" to items))
    }

    internal fun parseQueueJson(raw: String): List<PendingOutboxItem> {
        return runCatching {
            val root = TransferJson.parseObject(raw)
            val arr = root["items"] as? List<*> ?: return@runCatching emptyList()
            arr.mapNotNull { entry ->
                val o = entry as? Map<*, *> ?: return@mapNotNull null
                val scope = o["scope"]?.toString().orEmpty()
                val senderId = o["senderId"]?.toString().orEmpty()
                val chatId = o["chatId"]?.toString().orEmpty()
                val messageId = o["messageId"]?.toString().orEmpty()
                val body = o["body"]?.toString().orEmpty()
                if (scope.isBlank() || senderId.isBlank() || chatId.isBlank() || messageId.isBlank() || body.isBlank()) {
                    null
                } else {
                    PendingOutboxItem(
                        accountScope = scope,
                        senderPublicId = senderId,
                        chatId = chatId,
                        messageId = messageId,
                        peerPublicId = o["peerId"]?.toString()?.takeIf { it.isNotBlank() },
                        baseBodyJson = body,
                        createdAtMs = (o["createdAtMs"] as? Number)?.toLong() ?: 0L,
                        lastAttemptAtMs = (o["lastAttemptAtMs"] as? Number)?.toLong() ?: 0L,
                        attemptCount = (o["attemptCount"] as? Number)?.toInt() ?: 0,
                        lastError = o["lastError"]?.toString().orEmpty()
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}
