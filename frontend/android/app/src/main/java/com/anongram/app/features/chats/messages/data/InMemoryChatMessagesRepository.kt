package com.anongram.app.features.chats.messages.data

import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.features.chats.data.DEV_TEST_DATA_ENABLED
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.saved.domain.newSavedRevision
import com.anongram.app.features.chats.messages.domain.FileKind
import com.anongram.app.features.chats.messages.domain.LinkPreview
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import com.anongram.app.features.chats.messages.domain.MessageDirection
import com.anongram.app.features.chats.messages.domain.MessageStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.random.Random

/**
 * Хранилище переписок поверх зашифрованной `anongram.db`.
 * Синхронизирует шифрованные Vault URI обратно в UI через [updatesFlow],
 * а также автоматически подхватывает потоково расшифрованные сообщения при переносе.
 */
class InMemoryChatMessagesRepository : ChatMessagesRepository {

    private val ioScope = CoroutineScope(Dispatchers.IO)
    private val dbHydratedSessions = mutableSetOf<String>()

    private val _updatesFlow = MutableSharedFlow<String>(extraBufferCapacity = 64)
    override val updatesFlow: Flow<String> = _updatesFlow.asSharedFlow()

    private val threads = mutableMapOf<String, MutableList<ChatMessage>>()
    private val replyIndex = mutableMapOf<String, Int>()
    private val olderPagesLeft = mutableMapOf<String, Int>()
    private var counter = 0

    private val cannedReplies = listOf(
        "Принято. Ratchet-цепочка обновлена.",
        "Понял, сверю SAS-код при встрече.",
        "Хендшейк ML-KEM-1024 прошёл без ошибок.",
        "Ок, посмотрю через пару минут.",
        "Onion-маршрут стабильный, задержка в норме.",
        "Согласен. Включу это в следующий слив."
    )

    private val olderTexts = listOf(
        "Не забудь про ротацию ключей в пятницу.",
        "Новый мост подняли, пинг 40 мс.",
        "Проверь подпись на прошивке узла.",
        "Держи черновик регламента.",
        "Тор-метрики за неделю стабильные.",
        "Созвон по onion-роутингу в 18:00?",
        "Сжал архив с логами, весит 8 МБ.",
        "Kать, а если KEM-ключи менять каждый час?"
    )

    init {
        AnonGramEncryptedDb.addScopeResetListener { _, _ ->
            resetInMemoryState()
        }
        ioScope.launch {
            AnonGramEncryptedDb.scopeStateFlow.collect { ev ->
                if (ev.unlocked) {
                    reconcileDeliveredReceipts(ev.scope)
                    val keys = synchronized(threads) { threads.keys.toList() }
                    keys.forEach { syncSessionWithDb(it, force = true) }
                }
            }
        }
        ioScope.launch {
            com.anongram.app.features.transfer.AnonBackgroundSyncScheduler.deliveredFlow.collect { notice ->
                if (notice.accountScope == AnonGramEncryptedDb.activeAccountScope && AnonGramEncryptedDb.isUnlocked()) {
                    applyDeliveredInDbAndMemory(notice.chatId, notice.messageId)
                }
            }
        }
        ioScope.launch {
            ChatsDbDao.chatUpdatesFlow.collect { updatedChatId ->
                if (AnonGramEncryptedDb.isUnlocked()) {
                    syncSessionWithDb(updatedChatId, force = true)
                    _updatesFlow.emit(updatedChatId)
                    val aliasedKeys = synchronized(threads) {
                        threads.keys.filter { k ->
                            k != updatedChatId &&
                                com.anongram.app.features.chats.direct.PeerPresenceStore.matchesPeer(k, updatedChatId)
                        }
                    }
                    aliasedKeys.forEach { aliasKey ->
                        syncSessionWithDb(aliasKey, force = true)
                        _updatesFlow.emit(aliasKey)
                    }
                }
            }
        }
    }

    private fun reconcileDeliveredReceipts(scope: String) {
        val ctx = AnonGramEncryptedDb.getAppContextOrNull() ?: return
        val receipts = com.anongram.app.features.transfer.PendingOutboxStore.consumeDeliveredReceipts(ctx, scope)
        if (receipts.isEmpty()) return
        val affectedChats = mutableSetOf<String>()
        receipts.forEach { r ->
            applyDeliveredInDbOnly(r.chatId, r.messageId)
            affectedChats.add(r.chatId)
        }
        affectedChats.forEach { cid ->
            syncSessionWithDb(cid, force = true)
            _updatesFlow.tryEmit(cid)
        }
    }

