package com.anongram.app.features.transfer

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.core.db.schema.chats.PersistedChatMeta
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.auth.domain.repository.LinkedDeviceBundle
import com.anongram.app.features.chats.media.data.MediaVaultManager
import com.anongram.app.features.contacts.common.Contact
import com.anongram.app.features.contacts.data.InMemoryContactRepository
import com.anongram.app.features.profile.avatar.ProfileAvatarStore
import com.anongram.app.features.profile.data.ProfileMetaStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import kotlin.math.ceil

/**
 * Координатор потокового E2EE-переноса аккаунта:
 * - Мастер-устройство остаётся полностью активным и передаёт историю/медиа чанками в фоне.
 * - Связанное устройство входит в приложение мгновенно по bootstrap-манифесту
 *   и расшифровывает чаты/медиа на лету в зашифрованную БД и [MediaVaultManager].
 */
object StreamedTransferManager {

    private const val CHAT_BATCH_SIZE = 25
    private const val MEDIA_PART_BYTES = 384 * 1024 // 384 KB сырых данных (~512 KB base64)
    private const val KIND_CHAT_BATCH = "CHAT_BATCH"
    private const val KIND_MEDIA_PART = "MEDIA_PART"
    private const val KIND_DONE = "DONE"
    private const val PENDING_RX_PREFS = "anongram_pending_stream_rx"