    private fun applyDeliveredInDbOnly(chatId: String, messageId: String) {
        val existing = ChatsDbDao.loadMessages(chatId, 1500).firstOrNull { it.id == messageId } ?: return
        if (existing.status == MessageStatus.SENDING || existing.status == MessageStatus.FAILED) {
            ChatsDbDao.upsertMessage(chatId, existing.copy(status = MessageStatus.SENT))
        }
    }

    private fun applyDeliveredInDbAndMemory(chatId: String, messageId: String) {
        synchronized(threads) {
            val list = threads[chatId]
            val idx = list?.indexOfFirst { it.id == messageId } ?: -1
            if (list != null && idx >= 0 && (list[idx].status == MessageStatus.SENDING || list[idx].status == MessageStatus.FAILED)) {
                val updated = list[idx].copy(status = MessageStatus.SENT)
                list[idx] = updated
                ChatsDbDao.upsertMessage(chatId, updated)
            } else {
                applyDeliveredInDbOnly(chatId, messageId)
            }
        }
        _updatesFlow.tryEmit(chatId)
    }

    fun resetInMemoryState() {
        synchronized(threads) { threads.clear() }
        synchronized(dbHydratedSessions) { dbHydratedSessions.clear() }
        replyIndex.clear()
        olderPagesLeft.clear()
    }

    private fun thread(sessionId: String): MutableList<ChatMessage> =
        synchronized(threads) { threads.getOrPut(sessionId) { mutableListOf() } }

    private fun syncSessionWithDb(sessionId: String, force: Boolean = false) {
        if (!AnonGramEncryptedDb.isUnlocked()) return
        if (!force) {
            synchronized(dbHydratedSessions) {
                if (!dbHydratedSessions.add(sessionId)) return
            }
        } else {
            synchronized(dbHydratedSessions) { dbHydratedSessions.add(sessionId) }
        }
        val currentInMem = synchronized(threads) { threads[sessionId]?.toList().orEmpty() }
        if (force) {
            val fromDb = if (sessionId == "0") com.anongram.app.features.chats.saved.data.SavedMessagesRepository.loadAll() else ChatsDbDao.loadMessages(sessionId, limit = 1500)
            val dbIds = HashSet<String>(fromDb.size).apply {
                fromDb.forEach { add(it.id) }
            }
            val missingPending = currentInMem.filter { m ->
                m.id !in dbIds &&
                    !ChatsDbDao.isMessageDeletedTombstone(sessionId, m.id) &&
                    (m.status == MessageStatus.SENDING ||
                        com.anongram.app.features.chats.media.MediaUploadTracker.isMessageTracked(m.id))
            }
            val merged = if (missingPending.isEmpty()) {
                fromDb
            } else {
                (fromDb + missingPending).sortedBy { it.epochMs }
            }
            synchronized(threads) {
                if (merged.isEmpty()) {
                    threads.remove(sessionId)
                } else {
                    threads[sessionId] = merged.toMutableList()
                }
            }
            return
        }
        if (ChatsDbDao.hasMessages(sessionId)) {
            val fromDb = if (sessionId == "0") com.anongram.app.features.chats.saved.data.SavedMessagesRepository.loadAll() else ChatsDbDao.loadMessages(sessionId, limit = 1500)
            if (fromDb.isNotEmpty()) {
                val dbIds = fromDb.mapTo(HashSet(fromDb.size)) { it.id }
                val unsaved = currentInMem.filter { it.id !in dbIds && !it.id.startsWith("seed_") }
                if (unsaved.isNotEmpty()) {
                    ChatsDbDao.upsertMessagesBatch(sessionId, unsaved)
                }
                val merged = (fromDb + unsaved).distinctBy { it.id }.sortedBy { it.epochMs }
                synchronized(threads) {
                    threads[sessionId] = merged.toMutableList()
                }
            }
        } else if (currentInMem.isNotEmpty()) {
            ChatsDbDao.upsertMessagesBatch(sessionId, currentInMem)
        }
    }

    override suspend fun loadMessages(sessionId: String): List<ChatMessage> {
        if (AnonGramEncryptedDb.isUnlocked()) {
            withContext(Dispatchers.IO) {
                reconcileDeliveredReceipts(AnonGramEncryptedDb.activeAccountScope)
                syncSessionWithDb(sessionId)
            }
        }
        val list = synchronized(threads) { thread(sessionId).toList() }
        if (list.isEmpty() &&
            com.anongram.app.features.devai.DevAiChatEngine.isDevSession(sessionId) &&
            com.anongram.app.features.settings.dev.data.DevModeStore.isEnabled() &&
            !com.anongram.app.features.transfer.TransferProgressRegistry.state.value.isChatSyncing(sessionId)
        ) {
            val welcome = com.anongram.app.features.devai.DevAiChatEngine.createWelcomeMessage(sessionId)
            withContext(Dispatchers.IO) {
                synchronized(threads) { thread(sessionId).add(welcome) }
                if (AnonGramEncryptedDb.isUnlocked()) {
                    ChatsDbDao.upsertMessage(sessionId, welcome)
                }
            }
            return listOf(welcome)
        }
        return list
    }

    override suspend fun loadOlder(sessionId: String, beforeEpochMs: Long): List<ChatMessage> {
        val left = olderPagesLeft[sessionId] ?: 0
        if (left <= 0) return emptyList()
        olderPagesLeft[sessionId] = left - 1
        var time = beforeEpochMs - 3_600_000L
        return List(8) { i ->
            counter += 1
            time -= 5 * 60_000L * (i + 1)
            ChatMessage(
                id = "old_${sessionId}_${System.currentTimeMillis()}_$counter",
                direction = if (i % 2 == 0) MessageDirection.INCOMING else MessageDirection.OUTGOING,
                text = olderTexts[Random.nextInt(olderTexts.size)],
                epochMs = time
            )
        }
    }

    override suspend fun hasMoreOlder(sessionId: String): Boolean =
        (olderPagesLeft[sessionId] ?: 0) > 0

    private val persistLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()

    private fun persistWithMediaEncryption(sessionId: String, message: ChatMessage) {
        val lock = persistLocks.computeIfAbsent(message.id) { Any() }
        synchronized(lock) {
            val latest = synchronized(threads) {
                threads[sessionId]?.firstOrNull { it.id == message.id }
            }
            if (sessionId == "0" && latest != null &&
                (latest.savedUpdatedAt > message.savedUpdatedAt ||
                    (latest.savedUpdatedAt == message.savedUpdatedAt && latest.savedUpdateId > message.savedUpdateId))) return
            if (sessionId == "0" && (ChatsDbDao.isMessageDeletedTombstone(sessionId,message.id) ||
                    message.epochMs <= ChatsDbDao.getChatClearedBefore(sessionId))) return
            val sourceMsg = if (latest != null && latest.attachment != message.attachment &&
                latest.attachment.toString().contains("vault://") &&
                !message.attachment.toString().contains("vault://")
            ) {
                message.copy(attachment = latest.attachment)
            } else {
                message
            }
            val ctx = AnonGramEncryptedDb.getAppContextOrNull()
            if (com.anongram.app.features.chats.media.MediaUploadTracker.isMessageCancelled(sourceMsg.id)) {
                return
            }
            if (ctx != null) {
                com.anongram.app.features.chats.media.MediaUploadTracker.bindContext(ctx) { c, active ->
                    if (active) com.anongram.app.features.chats.media.MediaUploadService.startOrSync(c)
                }
            }
            if (sourceMsg.direction == MessageDirection.OUTGOING && sourceMsg.attachment != null) {
                com.anongram.app.features.chats.media.MediaUploadTracker.registerMessageCancelHandler(sourceMsg.id) {
                    ioScope.launch { deleteMessage(sessionId, sourceMsg.id, forEveryone = false) }
                }
                com.anongram.app.features.chats.media.MediaUploadTracker.markMessageUploadingInitial(
                    messageId = sourceMsg.id,
                    attachment = sourceMsg.attachment,
                    phase = com.anongram.app.features.chats.media.UploadPhase.ENCRYPTING
                )
            }
            val encryptedAtt = try {
                if (ctx != null && sourceMsg.attachment != null) {
                    com.anongram.app.features.chats.media.data.MediaVaultManager.encryptAttachment(
                        ctx,
                        sessionId,
                        sourceMsg.attachment
                    ) { itemUri, written, total ->
                        com.anongram.app.features.chats.media.MediaUploadTracker.updateEncryptProgress(
                            messageId = sourceMsg.id,
                            uri = itemUri,
                            processedBytes = written,
                            totalBytes = total
                        )
                    }
                } else {
                    sourceMsg.attachment
                }
            } catch (_: Throwable) {
                sourceMsg.attachment
            }
            if (com.anongram.app.features.chats.media.MediaUploadTracker.isMessageCancelled(sourceMsg.id)) {
                return
            }
            val finalMsg = if (encryptedAtt != sourceMsg.attachment) {
                sourceMsg.copy(attachment = encryptedAtt).also { vaulted ->
                    synchronized(threads) {
                        val list = threads[sessionId]
                        val idx = list?.indexOfFirst { it.id == vaulted.id } ?: -1
                        if (list != null && idx >= 0) {
                            list[idx] = vaulted
                        }
                    }
                    if (vaulted.direction == MessageDirection.OUTGOING && vaulted.attachment != null) {
                        com.anongram.app.features.chats.media.MediaUploadTracker.transitionToVaultAttachment(
                            vaulted.id,
                            vaulted.attachment
                        )
                    }
                }
            } else {
                sourceMsg
            }
            if (sessionId == "0" && (ChatsDbDao.isMessageDeletedTombstone(sessionId,finalMsg.id) ||
                    finalMsg.epochMs <= ChatsDbDao.getChatClearedBefore(sessionId))) return
            ChatsDbDao.upsertMessage(sessionId, finalMsg)
            _updatesFlow.tryEmit(sessionId)
            com.anongram.app.features.transfer.MultiDeviceChatSyncManager.publishMessageUpsert(sessionId, finalMsg)
        }
    }