    private fun savePendingRxState(
        context: Context,
        sessionId: String,
        streamKeyB64: String,
        expectedChunks: Int,
        afterSeq: Long,
        profileAvatarsJson: String
    ) {
        context.applicationContext
            .getSharedPreferences(PENDING_RX_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString("sid", sessionId)
            .putString("key", streamKeyB64)
            .putInt("total", expectedChunks)
            .putLong("after_seq", afterSeq)
            .putString("avatars", profileAvatarsJson)
            .apply()
    }

    private fun clearPendingRxState(context: Context) {
        context.applicationContext
            .getSharedPreferences(PENDING_RX_PREFS, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
    }

    /**
     * Возобновляет прерванную докачку чанков чатов/медиа после перезапуска приложения или восстановления сети.
     */
    fun resumePendingReceiverLoopIfNeeded(context: Context) {
        val appCtx = context.applicationContext
        if (activeReceiverJob?.isActive == true) return
        val prefs = appCtx.getSharedPreferences(PENDING_RX_PREFS, Context.MODE_PRIVATE)
        val sid = prefs.getString("sid", "").orEmpty()
        val key = prefs.getString("key", "").orEmpty()
        val total = prefs.getInt("total", 0)
        val afterSeq = prefs.getLong("after_seq", -1L)
        val avatars = prefs.getString("avatars", "").orEmpty()
        if (sid.isBlank() || key.isBlank() || total <= 0) return
        startReceiverLoopInternal(
            appCtx = appCtx,
            sessionId = sid,
            streamKeyB64 = key,
            expectedChunks = total,
            initialAfterSeq = afterSeq,
            profileAvatarsJson = avatars,
            initialChatIds = mutableSetOf()
        )
    }

    private val streamScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var activeSenderJob: Job? = null

    @Volatile
    private var activeReceiverJob: Job? = null

    data class PreparedTransferPlan(
        val bootstrap: TransferBootstrapArchive,
        val chatBundles: List<TransferChatBundle>,
        val mediaFiles: List<TransferMediaDescriptor>
    )

    fun buildTransferPayload(
        context: Context,
        bundle: LinkedDeviceBundle,
        includeChatsHistory: Boolean,
        acceptSecretChats: Boolean
    ): PreparedTransferPlan {
        val appCtx = context.applicationContext
        AnonGramEncryptedDb.ensureOpenWithoutPasscode(appCtx)
        ProfileMetaStore.ensureLoaded(appCtx)
        val profile = ProfileMetaStore.profileFlow.value
        val avatarsJson = ProfileAvatarStore.exportRawJson(appCtx)

        val contactsById = linkedMapOf<String, TransferContactEntry>()
        val db = AnonGramEncryptedDb.getDbOrNull()
        if (db != null) {
            runCatching {
                db.query(
                    "SELECT user_id, display_name, username, bio, public_key, is_blocked FROM contacts",
                    emptyArray()
                ).use { c ->
                    while (c.moveToNext()) {
                        val uid = c.getString(0)
                        contactsById[uid] = TransferContactEntry(
                            userId = uid,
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
        // Дополняем контактами из prefs/repository, если они ещё не попали в SQLite
        InMemoryContactRepository.getAllForExport().forEach { c ->
            val uid = c.publicIdHex.ifBlank { c.id }
            if (uid.isNotBlank() && uid !in contactsById) {
                contactsById[uid] = TransferContactEntry(
                    userId = uid,
                    displayName = c.name,
                    username = c.handle.orEmpty(),
                    bio = c.bio.orEmpty(),
                    publicKey = c.fingerprint,
                    isBlocked = false
                )
            }
        }

        val chatBundles = if (includeChatsHistory) {
            ChatsDbDao.loadAllChatMeta().values
                .filter { TransferChatFilter.isTransferEligible(it, acceptSecretChats) }
                .sortedByDescending { it.lastTs }
                .map { meta ->
                    val msgs = ChatsDbDao.loadMessages(meta.chatId, 5000)
                        .map { it.copy(forwardedFrom = null) }
                    TransferChatBundle(meta = meta, messages = msgs)
                }
        } else {
            emptyList()
        }

        val fileIds = linkedSetOf<String>()
        fileIds += TransferArchiveSerializer.collectVaultFileIdsFromText(avatarsJson)
        chatBundles.forEach { b ->
            fileIds += TransferArchiveSerializer.collectVaultFileIdsFromMessages(b.messages)
        }

        val mediaFiles = fileIds.mapNotNull { fid ->
            val entry = MediaVaultManager.getIndexedMetadata(fid) ?: return@mapNotNull null
            TransferMediaDescriptor(
                fileId = entry.fileId,
                chatId = entry.chatId,
                category = entry.category,
                mimeType = entry.mimeType,
                durationMs = entry.durationMs,
                sizeBytes = entry.sizeBytes
            )
        }

        val chatChunkCount = chatBundles.sumOf { b ->
            if (b.messages.isEmpty()) 0 else ceil(b.messages.size / CHAT_BATCH_SIZE.toDouble()).toInt()
        }
        val mediaChunkCount = mediaFiles.sumOf { m ->
            ceil(m.sizeBytes.coerceAtLeast(1L) / MEDIA_PART_BYTES.toDouble()).toInt()
        }
        val totalStreamChunks = chatChunkCount + mediaChunkCount
        val streamKeyB64 = if (totalStreamChunks > 0) TransferArchiveSerializer.generateStreamKeyB64() else ""

        com.anongram.app.features.chats.archive.ArchiveSettingsStore.ensureInitialized(appCtx)
        val archiveCfg = com.anongram.app.features.chats.archive.ArchiveSettingsStore.state.value
        com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.ensureInitialized(appCtx)
        val blockedList = com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.blockedIds.value.toList()
        val pinnedByChat = buildMap<String, List<String>> {
            chatBundles.forEach { b ->
                val pins = ChatsDbDao.loadPinnedMessageIds(b.meta.chatId)
                if (pins.isNotEmpty()) put(b.meta.chatId, pins)
            }
        }

        val bootstrap = TransferBootstrapArchive(
            version = 2,
            bundle = bundle.copy(
                nickname = profile?.displayName?.ifBlank { bundle.nickname } ?: bundle.nickname
            ),
            displayName = profile?.displayName?.ifBlank { bundle.nickname } ?: bundle.nickname,
            bio = profile?.bio.orEmpty(),
            birthday = profile?.birthday.orEmpty(),
            profileAvatarsJson = avatarsJson,
            contacts = contactsById.values.toList(),
            chatSkeletons = chatBundles.map { it.meta },
            inlineChats = emptyList(),
            streamKeyB64 = streamKeyB64,
            expectedStreamChunks = totalStreamChunks,
            keepChatsArchived = archiveCfg.keepChatsArchived,
            autoArchiveUnknown = archiveCfg.autoArchiveUnknown,
            blockedPeerIds = blockedList,
            pinnedMessagesByChat = pinnedByChat
        )
        return PreparedTransferPlan(bootstrap, chatBundles, mediaFiles)
    }

    /**
     * Запускает фоновую E2EE-доставку сообщений и зашифрованных медиафайлов на новое устройство
     * без блокировки и закрытия Мастер-устройства.
     */
    fun startBackgroundStream(
        context: Context,
        sessionId: String,
        publicId: String,
        plan: PreparedTransferPlan
    ) {
        val total = plan.bootstrap.expectedStreamChunks
        val streamKeyB64 = plan.bootstrap.streamKeyB64
        if (total <= 0 || streamKeyB64.isBlank()) return

        val appCtx = context.applicationContext
        activeSenderJob?.cancel()
        activeSenderJob = streamScope.launch {
            val chatIds = plan.chatBundles.map { it.meta.chatId }.toSet()
            TransferProgressRegistry.start(
                role = TransferRole.SENDER,
                sessionId = sessionId,
                totalChunks = total,
                initialChatIds = chatIds
            )
            try {
                // Готовим чанки сообщений: сначала свежая пачка по всем чатам (чтобы любой открытый чат сразу жил)
                val firstPassBatches = mutableListOf<Triple<String, Boolean, List<com.anongram.app.features.chats.messages.domain.ChatMessage>>>()
                val olderBatches = mutableListOf<Triple<String, Boolean, List<com.anongram.app.features.chats.messages.domain.ChatMessage>>>()

                for (chat in plan.chatBundles) {
                    val msgs = chat.messages
                    if (msgs.isEmpty()) continue
                    val chunks = msgs.chunked(CHAT_BATCH_SIZE)
                    if (chunks.size == 1) {
                        firstPassBatches += Triple(chat.meta.chatId, true, chunks[0])
                    } else {
                        firstPassBatches += Triple(chat.meta.chatId, false, chunks.last())
                        for (i in chunks.size - 2 downTo 0) {
                            olderBatches += Triple(chat.meta.chatId, i == 0, chunks[i])
                        }
                    }
                }
                val orderedChatBatches = firstPassBatches + olderBatches

                // Подсчёт точного числа реальных чанков
                var uploadedSoFar = 0L
                val totalUploadsEstimate = orderedChatBatches.size + plan.mediaFiles.sumOf {
                    ceil(it.sizeBytes.coerceAtLeast(1L) / MEDIA_PART_BYTES.toDouble()).toInt()
                }
                val totalCount = totalUploadsEstimate.coerceAtLeast(1)

                var seq = 0L
                for ((idx, batch) in orderedChatBatches.withIndex()) {
                    val (cid, isLastForChat, slice) = batch
                    val isFinalChunk = (idx == orderedChatBatches.lastIndex && plan.mediaFiles.isEmpty())
                    val plain = TransferArchiveSerializer.serializeChatBatchPayload(cid, isLastForChat, slice)
                    val encB64 = TransferArchiveSerializer.encryptStreamChunk(
                        streamKeyB64, sessionId, seq, KIND_CHAT_BATCH, plain
                    )
                    uploadChunkWithRetry(appCtx, sessionId, publicId, seq, KIND_CHAT_BATCH, isFinalChunk, encB64)
                    seq++
                    uploadedSoFar++
                    TransferProgressRegistry.advance(currentChatId = cid)
                }

                // Стрим медиафайлов: сначала аватар профиля, потом файлы чатов
                val sortedMedia = plan.mediaFiles.sortedBy { if (it.chatId == "__profile_avatar__") 0 else 1 }
                for ((mIdx, media) in sortedMedia.withIndex()) {
                    val isLastMediaFile = (mIdx == sortedMedia.lastIndex)
                    val totalParts = ceil(media.sizeBytes.coerceAtLeast(1L) / MEDIA_PART_BYTES.toDouble())
                        .toInt().coerceAtLeast(1)
                    val stream = MediaVaultManager.openDecryptedStream(media.fileId)
                    if (stream == null) {
                        // Если файл недоступен, при последнем элементе закрываем сессию DONE-чанком
                        if (isLastMediaFile) {
                            val encB64 = TransferArchiveSerializer.encryptStreamChunk(
                                streamKeyB64, sessionId, seq, KIND_DONE, ByteArray(0)
                            )
                            uploadChunkWithRetry(appCtx, sessionId, publicId, seq, KIND_DONE, true, encB64)
                            seq++
                        }
                        continue
                    }

                    stream.use { input ->
                        val buf = ByteArray(MEDIA_PART_BYTES)
                        var partIndex = 0
                        var emittedAny = false
                        while (true) {
                            val read = readUpTo(input, buf)
                            if (read <= 0) {
                                if (!emittedAny && isLastMediaFile) {
                                    val payload = TransferArchiveSerializer.serializeMediaPartPayload(
                                        media.fileId, media.chatId, media.category, media.mimeType,
                                        media.durationMs, 0, 1, ByteArray(0)
                                    )
                                    val encB64 = TransferArchiveSerializer.encryptStreamChunk(
                                        streamKeyB64, sessionId, seq, KIND_MEDIA_PART, payload
                                    )
                                    uploadChunkWithRetry(appCtx, sessionId, publicId, seq, KIND_MEDIA_PART, true, encB64)
                                    seq++
                                    TransferProgressRegistry.advance(currentChatId = media.chatId)
                                }
                                break
                            }
                            val slice = if (read == buf.size) buf else buf.copyOf(read)
                            val isLastPartOfFile = (read < buf.size) || (partIndex >= totalParts - 1)
                            val effectiveTotalParts = if (isLastPartOfFile) partIndex + 1 else totalParts
                            val isFinalChunk = isLastMediaFile && isLastPartOfFile
                            val payload = TransferArchiveSerializer.serializeMediaPartPayload(
                                fileId = media.fileId,
                                chatId = media.chatId,
                                category = media.category,
                                mimeType = media.mimeType,
                                durationMs = media.durationMs,
                                partIndex = partIndex,
                                totalParts = effectiveTotalParts,
                                data = slice
                            )
                            val encB64 = TransferArchiveSerializer.encryptStreamChunk(
                                streamKeyB64, sessionId, seq, KIND_MEDIA_PART, payload
                            )
                            uploadChunkWithRetry(appCtx, sessionId, publicId, seq, KIND_MEDIA_PART, isFinalChunk, encB64)
                            emittedAny = true
                            seq++
                            partIndex++
                            TransferProgressRegistry.advance(currentChatId = media.chatId)
                            if (isLastPartOfFile && read == buf.size) {
                                // Проверяем, вдруг файл оказался больше оценки metadata
                                val nextProbe = input.read()
                                if (nextProbe < 0) break
                                // Дозаписываем остаток корректно
                                val extraBuf = ByteArray(MEDIA_PART_BYTES).also { it[0] = nextProbe.toByte() }
                                val extraRead = 1 + readUpTo(input, extraBuf, 1, extraBuf.size - 1).coerceAtLeast(0)
                                val tailSlice = extraBuf.copyOf(extraRead)
                                val tailFinal = isLastMediaFile && (extraRead < MEDIA_PART_BYTES)
                                val tailPayload = TransferArchiveSerializer.serializeMediaPartPayload(
                                    media.fileId, media.chatId, media.category, media.mimeType,
                                    media.durationMs, partIndex, partIndex + 1, tailSlice
                                )
                                val tailEnc = TransferArchiveSerializer.encryptStreamChunk(
                                    streamKeyB64, sessionId, seq, KIND_MEDIA_PART, tailPayload
                                )
                                uploadChunkWithRetry(appCtx, sessionId, publicId, seq, KIND_MEDIA_PART, tailFinal, tailEnc)
                                seq++
                                partIndex++
                                TransferProgressRegistry.advance(currentChatId = media.chatId)
                                if (tailFinal) break
                            }
                        }
                    }
                }
                if (uploadedSoFar >= 0 && seq == 0L && totalCount > 0) {
                    val encB64 = TransferArchiveSerializer.encryptStreamChunk(
                        streamKeyB64, sessionId, 0L, KIND_DONE, ByteArray(0)
                    )
                    uploadChunkWithRetry(appCtx, sessionId, publicId, 0L, KIND_DONE, true, encB64)
                }
                TransferProgressRegistry.finish()
            } catch (t: Throwable) {
                TransferProgressRegistry.fail(t.message ?: "stream_send_error")
            }
        }
    }

    /**
     * Мгновенно применяет профиль, аватар, контакты и скелеты разрешённых чатов при входе по QR.
     */
    fun applyBootstrapImmediate(context: Context, bootstrap: TransferBootstrapArchive) {
        val appCtx = context.applicationContext
        AnonGramEncryptedDb.ensureOpenWithoutPasscode(appCtx)

        ProfileMetaStore.saveFields(
            context = appCtx,
            displayName = bootstrap.displayName.ifBlank { bootstrap.bundle.nickname },
            username = bootstrap.bundle.handle.orEmpty(),
            bio = bootstrap.bio,
            birthday = bootstrap.birthday
        )

        if (bootstrap.profileAvatarsJson.isNotBlank()) {
            ProfileAvatarStore.importRawJsonAndReload(appCtx, bootstrap.profileAvatarsJson)
        }

        // Применяем настройки архива и Чёрный список из Bootstrap (без обратного эхо-синка)
        com.anongram.app.features.chats.archive.ArchiveSettingsStore.applyFromSync(
            context = appCtx,
            keepChatsArchived = bootstrap.keepChatsArchived,
            autoArchiveUnknown = bootstrap.autoArchiveUnknown,
            updatedAtMs = System.currentTimeMillis()
        )
        val allBlockedFromBootstrap = buildSet {
            addAll(bootstrap.blockedPeerIds)
            bootstrap.contacts.filter { it.isBlocked }.forEach { add(it.userId) }
        }
        if (allBlockedFromBootstrap.isNotEmpty()) {
            com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.applySnapshotFromSync(
                context = appCtx,
                peerIds = allBlockedFromBootstrap
            )
        }

        val db = AnonGramEncryptedDb.getDbOrNull()
        if (db != null && bootstrap.contacts.isNotEmpty()) {
            runCatching {
                db.beginTransaction()
                try {
                    val now = System.currentTimeMillis()
                    for (c in bootstrap.contacts) {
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
        if (bootstrap.contacts.isNotEmpty()) {
            InMemoryContactRepository.importTransferredContacts(
                appCtx,
                bootstrap.contacts.map { c ->
                    Contact(
                        id = c.userId,
                        name = c.displayName.ifBlank { c.username.ifBlank { "AnonUser" } },
                        fingerprint = c.publicKey,
                        handle = c.username.ifBlank { null },
                        bio = c.bio.ifBlank { null },
                        publicIdHex = c.userId
                    )
                }
            )
        }

        // Сохраняем скелеты чатов сразу, чтобы они моментально появились в списке чатов
        for (meta in bootstrap.chatSkeletons) {
            if (!TransferChatFilter.isTransferEligible(meta, acceptSecretChats = true)) continue
            ChatsDbDao.upsertChatMeta(meta)
        }
        for (chat in bootstrap.inlineChats) {
            if (!TransferChatFilter.isTransferEligible(chat.meta, acceptSecretChats = true)) continue
            ChatsDbDao.upsertChatMeta(chat.meta)
            val sanitized = chat.messages.map { it.copy(forwardedFrom = null) }
            if (sanitized.isNotEmpty()) {
                ChatsDbDao.upsertMessagesBatch(chat.meta.chatId, sanitized)
            }
        }
        bootstrap.pinnedMessagesByChat.forEach { (cid, pins) ->
            if (pins.isNotEmpty()) {
                ChatsDbDao.savePinnedMessageIds(cid, pins, notify = false)
            }
        }
        // Мгновенно обновляем список чатов в памяти, чтобы перенесённые чаты появились сразу без перезапуска
        ChatsDbDao.notifyChatMetaUpdated()
    }

    /**
     * Запускает фоновую докачку и расшифровку чанков истории и медиа на новом устройстве.
     * Пользователь уже находится в приложении и может свободно открывать и читать любой чат.
     */
    fun startReceiverLoop(
        context: Context,
        sessionId: String,
        bootstrap: TransferBootstrapArchive
    ) {
        val appCtx = context.applicationContext
        if (bootstrap.expectedStreamChunks <= 0 || bootstrap.streamKeyB64.isBlank()) {
            clearPendingRxState(appCtx)
            streamScope.launch {
                runCatching { AuthRemoteApi.ackDeviceLink(appCtx, sessionId) }
            }
            return
        }
        savePendingRxState(
            context = appCtx,
            sessionId = sessionId,
            streamKeyB64 = bootstrap.streamKeyB64,
            expectedChunks = bootstrap.expectedStreamChunks,
            afterSeq = -1L,
            profileAvatarsJson = bootstrap.profileAvatarsJson
        )
        startReceiverLoopInternal(
            appCtx = appCtx,
            sessionId = sessionId,
            streamKeyB64 = bootstrap.streamKeyB64,
            expectedChunks = bootstrap.expectedStreamChunks,
            initialAfterSeq = -1L,
            profileAvatarsJson = bootstrap.profileAvatarsJson,
            initialChatIds = bootstrap.chatSkeletons.map { it.chatId }.toMutableSet()
        )
    }

    private fun startReceiverLoopInternal(
        appCtx: Context,
        sessionId: String,
        streamKeyB64: String,
        expectedChunks: Int,
        initialAfterSeq: Long,
        profileAvatarsJson: String,
        initialChatIds: MutableSet<String>
    ) {
        activeReceiverJob?.cancel()
        activeReceiverJob = streamScope.launch {
            TransferProgressRegistry.start(
                role = TransferRole.RECEIVER,
                sessionId = sessionId,
                totalChunks = expectedChunks,
                initialChatIds = initialChatIds
            )
            val rxDir = File(appCtx.cacheDir, "transfer_rx/$sessionId").apply { mkdirs() }
            val assembledByChat = mutableMapOf<String, Int>()
            try {
                var afterSeq = initialAfterSeq
                var emptyPolls = 0
                var finished = false
                while (isActive && !finished) {
                    val res = AuthRemoteApi.fetchTransferChunks(appCtx, sessionId, afterSeq = afterSeq, limit = 6)
                    val json = res.getOrNull()
                    if (json == null) {
                        val err = res.exceptionOrNull()
                        val code = (err as? com.anongram.app.features.auth.data.remote.HttpApiException)?.statusCode
                        if (code == 404 || code == 410) {
                            clearPendingRxState(appCtx)
                            break
                        }
                        emptyPolls++
                        if (emptyPolls > 40) break
                        delay(800L)
                        continue
                    }

                    val sessStatus = json.optString("sessionStatus", "")
                    val chunksArr = json.optJSONArray("chunks") ?: JSONArray()
                    if (chunksArr.length() == 0) {
                        if (sessStatus == "missing" && emptyPolls > 15) {
                            clearPendingRxState(appCtx)
                            break
                        }
                        emptyPolls++
                        if (emptyPolls > 180) break
                        delay(500L)
                        continue
                    }

                    emptyPolls = 0
                    var highestSeq = afterSeq
                    for (i in 0 until chunksArr.length()) {
                        val obj = chunksArr.optJSONObject(i) ?: continue
                        val seq = obj.optLong("seq", -1L)
                        val kind = obj.optString("kind", "")
                        val isFinal = obj.optBoolean("isFinal", false)
                        val encB64 = obj.optString("encryptedChunkB64", "")
                        if (seq < 0 || encB64.isBlank()) continue

                        val plain = TransferArchiveSerializer.decryptStreamChunk(
                            streamKeyB64, sessionId, seq, kind, encB64
                        )
                        when (kind) {
                            KIND_CHAT_BATCH -> {
                                val (chatId, isLastForChat, msgs) =
                                    TransferArchiveSerializer.deserializeChatBatchPayload(plain)
                                val sanitized = msgs.map { it.copy(forwardedFrom = null) }
                                if (chatId.isNotBlank() && sanitized.isNotEmpty()) {
                                    ChatsDbDao.upsertMessagesBatch(chatId, sanitized)
                                    ChatsDbDao.notifyChatUpdated(chatId)
                                }
                                if (isLastForChat && chatId.isNotBlank() && (assembledByChat[chatId] ?: 0) == 0) {
                                    TransferProgressRegistry.removeActiveChat(chatId)
                                }
                                TransferProgressRegistry.advance(currentChatId = chatId.ifBlank { null })
                            }
                            KIND_MEDIA_PART -> {
                                val part = TransferArchiveSerializer.deserializeMediaPartPayload(plain)
                                if (part.fileId.isNotBlank()) {
                                    val partFile = File(rxDir, "${part.fileId}.part")
                                    if (part.partIndex == 0 && partFile.exists()) {
                                        partFile.delete()
                                    }
                                    FileOutputStream(partFile, part.partIndex > 0).use { fos ->
                                        fos.write(part.data)
                                    }
                                    if (part.partIndex >= part.totalParts - 1) {
                                        partFile.inputStream().use { fis ->
                                            MediaVaultManager.encryptAndStore(
                                                context = appCtx,
                                                chatId = part.chatId.ifBlank { "default" },
                                                category = part.category,
                                                source = fis,
                                                mimeType = part.mimeType,
                                                durationMs = part.durationMs,
                                                fileId = part.fileId
                                            )
                                        }
                                        partFile.delete()
                                        if (part.chatId == "__profile_avatar__" && profileAvatarsJson.isNotBlank()) {
                                            ProfileAvatarStore.importRawJsonAndReload(appCtx, profileAvatarsJson)
                                        } else if (part.chatId.isNotBlank()) {
                                            ChatsDbDao.notifyChatUpdated(part.chatId)
                                        }
                                    }
                                }
                                TransferProgressRegistry.advance(currentChatId = part.chatId.ifBlank { null })
                            }
                            KIND_DONE -> {
                                TransferProgressRegistry.advance()
                            }
                        }

                        if (seq > highestSeq) highestSeq = seq
                        if (isFinal) finished = true
                    }

                    if (highestSeq > afterSeq) {
                        afterSeq = highestSeq
                        savePendingRxState(appCtx, sessionId, streamKeyB64, expectedChunks, afterSeq, profileAvatarsJson)
                        runCatching { AuthRemoteApi.ackTransferChunks(appCtx, sessionId, highestSeq) }
                    }
                    delay(120L)
                }

                if (finished) {
                    clearPendingRxState(appCtx)
                }
                TransferProgressRegistry.finish()
                ChatsDbDao.notifyChatMetaUpdated()
                runCatching { AuthRemoteApi.ackDeviceLink(appCtx, sessionId) }
            } catch (t: Throwable) {
                TransferProgressRegistry.fail(t.message ?: "stream_recv_error")
            } finally {
                runCatching { rxDir.deleteRecursively() }
            }
        }
    }

    private suspend fun uploadChunkWithRetry(
        context: Context,
        sessionId: String,
        publicId: String,
        seq: Long,
        kind: String,
        isFinal: Boolean,
        encryptedB64: String
    ) {
        var attempt = 0
        var lastErr: Throwable? = null
        while (attempt < 4) {
            val res = AuthRemoteApi.uploadTransferChunk(
                context = context,
                sessionId = sessionId,
                publicId = publicId,
                seq = seq,
                kind = kind,
                isFinal = isFinal,
                encryptedChunkB64 = encryptedB64
            )
            if (res.isSuccess) return
            lastErr = res.exceptionOrNull()
            attempt++
            delay(450L * attempt)
        }
        throw lastErr ?: IllegalStateException("Failed to upload chunk seq=$seq")
    }

    private fun readUpTo(
        input: java.io.InputStream,
        buf: ByteArray,
        startOffset: Int = 0,
        maxLen: Int = buf.size - startOffset
    ): Int {
        var total = 0
        while (total < maxLen) {
            val n = input.read(buf, startOffset + total, maxLen - total)
            if (n < 0) break
            total += n
        }
        return total
    }
}