    override suspend fun addMessage(sessionId: String, message: ChatMessage, deferPersist: Boolean) {
        val revision = if (sessionId == "0") message.newSavedRevision() else message
        val isNew = synchronized(threads) {
            val list = thread(sessionId)
            val fresh = list.none { it.id == revision.id }
            list.add(revision)
            fresh
        }
        _updatesFlow.tryEmit(sessionId)
        if (isNew && revision.direction == MessageDirection.OUTGOING &&
            !revision.isSystemEvent && revision.serviceAction == null) {
            AnonGramEncryptedDb.getAppContextOrNull()?.let { ctx ->
                com.anongram.app.features.settings.notifications.sound.MessageSoundPlayer
                    .playMessage(ctx,sessionId,revision.id,outgoing=true)
            }
        }
        if (!deferPersist) {
            ioScope.launch { persistWithMediaEncryption(sessionId, revision) }
        }
    }

    override suspend fun updateStatus(sessionId: String, messageId: String, status: MessageStatus) {
        val list = thread(sessionId)
        val index = list.indexOfFirst { it.id == messageId }
        if (index >= 0) {
            val updated = list[index].copy(status = status)
            list[index] = updated
            _updatesFlow.tryEmit(sessionId)
            ioScope.launch { ChatsDbDao.upsertMessage(sessionId, updated) }
        }
    }

    override suspend fun updateMessage(sessionId: String, message: ChatMessage) {
        val list = thread(sessionId)
        val revision = synchronized(threads) {
            val index = list.indexOfFirst { it.id == message.id }
            val updated = if (sessionId == "0") message.newSavedRevision(list.getOrNull(index)) else message
            if (index >= 0) list[index] = updated else list.add(updated)
            updated
        }
        _updatesFlow.tryEmit(sessionId)
        ioScope.launch { persistWithMediaEncryption(sessionId, revision) }
    }

    override suspend fun deleteMessage(sessionId: String, messageId: String, forEveryone: Boolean) {
        thread(sessionId).removeAll { it.id == messageId }
        _updatesFlow.tryEmit(sessionId)
        ioScope.launch {
            ChatsDbDao.markMessageDeletedTombstone(sessionId, messageId)
            ChatsDbDao.markMessageDeleted(messageId)
            AnonGramEncryptedDb.getAppContextOrNull()?.let { ctx ->
                com.anongram.app.features.transfer.PendingOutboxStore.removeAndMarkDelivered(
                    context = ctx,
                    rawAccountScope = AnonGramEncryptedDb.activeAccountScope,
                    chatId = sessionId,
                    messageId = messageId,
                    recordReceipt = false
                )
            }
            com.anongram.app.features.transfer.MultiDeviceChatSyncManager.publishMessageDelete(
                sessionId,
                messageId,
                forEveryone
            )
        }
    }

    override suspend fun markAllRead(sessionId: String) {
        val list = thread(sessionId)
        for (i in list.indices) {
            if (list[i].isUnread) list[i] = list[i].copy(isUnread = false)
        }
        ioScope.launch { ChatsDbDao.markAllRead(sessionId) }
    }

    override suspend fun clearHistory(sessionId: String, forEveryone: Boolean) {
        val now = System.currentTimeMillis()
        thread(sessionId).clear()
        _updatesFlow.tryEmit(sessionId)
        ioScope.launch {
            ChatsDbDao.markChatClearedBefore(sessionId, now)
            ChatsDbDao.deleteMessagesUpTo(sessionId, now)
            com.anongram.app.features.transfer.MultiDeviceChatSyncManager.publishChatClear(
                sessionId,
                now,
                forEveryone
            )
        }
    }

    override suspend fun generateAutoReply(sessionId: String): ChatMessage? = null
}
