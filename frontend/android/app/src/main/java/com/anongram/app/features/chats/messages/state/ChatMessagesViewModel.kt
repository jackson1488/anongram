package com.anongram.app.features.chats.messages.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.anongram.app.features.chats.data.ChatListRepository
import com.anongram.app.features.chats.data.InMemoryChatListRepository
import com.anongram.app.features.chats.messages.data.ChatMessagesRepository
import com.anongram.app.features.chats.messages.data.InMemoryChatMessagesRepository
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.common.IChatSession
import com.anongram.app.features.chats.saved.domain.SavedOrigin
import com.anongram.app.features.chats.saved.domain.SAVED_CHAT_ID
import com.anongram.app.features.chats.saved.domain.matchesSavedQuery
import com.anongram.app.features.chats.saved.domain.withoutSavedOrigin
import com.anongram.app.features.chats.messages.domain.matchesQuery
import com.anongram.app.features.chats.messages.domain.resolveSubItem
import com.anongram.app.features.chats.messages.domain.LinkPreview
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import com.anongram.app.features.chats.messages.domain.MessageDirection
import com.anongram.app.features.chats.messages.domain.MessageStatus
import com.anongram.app.features.drafts.ChatDraft
import com.anongram.app.features.drafts.ChatDraftsRepository
import android.content.Context
import com.anongram.app.features.chats.media.common.MediaTrimmer
import com.anongram.app.features.chats.media.data.MediaVaultManager
import com.anongram.app.features.chats.media.voice.VoiceRecorder
import com.anongram.app.features.chats.media.voice.VoiceRecordResult
import com.anongram.app.features.chats.media.voice.VoiceRecordingSegments
import com.anongram.app.features.chats.media.voice.draft.VoiceCaptureDraft
import com.anongram.app.features.chats.media.voice.draft.VoiceCaptureDraftStore
import com.anongram.app.features.chats.media.voice.stt.tinyasr.LiveTranscriptionController
import com.anongram.app.features.settings.modules.data.TinyAsrSettingsStore
import com.anongram.app.core.db.AnonGramEncryptedDb
import kotlinx.coroutines.withContext
import android.net.Uri
import com.anongram.app.features.devai.DevAiChatEngine
import com.anongram.app.features.settings.dev.data.DevModeStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * State-холдер экрана чата: вся логика ТЗ (доставка с ошибками и повтором,
 * ответы и правки, пересылка, закрепление, реакции, выделение, поиск, запись
 * голоса и кружка, самоуничтожение, черновики, paging). UI только рендерит.
 */
class ChatMessagesViewModel(
    private val sessionId: String,
    private val repository: ChatMessagesRepository,
    private val chatsRepository: ChatListRepository
) : ViewModel() {

    constructor(sessionId: String, repository: ChatMessagesRepository) : this(
        sessionId, repository, InMemoryChatListRepository()
    )

    private val _uiState = MutableStateFlow(ChatMessagesUiState())
    val uiState: StateFlow<ChatMessagesUiState> = _uiState.asStateFlow()

    private var draftJob: Job? = null
    private var recordingJob: Job? = null
    private var selfDestructJob: Job? = null
    private var highlightJob: Job? = null
    private var clearUnreadBannerJob: Job? = null
    private var typingIdleJob: Job? = null
    @Volatile
    private var lastLocalEditMs: Long = 0L
    @Volatile
    private var isScreenActive: Boolean = false
    private val voiceRecorder = VoiceRecorder()
    val voiceAudioLevel = voiceRecorder.audioLevel
    val liveTranscription = LiveTranscriptionController(viewModelScope)
    private val voiceAccountScope = AnonGramEncryptedDb.activeAccountScope
    private val pendingVoiceDraftKey = "$sessionId:voice_pending_segment"
    private var pendingVoiceDraft: VoiceCaptureDraft? = null
    private var localVoiceCaptureDraft: VoiceCaptureDraft? = null
    private var transientVoiceReview: VoiceRecordResult? = null
    private var selectedVoiceLanguage: String? = null
    private var voiceDraftTextJob: Job? = null
    private var voiceAsrFinalizeJob: Job? = null
    private var lastSentTranscript: String? = null
    private var voiceTextDispatching = false
    private fun voiceContext(): Context? = AnonGramEncryptedDb.getAppContextOrNull()
        ?.takeIf { AnonGramEncryptedDb.activeAccountScope==voiceAccountScope && AnonGramEncryptedDb.isUnlocked() }
    private fun wipeVoiceFile(file:java.io.File?) = com.anongram.app.core.db.SecureWipeEngine.shredFile(file)

    private fun encryptVoiceForSend(ctx:Context,file:java.io.File,duration:Long):String? =
        AnonGramEncryptedDb.withUnlockedScope { scope, _ ->
            if(scope.scope!=voiceAccountScope || !file.isFile)return@withUnlockedScope null
            file.inputStream().use { input ->
                com.anongram.app.features.chats.media.data.MediaVaultManager.encryptAndStore(
                    ctx,sessionId,com.anongram.app.features.chats.media.data.MediaVaultCategory.VOICE,
                    input,"audio/mp4",duration,knownTotalBytes=file.length()
                )?.let { com.anongram.app.features.chats.media.data.MediaVaultManager.buildVaultUri(it.fileId) }
            }
        }

    /** Retry a lossless join if the encoder or storage failed while pausing. Both pieces are vaulted. */
    private fun recoverPendingVoice(ctx:Context,primary:VoiceCaptureDraft?,pending:VoiceCaptureDraft):VoiceCaptureDraft? {
        val a=primary?.let{VoiceCaptureDraftStore.materialize(ctx,it)}
        val b=VoiceCaptureDraftStore.materialize(ctx,pending)
        var merged:VoiceRecordResult?=null
        return try {
            if(b==null || (primary!=null&&a==null))return null
            merged=if(a==null)b else VoiceRecordingSegments.merge(ctx,listOf(a,b))
            val ready=merged?:return null
            val stored=VoiceCaptureDraftStore.save(ctx,sessionId,ready,pending.transcript,pending.language,voiceAccountScope)?:return null
            VoiceCaptureDraftStore.delete(ctx,pendingVoiceDraftKey,voiceAccountScope)
            stored
        } finally {
            listOfNotNull(a?.file,b?.file,merged?.file).distinct().forEach(::wipeVoiceFile)
        }
    }
    private fun VoiceCaptureDraft.toVoice() = MessageAttachment.Voice(
        durationLabel=durationLabel,waveform=waveform,uri=uri.toString()
    )
    private fun VoiceRecordResult.toVoice() = MessageAttachment.Voice(
        durationLabel=durationLabel,waveform=waveform,uri=file.absolutePath
    )


    init {
        viewModelScope.launch {
            val drafts = chatsRepository.loadDrafts()
            val richDraft = ChatDraftsRepository.instance.getDraft(sessionId)
            val initialInput = richDraft?.text ?: (drafts[sessionId] ?: "")
            val voiceCtx = voiceContext()
            val restored = if(voiceCtx!=null) withContext(Dispatchers.IO) {
                val primary=VoiceCaptureDraftStore.load(voiceCtx,sessionId,voiceAccountScope)
                val pending=VoiceCaptureDraftStore.load(voiceCtx,pendingVoiceDraftKey,voiceAccountScope)
                val recovered=pending?.let{recoverPendingVoice(voiceCtx,primary,it)}
                (recovered?:primary) to if(recovered==null)pending else null
            } else null to null
            val restoredVoice=restored.first
            pendingVoiceDraft=restored.second
            localVoiceCaptureDraft = restoredVoice
            restoredVoice?.let { liveTranscription.setText(it.transcript,it.language) }
            val initialVoice = restoredVoice?.toVoice()?:pendingVoiceDraft?.toVoice()
            val loaded = repository.loadMessages(sessionId)
            val initialReply = if (richDraft?.replyToMessageId != null) {
                loaded.firstOrNull { it.id == richDraft.replyToMessageId }?.resolveSubItem(richDraft.replyToSubIndex)
            } else null
            val persistedPinned = com.anongram.app.core.db.schema.chats.ChatsDbDao.loadPinnedMessageIds(sessionId)
            val loadedIds = loaded.mapTo(HashSet()) { it.id }
            val hasMoreOlder = _uiState.value.hasMoreOlder
            val initialPinned = persistedPinned.filter { it in loadedIds || hasMoreOlder }
            val initialFirstUnreadId = if (isScreenActive) loaded.firstOrNull { message -> message.isUnread }?.id else null
            _uiState.update {
                it.copy(
                    messages = loaded,
                    input = initialInput,
                    replyTo = initialReply,
                    replyToSubIndex = richDraft?.replyToSubIndex,
                    voiceReviewDraft = initialVoice,
                    voiceCaptureError = if(pendingVoiceDraft!=null)"merge_failed" else null,
                    firstUnreadId = initialFirstUnreadId,
                    pinnedIds = initialPinned,
                    pinnedId = initialPinned.lastOrNull(),
                    pinnedIndex = (initialPinned.size - 1).coerceAtLeast(0)
                )
            }
            if (isScreenActive) {
                val incomingIds = loaded
                    .filter { it.direction == MessageDirection.INCOMING }
                    .takeLast(150)
                    .map { it.id }
                incomingIds.lastOrNull()?.let { lastId ->
                    lastAckedIncomingId = lastId
                    com.anongram.app.features.transfer.MultiDeviceChatSyncManager.sendPeerReadReceipt(
                        sessionId,
                        lastId,
                        incomingIds
                    )
                }
                repository.markAllRead(sessionId)
                chatsRepository.markAsRead(listOf(sessionId))
                _uiState.update { it.copy(unreadBadge = 0) }
                if (initialFirstUnreadId != null) {
                    clearUnreadBannerJob?.cancel()
                    clearUnreadBannerJob = viewModelScope.launch {
                        kotlinx.coroutines.delay(3000L)
                        _uiState.update { it.copy(firstUnreadId = null) }
                    }
                }
            }
        }
        viewModelScope.launch {
            repository.updatesFlow.collect { updatedSessionId ->
                if (updatedSessionId == sessionId ||
                    com.anongram.app.features.chats.direct.PeerPresenceStore.matchesPeer(updatedSessionId, sessionId)
                ) {
                    val refreshed = repository.loadMessages(sessionId)
                    val refreshedPinned = com.anongram.app.core.db.schema.chats.ChatsDbDao.loadPinnedMessageIds(sessionId)
                    if (isScreenActive && refreshed.any { it.isUnread }) {
                        repository.markAllRead(sessionId)
                        chatsRepository.markAsRead(listOf(sessionId))
                    }
                    val lastIn = refreshed.lastOrNull { it.direction == MessageDirection.INCOMING }
                    val hasNewIncoming = lastIn != null && lastIn.id != lastAckedIncomingId
                    _uiState.update { s ->
                        var next = if (s.messages != refreshed) s.copy(messages = refreshed) else s
                        if (refreshedPinned != next.pinnedIds) {
                            val nextIdx = next.pinnedIndex.coerceIn(0, (refreshedPinned.size - 1).coerceAtLeast(0))
                            next = next.copy(
                                pinnedIds = refreshedPinned,
                                pinnedId = if (next.pinnedId != null && next.pinnedId in refreshedPinned) {
                                    next.pinnedId
                                } else {
                                    refreshedPinned.getOrNull(nextIdx) ?: refreshedPinned.lastOrNull()
                                },
                                pinnedIndex = nextIdx,
                                isPinnedMessagesScreenOpen = next.isPinnedMessagesScreenOpen && refreshedPinned.isNotEmpty()
                            )
                        }
                        if (hasNewIncoming) {
                            next = next.copy(isPeerTyping = false, peerActivity = null)
                        }
                        next
                    }
                    if (isScreenActive && hasNewIncoming && lastIn != null) {
                        com.anongram.app.features.wallpapers.shaders.WallpaperPulseBus.emitMessage(sessionId)
                        val incomingIds = refreshed
                            .filter { it.direction == MessageDirection.INCOMING }
                            .takeLast(150)
                            .map { it.id }
                        lastAckedIncomingId = lastIn.id
                        com.anongram.app.features.transfer.MultiDeviceChatSyncManager.sendPeerReadReceipt(
                            sessionId,
                            lastIn.id,
                            incomingIds
                        )
                    }
                }
            }
        }
        viewModelScope.launch {
            com.anongram.app.features.transfer.AnonBackgroundSyncScheduler.deliveredFlow.collect { notice ->
                val matchesChat = notice.chatId == sessionId ||
                    com.anongram.app.features.chats.direct.PeerPresenceStore.matchesPeer(notice.chatId, sessionId)
                if (matchesChat &&
                    notice.accountScope == com.anongram.app.core.db.AnonGramEncryptedDb.activeAccountScope
                ) {
                    val currentMsg = _uiState.value.messages.firstOrNull { it.id == notice.messageId }
                    if (currentMsg == null || currentMsg.status == MessageStatus.SENDING || currentMsg.status == MessageStatus.FAILED) {
                        setStatus(notice.messageId, MessageStatus.SENT)
                    }
                }
            }
        }
        // Живой приём черновиков по E2EE WebSocket от других устройств (только если включено в настройках)
        viewModelScope.launch {
            ChatDraftsRepository.instance.remoteDraftUpdatedFlow.collect { remote ->
                val matchesChat = remote.chatId == sessionId ||
                    com.anongram.app.features.chats.direct.PeerPresenceStore.matchesPeer(remote.chatId, sessionId)
                if (!matchesChat) return@collect
                // Не перебиваем курсор, если пользователь прямо сейчас сам печатает в этом окне
                if (System.currentTimeMillis() - lastLocalEditMs < 1500L) return@collect
                if (_uiState.value.editing != null) return@collect
                val resolvedReply = remote.replyToMessageId?.let { rid ->
                    _uiState.value.messages.firstOrNull { it.id == rid }?.resolveSubItem(remote.replyToSubIndex)
                }
                _uiState.update { s ->
                    s.copy(
                        input = remote.text,
                        replyTo = resolvedReply,
                        replyToSubIndex = remote.replyToSubIndex
                    )
                }
                chatsRepository.saveDraft(sessionId, remote.text)
            }
        }
        // Живой статус «печатает…» по WebSocket (с алиасом publicId <-> masterVkHex)
        viewModelScope.launch {
            var clearTypingJob: Job? = null
            val activeGroupTypers = mutableMapOf<String, Pair<TypingPeerUi, Job>>()
            fun refreshGroupTypingState() {
                val list = activeGroupTypers.values.map { it.first }
                val label = when {
                    list.isEmpty() -> null
                    list.size == 1 -> "${list[0].name} печатает…"
                    list.size == 2 -> "${list[0].name}, ${list[1].name} печатают…"
                    else -> "${list[0].name}, ${list[1].name} и ещё ${list.size - 2} печатают…"
                }
                _uiState.update {
                    it.copy(
                        isPeerTyping = list.isNotEmpty(),
                        peerActivity = label,
                        typingSenderName = list.firstOrNull()?.name,
                        typingSenderAvatar = list.firstOrNull()?.avatarSpec,
                        typingGroupPeers = list
                    )
                }
            }
            com.anongram.app.features.transfer.MultiDeviceChatSyncManager.peerTypingFlow.collect { (from, isTyping, activity) ->
                val isGroupMatch = from.equals(sessionId, ignoreCase = true) &&
                    com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[sessionId] != null
                if (isGroupMatch) {
                    val groupSenderId = if (activity?.startsWith("group_from:") == true) {
                        activity.removePrefix("group_from:").substringBefore("|").trim().lowercase()
                    } else ""
                    val senderKey = groupSenderId.ifBlank { "member" }
                    activeGroupTypers.remove(senderKey)?.second?.cancel()
                    if (isTyping) {
                        val groupMember = com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[sessionId]
                            ?.members?.firstOrNull { it.id.trim().lowercase().removePrefix("dm_") == senderKey }
                        val peerState = com.anongram.app.features.chats.direct.PeerPresenceStore.peerStates.value[senderKey]
                        val senderName = groupMember?.name?.takeIf { it.isNotBlank() }
                            ?: peerState?.displayName?.takeIf { it.isNotBlank() }
                            ?: senderKey.take(8)
                        val senderAvatar = peerState?.avatarSpec?.takeIf { it.isNotBlank() }
                            ?: groupMember?.avatarUri?.takeIf { it.isNotBlank() }
                        val expiryJob = viewModelScope.launch {
                            delay(2400L)
                            activeGroupTypers.remove(senderKey)
                            refreshGroupTypingState()
                        }
                        activeGroupTypers[senderKey] = TypingPeerUi(senderKey, senderName, senderAvatar) to expiryJob
                    }
                    refreshGroupTypingState()
                } else if (com.anongram.app.features.chats.direct.PeerPresenceStore.matchesPeer(from, sessionId)) {
                    clearTypingJob?.cancel()
                    val rawAct = activity.orEmpty()
                    val label = if (!isTyping) null else rawAct.takeIf { a -> a.isNotBlank() && a != "typing" } ?: "печатает…"
                    _uiState.update {
                        it.copy(
                            isPeerTyping = isTyping,
                            peerActivity = label,
                            typingSenderName = null,
                            typingSenderAvatar = null,
                            typingGroupPeers = emptyList()
                        )
                    }
                    if (isTyping) {
                        clearTypingJob = viewModelScope.launch {
                            delay(2400L)
                            _uiState.update {
                                it.copy(
                                    isPeerTyping = false,
                                    peerActivity = null,
                                    typingSenderName = null,
                                    typingSenderAvatar = null,
                                    typingGroupPeers = emptyList()
                                )
                            }
                        }
                    }
                }
            }
        }
        // Живой статус прочтения (2 галочки СТРОГО по подтверждённым readIds, никогда не ставим READ недошедшим/SENDING)
        viewModelScope.launch {
            com.anongram.app.features.transfer.MultiDeviceChatSyncManager.peerReadFlow.collect { ev ->
                val isGroupSession = com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[sessionId] != null
                val matchesTarget = if (ev.groupId.isNotBlank()) {
                    ev.groupId.equals(sessionId, ignoreCase = true)
                } else {
                    !isGroupSession && com.anongram.app.features.chats.direct.PeerPresenceStore.matchesPeer(ev.from, sessionId)
                }
                if (matchesTarget &&
                    (ev.groupId.isNotBlank() || com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.state.value.readReceiptsEnabled)
                ) {
                    val allowedIds = buildSet {
                        ev.readIds.forEach { id -> id.trim().takeIf { it.isNotEmpty() }?.let(::add) }
                        ev.lastReadId.trim().takeIf { it.isNotEmpty() }?.let(::add)
                    }
                    if (allowedIds.isEmpty()) return@collect
                    val toReadIds = _uiState.value.messages
                        .filter {
                            it.direction == MessageDirection.OUTGOING &&
                                (it.status == MessageStatus.SENT || it.status == MessageStatus.SENDING) &&
                                it.id in allowedIds
                        }
                        .map { it.id }
                    if (toReadIds.isNotEmpty()) {
                        val updated = _uiState.value.messages.map { m ->
                            if (m.id in toReadIds) m.copy(status = MessageStatus.READ) else m
                        }
                        _uiState.update { it.copy(messages = updated) }
                        toReadIds.forEach { msgId ->
                            repository.updateStatus(sessionId, msgId, MessageStatus.READ)
                        }
                    }
                }
            }
        }
        viewModelScope.launch {
            com.anongram.app.features.transfer.MultiDeviceChatSyncManager.wsHealthyFlow.collect { healthy ->
                if (healthy && isScreenActive) {
                    val incomingIds = _uiState.value.messages
                        .filter { it.direction == MessageDirection.INCOMING }
                        .takeLast(150)
                        .map { it.id }
                    incomingIds.lastOrNull()?.let { lastId ->
                        lastAckedIncomingId = lastId
                        com.anongram.app.features.transfer.MultiDeviceChatSyncManager.sendPeerReadReceipt(
                            sessionId,
                            lastId,
                            incomingIds
                        )
                    }
                }
            }
        }
    }

    private var lastTypingSentMs: Long = 0L
    private var lastAckedIncomingId: String? = null

    fun onChatScreenEntered() {
        isScreenActive = true
        viewModelScope.launch {
            val loaded = repository.loadMessages(sessionId)
            val firstUnread = loaded.firstOrNull { it.isUnread }?.id
            _uiState.update { s ->
                s.copy(
                    messages = loaded,
                    firstUnreadId = firstUnread
                )
            }
            val incomingIds = loaded
                .filter { it.direction == MessageDirection.INCOMING }
                .takeLast(150)
                .map { it.id }
            incomingIds.lastOrNull()?.let { lastId ->
                lastAckedIncomingId = lastId
                com.anongram.app.features.transfer.MultiDeviceChatSyncManager.sendPeerReadReceipt(
                    sessionId,
                    lastId,
                    incomingIds
                )
            }
            repository.markAllRead(sessionId)
            chatsRepository.markAsRead(listOf(sessionId))
            _uiState.update { it.copy(unreadBadge = 0) }
            if (firstUnread != null) {
                clearUnreadBannerJob?.cancel()
                clearUnreadBannerJob = viewModelScope.launch {
                    kotlinx.coroutines.delay(3000L)
                    _uiState.update { it.copy(firstUnreadId = null) }
                }
            }
        }
    }

    fun onChatScreenExited() {
        preserveVoiceCapture()
        isScreenActive = false
        clearUnreadBannerJob?.cancel()
        _uiState.update { it.copy(firstUnreadId = null) }
    }

    fun markVoiceListened(messageId: String) {
        viewModelScope.launch {
            val target = _uiState.value.messages.firstOrNull { it.id == messageId } ?: return@launch
            val voice = target.attachment as? MessageAttachment.Voice ?: return@launch
            if (voice.isVoiceListened) return@launch
            val updatedMsg = target.copy(attachment = voice.copy(isVoiceListened = true))
            _uiState.update { s ->
                s.copy(messages = s.messages.map { if (it.id == messageId) updatedMsg else it })
            }
            repository.updateMessage(sessionId, updatedMsg)
        }
    }

    fun refreshMessages() {
        viewModelScope.launch {
            val loaded = repository.loadMessages(sessionId)
            if (loaded != _uiState.value.messages) {
                _uiState.update { it.copy(messages = loaded) }
            }
            val incomingIds = loaded
                .filter { it.direction == MessageDirection.INCOMING }
                .takeLast(150)
                .map { it.id }
            incomingIds.lastOrNull()?.let { lastId ->
                com.anongram.app.features.transfer.MultiDeviceChatSyncManager.sendPeerReadReceipt(
                    sessionId,
                    lastId,
                    incomingIds
                )
            }
        }
    }

    // --- Поле ввода и черновики ---

    private fun persistDraft() {
        val s = _uiState.value
        val txt = s.input.trim()
        val snippet = s.replyTo?.let { com.anongram.app.features.chats.input.reply.replyPreviewSnippet(it) }
        val draft = ChatDraft(
            chatId = sessionId,
            text = txt,
            replyToMessageId = s.replyTo?.id,
            replyToSubIndex = s.replyToSubIndex,
            replySnippet = snippet,
            voiceDurationLabel = s.voiceReviewDraft?.durationLabel,
            voiceWaveform = s.voiceReviewDraft?.waveform ?: emptyList()
        )
        ChatDraftsRepository.instance.saveDraft(draft)
        viewModelScope.launch {
            chatsRepository.saveDraft(sessionId, txt)
        }
    }

    fun onInputChange(value: String) {
        val now = System.currentTimeMillis()
        if (value.isNotEmpty() && now - lastLocalEditMs > 420L) {
            com.anongram.app.features.wallpapers.shaders.WallpaperPulseBus.emitTyping(sessionId)
        }
        lastLocalEditMs = now
        _uiState.update { it.copy(input = value) }
        val peerNorm = sessionId.removePrefix("dm_").trim().lowercase()
        val isContact = com.anongram.app.features.contacts.data.InMemoryContactRepository.contactsFlow.value.any {
            it.publicIdHex.equals(peerNorm, ignoreCase = true) ||
                it.fingerprint.removePrefix("0x").equals(peerNorm, ignoreCase = true)
        }
        val allowTyping = com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.isAllowedForPeer(
            com.anongram.app.features.settings.privacy.data.PrivacyRuleKey.TYPING,
            peerNorm,
            isContact
        )
        typingIdleJob?.cancel()
        if (value.isBlank()) {
            lastTypingSentMs = 0L
            com.anongram.app.features.transfer.MultiDeviceChatSyncManager.sendPeerTyping(
                targetPublicId = sessionId,
                isTyping = false
            )
        } else if (allowTyping) {
            if (now - lastTypingSentMs > 1200L) {
                lastTypingSentMs = now
                com.anongram.app.features.transfer.MultiDeviceChatSyncManager.sendPeerTyping(
                    targetPublicId = sessionId,
                    isTyping = true
                )
            }
            typingIdleJob = viewModelScope.launch {
                delay(1200L)
                lastTypingSentMs = 0L
                com.anongram.app.features.transfer.MultiDeviceChatSyncManager.sendPeerTyping(
                    targetPublicId = sessionId,
                    isTyping = false
                )
            }
        }
        draftJob?.cancel()
        draftJob = viewModelScope.launch {
            delay(400)
            persistDraft()
        }
    }

    fun appendEmoji(symbol: String) = onInputChange(_uiState.value.input + symbol)

    // --- Отправка, доставка, правки ---

    private fun canSendGroupContent(chatId: String, text: String, attachment: MessageAttachment?): Boolean {
        val groups = com.anongram.app.features.chats.group.data.DbGroupRepository
        val group = groups.groupsFlow.value[chatId] ?: return true
        val ctx = com.anongram.app.core.db.AnonGramEncryptedDb.getAppContextOrNull() ?: return false
        val vault = com.anongram.app.features.auth.data.crypto.KeystoreVault(ctx)
        if (group.deliveryDevices == "MASTER_ONLY" && !vault.isMasterDevice()) return false
        val publicId = vault.loadIdentity()?.publicId ?: return false
        if (group.members.none { it.id.equals(publicId, ignoreCase = true) }) return false
        return groups.effectivePermissionsFor(group, publicId).allowsMessage(text, attachment)
    }

    fun send() {
        val state = _uiState.value
        val text = state.input.trim()
        val editing = state.editing
        if (editing != null) {
            if (editing.attachment == null && text.isEmpty()) return
            editMessage(editing.id, text)
            return
        }
        enqueueNewText(text, clearComposer = true)
    }

    private fun enqueueNewText(
        text: String,
        clearComposer: Boolean,
        onStored: (suspend () -> Unit)? = null,
        onStoreFailure: (() -> Unit)? = null
    ): Boolean {
        if (text.isBlank() || !canSendGroupContent(sessionId, text, null)) return false
        val state = _uiState.value
        com.anongram.app.features.wallpapers.shaders.WallpaperPulseBus.emitMessage(sessionId)
        typingIdleJob?.cancel()
        lastTypingSentMs = 0L
        com.anongram.app.features.transfer.MultiDeviceChatSyncManager.sendPeerTyping(
            targetPublicId = sessionId,
            isTyping = false
        )
        val message = ChatMessage(
            id = "out_${System.nanoTime()}",
            direction = MessageDirection.OUTGOING,
            text = text,
            epochMs = System.currentTimeMillis(),
            status = MessageStatus.SENDING,
            replyToId = state.replyTo?.id,
            replyToSubIndex = state.replyToSubIndex ?: state.replyTo?.replyToSubIndex,
            linkPreview = buildLinkPreview(text)
        )
        viewModelScope.launch {
            try {
                if (clearComposer) {
                    chatsRepository.saveDraft(sessionId, "")
                    ChatDraftsRepository.instance.clearDraft(sessionId)
                }
                chatsRepository.updateLastMessage(sessionId, text, message.epochMs, null)
                repository.addMessage(sessionId, message)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                if (onStoreFailure != null) { onStoreFailure(); return@launch }
                throw e
            }
            _uiState.update { s ->
                s.copy(messages = s.messages + message, input = if(clearComposer) "" else s.input, replyTo = null, replyToSubIndex = null)
            }
            if (onStored != null) onStored()
            if (!clearComposer) persistDraft()
            if (com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[sessionId] != null) {
                com.anongram.app.core.db.AnonGramEncryptedDb.getAppContextOrNull()?.let { appCtx ->
                    val msgJson = org.json.JSONObject().apply {
                        put("id", message.id)
                        put("text", message.text)
                        put("epochMs", message.epochMs)
                        message.replyToId?.let { put("replyToId", it) }
                    }
                    com.anongram.app.features.transfer.MultiDeviceChatSyncManager.sendGroupMessage(appCtx, sessionId, msgJson)
                }
            }
            runDeliveryLifecycle(message.id)
        }
        return true
    }

    fun dispatchBackgroundAttachDrafts(
        context: android.content.Context,
        drafts: List<com.anongram.app.features.chats.attach.api.AttachmentDraft>
    ) {
        if (drafts.isEmpty()) return
        typingIdleJob?.cancel()
        lastTypingSentMs = 0L
        com.anongram.app.features.transfer.MultiDeviceChatSyncManager.sendPeerTyping(
            targetPublicId = sessionId,
            isTyping = false
        )
        val state = _uiState.value
        val replyId = state.replyTo?.id
        val replySub = state.replyToSubIndex ?: state.replyTo?.replyToSubIndex
        _uiState.update { it.copy(replyTo = null, replyToSubIndex = null) }
        com.anongram.app.features.chats.media.BackgroundMediaSendManager.sendDrafts(
            context = context,
            sessionId = sessionId,
            replyToId = replyId,
            replyToSubIndex = replySub,
            drafts = drafts,
            repository = repository,
            chatsRepository = chatsRepository
        )
    }

    fun sendAttachment(attachment: MessageAttachment, caption: String = "", keepComposerDraft: Boolean = false,
        onLocalStored: ((Boolean) -> Unit)? = null) {
        if (!canSendGroupContent(sessionId, caption, attachment)) { onLocalStored?.invoke(false); return }
        typingIdleJob?.cancel()
        lastTypingSentMs = 0L
        com.anongram.app.features.transfer.MultiDeviceChatSyncManager.sendPeerTyping(
            targetPublicId = sessionId,
            isTyping = false
        )
        val state = _uiState.value
        val message = ChatMessage(
            id = "out_${System.nanoTime()}",
            direction = MessageDirection.OUTGOING,
            text = caption,
            epochMs = System.currentTimeMillis(),
            status = MessageStatus.SENDING,
            replyToId = state.replyTo?.id,
            replyToSubIndex = state.replyToSubIndex ?: state.replyTo?.replyToSubIndex,
            attachment = attachment
        )
        viewModelScope.launch {
            try {
                if (!keepComposerDraft) {
                    chatsRepository.saveDraft(sessionId, "")
                    ChatDraftsRepository.instance.clearDraft(sessionId)
                }
                chatsRepository.updateLastMessage(sessionId, caption, message.epochMs, attachment)
                repository.addMessage(sessionId, message)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                if (onLocalStored != null) { onLocalStored(false);return@launch }
                throw e
            }
            _uiState.update { s -> s.copy(messages = s.messages + message, replyTo = null, replyToSubIndex = null) }
            onLocalStored?.invoke(true)
            if (keepComposerDraft) persistDraft()
            if (com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[sessionId] != null) {
                com.anongram.app.core.db.AnonGramEncryptedDb.getAppContextOrNull()?.let { appCtx ->
                    val payloadRaw = com.anongram.app.core.db.schema.chats.ChatsDbDao.encodeMessagePayload(message)
                    val msgJson = org.json.JSONObject().apply {
                        put("id", message.id)
                        put("text", message.text)
                        put("epochMs", message.epochMs)
                        put("payloadRaw", payloadRaw)
                        message.replyToId?.let { put("replyToId", it) }
                    }
                    com.anongram.app.features.transfer.MultiDeviceChatSyncManager.sendGroupMessage(appCtx, sessionId, msgJson)
                }
            }
            runDeliveryLifecycle(message.id)
        }
    }

    fun insertPendingAttachment(attachment: MessageAttachment, caption: String = ""): String {
        val state = _uiState.value
        val message = ChatMessage(
            id = "out_${System.nanoTime()}",
            direction = MessageDirection.OUTGOING,
            text = caption,
            epochMs = System.currentTimeMillis(),
            status = MessageStatus.SENDING,
            replyToId = state.replyTo?.id,
            replyToSubIndex = state.replyToSubIndex ?: state.replyTo?.replyToSubIndex,
            attachment = attachment
        )
        viewModelScope.launch {
            chatsRepository.saveDraft(sessionId, "")
            ChatDraftsRepository.instance.clearDraft(sessionId)
            chatsRepository.updateLastMessage(sessionId, caption, message.epochMs, attachment)
            repository.addMessage(sessionId, message, deferPersist = true)
            _uiState.update { s -> s.copy(messages = s.messages + message, replyTo = null, replyToSubIndex = null) }
        }
        return message.id
    }

    fun finishPendingAttachment(messageId: String, updatedAttachment: MessageAttachment) {
        viewModelScope.launch {
            val current = _uiState.value.messages.firstOrNull { it.id == messageId }
                ?: repository.loadMessages(sessionId).firstOrNull { it.id == messageId }
                ?: return@launch
            val updated = current.copy(attachment = updatedAttachment)
            repository.updateMessage(sessionId, updated)
            chatsRepository.updateLastMessage(sessionId, updated.text, updated.epochMs, updatedAttachment)
            _uiState.update { s ->
                s.copy(messages = s.messages.map { if (it.id == messageId) updated else it })
            }
            runDeliveryLifecycle(messageId)
        }
    }

    fun cancelPendingMediaItem(messageId: String, itemUri: String) {
        viewModelScope.launch {
            val current = _uiState.value.messages.firstOrNull { it.id == messageId } ?: return@launch
            when (val att = current.attachment) {
                is MessageAttachment.MediaAlbum -> {
                    val remaining = att.items.filterNot { it.uri == itemUri }
                    if (remaining.isEmpty()) {
                        repository.deleteMessage(sessionId, messageId)
                        _uiState.update { s -> s.copy(messages = s.messages.filterNot { it.id == messageId }) }
                    } else if (remaining.size == 1) {
                        val single = remaining[0]
                        val nextAtt = MessageAttachment.Photo(
                            label = "",
                            colorSeed = 1,
                            isVideo = single.isVideo,
                            uri = single.uri,
                            hasSpoiler = single.hasSpoiler
                        )
                        val updated = current.copy(attachment = nextAtt)
                        repository.updateMessage(sessionId, updated)
                        _uiState.update { s -> s.copy(messages = s.messages.map { if (it.id == messageId) updated else it }) }
                    } else {
                        val nextAtt = att.copy(items = remaining)
                        val updated = current.copy(attachment = nextAtt)
                        repository.updateMessage(sessionId, updated)
                        _uiState.update { s -> s.copy(messages = s.messages.map { if (it.id == messageId) updated else it }) }
                    }
                }
                else -> {
                    repository.deleteMessage(sessionId, messageId)
                    _uiState.update { s -> s.copy(messages = s.messages.filterNot { it.id == messageId }) }
                }
            }
        }
    }

    fun sendSticker(symbol: String, colorSeed: Int) =
        sendAttachment(MessageAttachment.Sticker(symbol, colorSeed))

    fun retry(messageId: String) {
        viewModelScope.launch {
            setStatus(messageId, MessageStatus.SENDING)
            val msg = _uiState.value.messages.firstOrNull { it.id == messageId }
            if (msg != null) {
                com.anongram.app.features.transfer.MultiDeviceChatSyncManager.publishMessageUpsert(
                    sessionId,
                    msg.copy(status = MessageStatus.SENDING),
                    forceRetry = true
                )
            }
            com.anongram.app.core.db.AnonGramEncryptedDb.getAppContextOrNull()?.let { ctx ->
                com.anongram.app.features.transfer.MultiDeviceChatSyncManager.flushPendingOutboxNow(ctx, forceHttp = true)
            }
            runDeliveryLifecycle(messageId)
        }
    }

    /** Реальное превью загружается асинхронно в UI через LinkPreviewFetcher. */
    private fun buildLinkPreview(text: String): LinkPreview? = null

    private suspend fun runDeliveryLifecycle(messageId: String) {
        if (sessionId.startsWith("otp_")) {
            delay(220)
            setStatus(messageId, MessageStatus.SENT)
            return
        }

        // В Dev Mode живые AI-боты (Алиса, Боб и их группа) отвечают с потоковым выводом и медиа
        if (DevAiChatEngine.isDevSession(sessionId) && DevModeStore.isEnabled()) {
            delay(220)
            setStatus(messageId, MessageStatus.SENT)
            val appCtx = DevModeStore.getAppContextOrNull() ?: return
            setStatus(messageId, MessageStatus.READ)
            _uiState.update { it.copy(isPeerTyping = true, peerActivity = "печатает…") }
            var activeDraftId: String? = null
            val committedCount = intArrayOf(0)

            DevAiChatEngine.streamResponse(
                context = appCtx,
                sessionId = sessionId,
                conversation = _uiState.value.messages,
                onStreamingMessage = { draft ->
                    _uiState.update { s ->
                        val base = if (activeDraftId != null) {
                            s.messages.filterNot { it.id == activeDraftId }
                        } else {
                            s.messages
                        }
                        activeDraftId = draft.id
                        s.copy(
                            isPeerTyping = true,
                            peerActivity = "печатает…",
                            messages = base + draft
                        )
                    }
                },
                onCommitMessage = { finalMsg ->
                    val dropDraftId = activeDraftId
                    activeDraftId = null
                    committedCount[0] = committedCount[0] + 1
                    _uiState.update { s ->
                        val withoutDraft = if (dropDraftId != null) {
                            s.messages.filterNot { it.id == dropDraftId }
                        } else {
                            s.messages
                        }
                        val nextMsgs = if (withoutDraft.any { it.id == finalMsg.id }) {
                            withoutDraft.map { if (it.id == finalMsg.id) finalMsg else it }
                        } else {
                            withoutDraft + finalMsg
                        }
                        s.copy(
                            messages = nextMsgs,
                            unreadBadge = s.unreadBadge + 1
                        )
                    }
                    repository.addMessage(sessionId, finalMsg)
                    chatsRepository.updateLastMessage(
                        sessionId = sessionId,
                        preview = finalMsg.text,
                        epochMs = finalMsg.epochMs,
                        attachment = finalMsg.attachment
                    )
                }
            )
            _uiState.update { s ->
                val cleaned = if (activeDraftId != null) {
                    s.messages.filterNot { it.id == activeDraftId }
                } else {
                    s.messages
                }
                s.copy(
                    isPeerTyping = false,
                    peerActivity = null,
                    messages = cleaned
                )
            }
            return
        }

        // Для реальных чатов: если сервер не подтвердил приём (`server_ack`) за 20с — показываем FAILED с кнопкой Retry
        // (запись при этом остаётся в PendingOutboxStore и уйдёт автоматически при появлении сети).
        viewModelScope.launch {
            if (com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[sessionId] != null &&
                com.anongram.app.features.transfer.MultiDeviceChatSyncManager.isWsReady()
            ) {
                delay(350)
                setStatus(messageId, MessageStatus.SENT)
                return@launch
            }
            delay(20_000L)
            val current = _uiState.value.messages.firstOrNull { it.id == messageId }
            if (current != null && current.status == MessageStatus.SENDING) {
                setStatus(messageId, MessageStatus.FAILED)
            }
        }
    }

    private suspend fun setStatus(messageId: String, status: MessageStatus) {
        repository.updateStatus(sessionId, messageId, status)
        _uiState.update { state ->
            state.copy(messages = state.messages.map {
                if (it.id == messageId) it.copy(status = status) else it
            })
        }
    }

    fun startEdit(message: ChatMessage, subIndex: Int? = null) {
        val resolved = message.resolveSubItem(subIndex)
        val initialVoiceDraft = resolved.attachment as? MessageAttachment.Voice
        val initialVideoDraft = resolved.attachment as? MessageAttachment.VideoCircle
        _uiState.update {
            it.copy(
                editing = resolved,
                editingSubIndex = subIndex,
                input = message.text,
                replyTo = null,
                replyToSubIndex = null,
                actionMenuFor = null,
                selection = emptySet(),
                voiceReviewDraft = initialVoiceDraft,
                videoReviewDraft = initialVideoDraft
            )
        }
    }

    /**
     * Запуск редактирования/замены 1 выбранного фото (или файла/трека) из верхней панели SelectionPanel.
     * Работает строго для 1 выбранного элемента (равноценный обмен 1 на 1).
     */
    fun startEditFromSelection() {
        val state = _uiState.value
        if (state.selection.size != 1) return
        val key = state.selection.first()
        when {
            "#photo_" in key -> {
                val msgId = key.substringBefore("#photo_")
                val idx = key.substringAfter("#photo_").toIntOrNull()
                val msg = state.messages.firstOrNull { it.id == msgId } ?: return
                startEdit(msg, idx)
            }
            "#file_" in key -> {
                val msgId = key.substringBefore("#file_")
                val idx = key.substringAfter("#file_").toIntOrNull()
                val msg = state.messages.firstOrNull { it.id == msgId } ?: return
                startEdit(msg, idx)
            }
            "#music_" in key -> {
                val msgId = key.substringBefore("#music_")
                val idx = key.substringAfter("#music_").toIntOrNull()
                val msg = state.messages.firstOrNull { it.id == msgId } ?: return
                startEdit(msg, idx)
            }
            else -> {
                val msg = state.messages.firstOrNull { it.id == key } ?: return
                val subIdx = when (val att = msg.attachment) {
                    is MessageAttachment.MediaAlbum -> if (att.items.size == 1) 0 else null
                    is MessageAttachment.FileGroup -> if (att.items.size == 1) 0 else null
                    is MessageAttachment.MusicGroup -> if (att.items.size == 1) 0 else null
                    else -> null
                }
                startEdit(msg, subIdx)
            }
        }
    }

    /**
     * Запуск ответа на 1 выбранное сообщение/элемент из верхней панели SelectionPanel.
     */
    fun startReplyFromSelection() {
        val state = _uiState.value
        if (state.selection.size != 1) return
        val key = state.selection.first()
        when {
            "#photo_" in key -> {
                val msgId = key.substringBefore("#photo_")
                val idx = key.substringAfter("#photo_").toIntOrNull()
                val msg = state.messages.firstOrNull { it.id == msgId } ?: return
                startReply(msg, idx)
            }
            "#file_" in key -> {
                val msgId = key.substringBefore("#file_")
                val idx = key.substringAfter("#file_").toIntOrNull()
                val msg = state.messages.firstOrNull { it.id == msgId } ?: return
                startReply(msg, idx)
            }
            "#music_" in key -> {
                val msgId = key.substringBefore("#music_")
                val idx = key.substringAfter("#music_").toIntOrNull()
                val msg = state.messages.firstOrNull { it.id == msgId } ?: return
                startReply(msg, idx)
            }
            else -> {
                val msg = state.messages.firstOrNull { it.id == key } ?: return
                startReply(msg, null)
            }
        }
        clearSelection()
    }

    /**
     * Строго равноценная замена (транзакция 1 на 1):
     * 1 старое вложение (или 1 конкретная ячейка в альбоме/группе) заменяется ровно на 1 новое.
     * Замена сразу фиксируется и режим редактирования закрывается (без двойного подтверждения).
     */
    fun replaceEditingAttachment(newSingleAttachment: MessageAttachment, newCaption: String? = null) {
        val state = _uiState.value
        val editing = state.editing ?: return
        val subIndex = state.editingSubIndex
        val orig = state.messages.firstOrNull { it.id == editing.id } ?: return

        val updatedOrigAttachment: MessageAttachment = when (val origAtt = orig.attachment) {
            is MessageAttachment.MediaAlbum -> {
                val targetIdx = (subIndex ?: 0).coerceIn(0, (origAtt.items.size - 1).coerceAtLeast(0))
                val newAlbumItem = when (newSingleAttachment) {
                    is MessageAttachment.Photo -> MessageAttachment.AlbumMediaItem(
                        uri = newSingleAttachment.uri ?: "",
                        isVideo = newSingleAttachment.isVideo,
                        hasSpoiler = newSingleAttachment.hasSpoiler
                    )
                    is MessageAttachment.File -> MessageAttachment.AlbumMediaItem(
                        uri = newSingleAttachment.uri ?: "",
                        isVideo = false,
                        hasSpoiler = false
                    )
                    else -> origAtt.items.getOrNull(targetIdx) ?: return
                }
                val newItems = origAtt.items.toMutableList().apply {
                    if (targetIdx in indices) set(targetIdx, newAlbumItem)
                }
                origAtt.copy(items = newItems)
            }
            is MessageAttachment.FileGroup -> {
                val targetIdx = (subIndex ?: 0).coerceIn(0, (origAtt.items.size - 1).coerceAtLeast(0))
                val newFileItem = newSingleAttachment as? MessageAttachment.File ?: return
                val newItems = origAtt.items.toMutableList().apply {
                    if (targetIdx in indices) set(targetIdx, newFileItem)
                }
                origAtt.copy(items = newItems)
            }
            is MessageAttachment.MusicGroup -> {
                val targetIdx = (subIndex ?: 0).coerceIn(0, (origAtt.items.size - 1).coerceAtLeast(0))
                val newMusicItem = newSingleAttachment as? MessageAttachment.Music ?: return
                val newItems = origAtt.items.toMutableList().apply {
                    if (targetIdx in indices) set(targetIdx, newMusicItem)
                }
                origAtt.copy(items = newItems)
            }
            else -> newSingleAttachment
        }

        val isAttachmentChanged = updatedOrigAttachment != orig.attachment
        val newText = (newCaption ?: state.input).trim()
        val isTextChanged = newText != orig.text
        val isEditedNow = orig.isEdited || isAttachmentChanged || isTextChanged
        val finalUpdatedText = if (isTextChanged) newText else orig.text

        viewModelScope.launch {
            val updatedMsg = orig.copy(
                attachment = updatedOrigAttachment,
                text = finalUpdatedText,
                isEdited = isEditedNow
            )
            repository.updateMessage(sessionId, updatedMsg)
            _uiState.update { s ->
                s.copy(
                    messages = s.messages.map { if (it.id == orig.id) updatedMsg else it },
                    editing = null,
                    editingSubIndex = null,
                    input = ""
                )
            }
        }
    }

    fun openVoiceEditTrim() {
        val voice = _uiState.value.editing?.attachment as? MessageAttachment.Voice ?: return
        _uiState.update { it.copy(voiceReviewDraft = voice) }
    }

    fun openVideoEditTrim() {
        val vc = _uiState.value.editing?.attachment as? MessageAttachment.VideoCircle ?: return
        _uiState.update { it.copy(videoReviewDraft = vc) }
    }

    fun cancelEdit() {
        _uiState.update {
            it.copy(
                editing = null,
                editingSubIndex = null,
                input = "",
                voiceReviewDraft = null,
                videoReviewDraft = null
            )
        }
    }

    private fun editMessage(messageId: String, newText: String) {
        viewModelScope.launch {
            val orig = _uiState.value.messages.firstOrNull { it.id == messageId } ?: return@launch
            val isChanged = newText != orig.text
            val isEditedNow = orig.isEdited || isChanged
            val edited = orig.copy(text = newText, isEdited = isEditedNow)
            repository.updateMessage(sessionId, edited)
            _uiState.update { s ->
                s.copy(
                    messages = s.messages.map { if (it.id == messageId) edited else it },
                    editing = null,
                    editingSubIndex = null,
                    input = ""
                )
            }
            if (isChanged && com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[sessionId] != null) {
                com.anongram.app.core.db.AnonGramEncryptedDb.getAppContextOrNull()?.let { appCtx ->
                    com.anongram.app.features.chats.group.data.GroupRemoteApi.logRecentAction(
                        appCtx, sessionId, "MESSAGES", "MSG_EDITED", messageId
                    )
                }
            }
        }
    }

    // --- Ответ свайпом / из меню ---

    fun startReply(message: ChatMessage, subIndex: Int? = null) {
        val effectiveSubIndex = subIndex ?: message.replyToSubIndex
        val resolved = message.resolveSubItem(effectiveSubIndex)
        _uiState.update {
            it.copy(
                replyTo = resolved,
                replyToSubIndex = effectiveSubIndex,
                editing = null,
                editingSubIndex = null,
                actionMenuFor = null
            )
        }
        persistDraft()
    }

    fun cancelReply() {
        _uiState.update { it.copy(replyTo = null, replyToSubIndex = null) }
        persistDraft()
    }

    // --- Меню действий с сообщением (долгий тап) ---

    fun openActionMenu(message: ChatMessage) =
        _uiState.update { it.copy(actionMenuFor = message) }

    fun closeActionMenu() = _uiState.update { it.copy(actionMenuFor = null) }

    // --- Реакции (шаг 11) ---

    fun toggleReaction(messageId: String, emoji: String) {
        viewModelScope.launch {
            val updated = _uiState.value.messages.firstOrNull { it.id == messageId }
                ?: return@launch
            val (reactions, my) = if (updated.myReaction == emoji) {
                val remaining = updated.reactions[emoji]?.minus(1) ?: 0
                val map = updated.reactions.toMutableMap()
                if (remaining <= 0) map.remove(emoji) else map[emoji] = remaining
                map to null
            } else {
                val map = updated.reactions.toMutableMap()
                updated.myReaction?.let { old ->
                    val oldCount = (map[old] ?: 1) - 1
                    if (oldCount <= 0) map.remove(old) else map[old] = oldCount
                }
                map[emoji] = (map[emoji] ?: 0) + 1
                map to emoji
            }
            val next = updated.copy(reactions = reactions, myReaction = my)
            repository.updateMessage(sessionId, next)
            _uiState.update { s ->
                s.copy(messages = s.messages.map { if (it.id == messageId) next else it })
            }
        }
    }

    // --- Закреплённое сообщение (шаг 12) ---

    private fun canChangePins(): Boolean {
        val groups = com.anongram.app.features.chats.group.data.DbGroupRepository
        val group = groups.groupsFlow.value[sessionId] ?: return true
        val context = com.anongram.app.core.db.AnonGramEncryptedDb.getAppContextOrNull() ?: return false
        val actor = com.anongram.app.features.auth.data.crypto.KeystoreVault(context).loadIdentity()?.publicId ?: return false
        return group.members.any { it.id.equals(actor, ignoreCase = true) } &&
            groups.effectivePermissionsFor(group, actor).pinMessages
    }

    fun togglePinMessage(messageId: String) {
        if (_uiState.value.pinnedIds.contains(messageId)) {
            unpinMessage(messageId)
        } else {
            pinMessage(messageId)
        }
    }

    fun pinMessage(messageId: String) {
        if (!canChangePins()) return
        val state = _uiState.value
        if (!state.pinnedIds.contains(messageId) && state.pinnedIds.size >= MAX_PINNED_LIMIT) {
            showLimitWarning("Нельзя закрепить больше 99 сообщений. Достигнут лимит")
            _uiState.update { it.copy(actionMenuFor = null) }
            return
        }
        var nextPinned = emptyList<String>()
        _uiState.update { s ->
            val pinned = s.pinnedIds.toMutableList()
            if (!pinned.contains(messageId)) pinned.add(messageId)
            nextPinned = pinned
            s.copy(
                pinnedIds = pinned,
                pinnedId = messageId,
                pinnedIndex = pinned.indexOf(messageId).coerceAtLeast(0),
                actionMenuFor = null
            )
        }
        persistAndSyncPinned(nextPinned)
        if (com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[sessionId] != null) {
            com.anongram.app.core.db.AnonGramEncryptedDb.getAppContextOrNull()?.let { appCtx ->
                viewModelScope.launch {
                    com.anongram.app.features.chats.group.data.GroupRemoteApi.logRecentAction(
                        appCtx, sessionId, "MESSAGES", "MSG_PINNED", messageId
                    )
                }
            }
        }
    }

    fun unpinMessage(messageId: String) {
        if (!canChangePins()) return
        var nextPinned = emptyList<String>()
        _uiState.update { state ->
            val pinned = state.pinnedIds.filter { it != messageId }
            nextPinned = pinned
            val nextIndex = state.pinnedIndex.coerceAtMost((pinned.size - 1).coerceAtLeast(0))
            state.copy(
                pinnedIds = pinned,
                pinnedId = pinned.getOrNull(nextIndex) ?: pinned.lastOrNull(),
                pinnedIndex = nextIndex
            )
        }
        persistAndSyncPinned(nextPinned)
        if (com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[sessionId] != null) {
            com.anongram.app.core.db.AnonGramEncryptedDb.getAppContextOrNull()?.let { appCtx ->
                viewModelScope.launch {
                    com.anongram.app.features.chats.group.data.GroupRemoteApi.logRecentAction(
                        appCtx, sessionId, "MESSAGES", "MSG_PINNED", messageId
                    )
                }
            }
        }
    }

    fun unpinAllMessages() {
        if (!canChangePins()) return
        _uiState.update { it.copy(pinnedIds = emptyList(), pinnedId = null, pinnedIndex = 0, isPinnedMessagesScreenOpen = false) }
        persistAndSyncPinned(emptyList())
    }

    private fun persistAndSyncPinned(pinnedIds: List<String>) {
        com.anongram.app.core.db.schema.chats.ChatsDbDao.savePinnedMessageIds(
            sessionId,
            pinnedIds,
            notify = false
        )
        com.anongram.app.features.transfer.MultiDeviceChatSyncManager.publishChatPinSync(
            chatId = sessionId,
            pinnedIds = pinnedIds
        )
    }

    fun cycleNextPinnedMessage(): String? {
        val state = _uiState.value
        if (state.pinnedIds.isEmpty()) return null
        val nextIndex = (state.pinnedIndex + 1) % state.pinnedIds.size
        val nextId = state.pinnedIds[nextIndex]
        _uiState.update { it.copy(pinnedIndex = nextIndex, pinnedId = nextId) }
        return nextId
    }

    fun showLimitWarning(message: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(limitWarning = message) }
            delay(2800)
            _uiState.update { if (it.limitWarning == message) it.copy(limitWarning = null) else it }
        }
    }

    fun dismissLimitWarning() {
        _uiState.update { it.copy(limitWarning = null) }
    }

    fun triggerDemoPinnedLimitWarning() {
        showLimitWarning("Нельзя закрепить больше 99 сообщений. Достигнут лимит")
    }

    fun openPinnedMessages() = _uiState.update { it.copy(isPinnedMessagesScreenOpen = true) }

    fun closePinnedMessages() = _uiState.update { it.copy(isPinnedMessagesScreenOpen = false) }

    // --- Режим выделения (шаг 10 + поштучный выбор элементов внутри альбома, группы файлов или музыки) ---

    fun enterSelection(messageId: String) =
        _uiState.update { it.copy(selection = setOf(messageId), actionMenuFor = null) }

    fun toggleSelection(messageId: String) {
        val msg = _uiState.value.messages.firstOrNull { it.id == messageId }
        when (val att = msg?.attachment) {
            is MessageAttachment.MediaAlbum -> {
                toggleWholeGroupSelection(messageId, "photo", att.items.size)
                return
            }
            is MessageAttachment.FileGroup -> {
                toggleWholeGroupSelection(messageId, "file", att.items.size)
                return
            }
            is MessageAttachment.MusicGroup -> {
                toggleWholeGroupSelection(messageId, "music", att.items.size)
                return
            }
            else -> Unit
        }
        _uiState.update { state ->
            val next = state.selection.toMutableSet()
            if (!next.add(messageId)) {
                next.remove(messageId)
            } else if (next.size > 100) {
                return@update state
            }
            state.copy(selection = next)
        }
    }

    /** Поштучный выбор конкретного фото внутри альбома */
    fun toggleAlbumPhotoSelection(messageId: String, photoIndex: Int, totalPhotos: Int) =
        toggleGroupItemSelection(messageId, "photo", photoIndex, totalPhotos)

    /** Поштучный выбор конкретного файла внутри группы файлов */
    fun toggleFileGroupItemSelection(messageId: String, fileIndex: Int, totalFiles: Int) =
        toggleGroupItemSelection(messageId, "file", fileIndex, totalFiles)

    /** Поштучный выбор конкретного трека внутри группы музыки */
    fun toggleMusicGroupItemSelection(messageId: String, musicIndex: Int, totalTracks: Int) =
        toggleGroupItemSelection(messageId, "music", musicIndex, totalTracks)

    fun toggleGroupItemSelection(messageId: String, prefix: String, itemIndex: Int, totalItems: Int) {
        _uiState.update { state ->
            val next = state.selection.toMutableSet()
            if (next.remove(messageId)) {
                for (i in 0 until totalItems) {
                    next.add("${messageId}#${prefix}_$i")
                }
            }
            val key = "${messageId}#${prefix}_$itemIndex"
            if (!next.add(key)) {
                next.remove(key)
            } else if (next.size > 100) {
                return@update state
            }
            state.copy(selection = next, actionMenuFor = null)
        }
    }

    /** Переключение выбора всех фото альбома целиком (по кружку слева от пузыря) */
    fun toggleWholeAlbumSelection(messageId: String, totalPhotos: Int) =
        toggleWholeGroupSelection(messageId, "photo", totalPhotos)

    fun toggleWholeGroupSelection(messageId: String, prefix: String, totalItems: Int) {
        _uiState.update { state ->
            val next = state.selection.toMutableSet()
            val itemKeys = (0 until totalItems).map { "${messageId}#${prefix}_$it" }
            val allSelected = (messageId in next) || itemKeys.all { it in next }
            next.remove(messageId)
            if (allSelected) {
                next.removeAll(itemKeys.toSet())
            } else {
                for (k in itemKeys) {
                    if (next.size < 100) next.add(k)
                }
            }
            state.copy(selection = next, actionMenuFor = null)
        }
    }

    fun setSavedTags(messageId: String, tags: Set<String>) {
        if (sessionId != SAVED_CHAT_ID) return
        viewModelScope.launch {
            val message = _uiState.value.messages.firstOrNull { it.id == messageId } ?: return@launch
            val updated = message.copy(savedTags = tags.map { it.trim() }.filter { it.isNotBlank() }.take(20).toSet())
            repository.updateMessage(sessionId, updated)
            _uiState.update { state -> state.copy(messages = state.messages.map { if (it.id == messageId) updated else it }) }
        }
    }

    fun clearSelection() = _uiState.update { it.copy(selection = emptySet()) }

    fun replaceSelection(newSelection: Set<String>) {
        _uiState.update { it.copy(selection = newSelection, actionMenuFor = null) }
    }

    private fun initialOutgoingStatus(targetChatId: String): MessageStatus =
        if (!DevAiChatEngine.isDevSession(targetChatId) && targetChatId != "0" && !targetChatId.startsWith("otp_")) {
            MessageStatus.SENDING
        } else {
            MessageStatus.SENT
        }

    // --- Пересылка (в выбранный чат или «Избранное») ---

    fun sendForwardedMessages(
        messages: List<ChatMessage>,
        sourceSession: IChatSession? = null,
        sourceKeys: List<String> = emptyList()
    ) {
        if (messages.isEmpty()) return
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val initialStatus = initialOutgoingStatus(sessionId)
            val copies = messages.mapIndexedNotNull { index, original ->
                if (!canSendGroupContent(sessionId, original.text, original.attachment)) return@mapIndexedNotNull null
                val origin = if (sessionId == SAVED_CHAT_ID) {
                    sourceSession?.let { SavedOrigin.from(it, original, sourceKeys.getOrNull(index)) } ?: original.savedOrigin
                } else null
                val base = if (sessionId == SAVED_CHAT_ID) original else original.withoutSavedOrigin()
                base.copy(
                    id = if (sessionId == SAVED_CHAT_ID) "saved_${java.util.UUID.randomUUID()}" else "fwd_${System.nanoTime()}_${original.id}",
                    savedOrigin = origin,
                    direction = MessageDirection.OUTGOING,
                    epochMs = now,
                    status = initialStatus,
                    forwardedFrom = null,
                    reactions = emptyMap(),
                    myReaction = null,
                    isUnread = false,
                    replyToId = null,
                    replyToSubIndex = null
                )
            }
            copies.forEach { repository.addMessage(sessionId, it) }
            _uiState.update { it.copy(messages = it.messages + copies) }
        }
    }

    fun sendContactToChats(
        targetSessionIds: List<String>,
        name: String,
        fingerprint: String,
        comment: String = ""
    ) {
        if (targetSessionIds.isEmpty()) return
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val contactMsg = ChatMessage(
                id = "contact_${System.nanoTime()}",
                direction = MessageDirection.OUTGOING,
                text = comment,
                epochMs = now,
                status = MessageStatus.SENDING,
                attachment = MessageAttachment.Contact(
                    name = name,
                    fingerprint = fingerprint
                )
            )
            targetSessionIds.forEach { targetId ->
                val perTargetMsg = contactMsg.copy(
                    id = "contact_${System.nanoTime()}_$targetId",
                    status = initialOutgoingStatus(targetId)
                )
                if (!canSendGroupContent(targetId, perTargetMsg.text, perTargetMsg.attachment)) return@forEach
                repository.addMessage(targetId, perTargetMsg)
                if (targetId == sessionId) {
                    _uiState.update { it.copy(messages = it.messages + perTargetMsg) }
                }
            }
        }
    }

    fun forwardMessages(messageIds: Collection<String>, authorName: String) {
        forwardMessagesToTargetChat(sessionId, messageIds, authorName)
    }

    fun forwardMessagesToTargetChat(
        targetSessionId: String,
        messageIds: Collection<String>,
        authorName: String,
        onDone: () -> Unit = {}
    ) {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val fullIds = messageIds.filter { "#" !in it }.toSet()

            fun parseSubIndices(prefix: String): Map<String, List<Int>> =
                messageIds
                    .filter { "#${prefix}_" in it }
                    .mapNotNull { key ->
                        val parts = key.split("#${prefix}_")
                        val mId = parts.getOrNull(0) ?: return@mapNotNull null
                        val idx = parts.getOrNull(1)?.toIntOrNull() ?: return@mapNotNull null
                        mId to idx
                    }
                    .groupBy({ it.first }, { it.second })

            val photoIndicesByMsgId = parseSubIndices("photo")
            val fileIndicesByMsgId = parseSubIndices("file")
            val musicIndicesByMsgId = parseSubIndices("music")

            val copies = mutableListOf<ChatMessage>()
            val initialStatus = initialOutgoingStatus(targetSessionId)
            for (original in _uiState.value.messages) {
                // AnonGram — полная анонимность пересылки (сообщение отправляется от себя без отметки автора)
                val fwdAuthor: String? = null
                if (original.id in fullIds) {
                    copies.add(
                        original.copy(
                            id = "fwd_${System.nanoTime()}_${original.id}",
                            direction = MessageDirection.OUTGOING,
                            epochMs = now,
                            status = initialStatus,
                            forwardedFrom = fwdAuthor,
                            reactions = emptyMap(),
                            myReaction = null,
                            isUnread = false,
                            replyToId = null
                        )
                    )
                } else if (original.id in photoIndicesByMsgId) {
                    val selectedIndices = photoIndicesByMsgId[original.id].orEmpty().toSet()
                    val album = original.attachment as? MessageAttachment.MediaAlbum
                    if (album != null) {
                        val chosenItems = album.items.filterIndexed { idx, _ -> idx in selectedIndices }
                        if (chosenItems.size == 1) {
                            val item = chosenItems[0]
                            copies.add(
                                original.copy(
                                    id = "fwd_${System.nanoTime()}_${original.id}",
                                    direction = MessageDirection.OUTGOING,
                                    epochMs = now,
                                    status = initialStatus,
                                    forwardedFrom = fwdAuthor,
                                    attachment = MessageAttachment.Photo(
                                        label = "",
                                        colorSeed = 1,
                                        isVideo = item.isVideo,
                                        uri = item.uri,
                                        hasSpoiler = item.hasSpoiler
                                    ),
                                    reactions = emptyMap(),
                                    myReaction = null,
                                    isUnread = false,
                                    replyToId = null
                                )
                            )
                        } else if (chosenItems.size > 1) {
                            copies.add(
                                original.copy(
                                    id = "fwd_${System.nanoTime()}_${original.id}",
                                    direction = MessageDirection.OUTGOING,
                                    epochMs = now,
                                    status = initialStatus,
                                    forwardedFrom = fwdAuthor,
                                    attachment = album.copy(
                                        items = chosenItems,
                                        hasSpoiler = chosenItems.any { it.hasSpoiler }
                                    ),
                                    reactions = emptyMap(),
                                    myReaction = null,
                                    isUnread = false,
                                    replyToId = null
                                )
                            )
                        }
                    }
                } else if (original.id in fileIndicesByMsgId) {
                    val selectedIndices = fileIndicesByMsgId[original.id].orEmpty().toSet()
                    val fg = original.attachment as? MessageAttachment.FileGroup
                    if (fg != null) {
                        val chosenItems = fg.items.filterIndexed { idx, _ -> idx in selectedIndices }
                        if (chosenItems.size == 1) {
                            copies.add(
                                original.copy(
                                    id = "fwd_${System.nanoTime()}_${original.id}",
                                    direction = MessageDirection.OUTGOING,
                                    epochMs = now,
                                    status = initialStatus,
                                    forwardedFrom = fwdAuthor,
                                    attachment = chosenItems[0],
                                    reactions = emptyMap(),
                                    myReaction = null,
                                    isUnread = false,
                                    replyToId = null
                                )
                            )
                        } else if (chosenItems.size > 1) {
                            copies.add(
                                original.copy(
                                    id = "fwd_${System.nanoTime()}_${original.id}",
                                    direction = MessageDirection.OUTGOING,
                                    epochMs = now,
                                    status = initialStatus,
                                    forwardedFrom = fwdAuthor,
                                    attachment = MessageAttachment.FileGroup(chosenItems),
                                    reactions = emptyMap(),
                                    myReaction = null,
                                    isUnread = false,
                                    replyToId = null
                                )
                            )
                        }
                    }
                } else if (original.id in musicIndicesByMsgId) {
                    val selectedIndices = musicIndicesByMsgId[original.id].orEmpty().toSet()
                    val mg = original.attachment as? MessageAttachment.MusicGroup
                    if (mg != null) {
                        val chosenItems = mg.items.filterIndexed { idx, _ -> idx in selectedIndices }
                        if (chosenItems.size == 1) {
                            copies.add(
                                original.copy(
                                    id = "fwd_${System.nanoTime()}_${original.id}",
                                    direction = MessageDirection.OUTGOING,
                                    epochMs = now,
                                    status = initialStatus,
                                    forwardedFrom = fwdAuthor,
                                    attachment = chosenItems[0],
                                    reactions = emptyMap(),
                                    myReaction = null,
                                    isUnread = false,
                                    replyToId = null
                                )
                            )
                        } else if (chosenItems.size > 1) {
                            copies.add(
                                original.copy(
                                    id = "fwd_${System.nanoTime()}_${original.id}",
                                    direction = MessageDirection.OUTGOING,
                                    epochMs = now,
                                    status = initialStatus,
                                    forwardedFrom = fwdAuthor,
                                    attachment = MessageAttachment.MusicGroup(chosenItems),
                                    reactions = emptyMap(),
                                    myReaction = null,
                                    isUnread = false,
                                    replyToId = null
                                )
                            )
                        }
                    }
                }
            }

            // Гарантируем, что история целевого чата инициализирована перед добавлением
            repository.loadMessages(targetSessionId)
            for (copy in copies) {
                repository.addMessage(targetSessionId, if (targetSessionId == SAVED_CHAT_ID) copy else copy.withoutSavedOrigin())
            }
            if (targetSessionId == sessionId) {
                _uiState.update { s ->
                    s.copy(messages = s.messages + copies, selection = emptySet(), actionMenuFor = null)
                }
            } else {
                _uiState.update { s ->
                    s.copy(selection = emptySet(), actionMenuFor = null)
                }
            }
            onDone()
        }
    }

    // --- Удаление (у меня / у всех, включая удаление отдельных элементов из альбома/группы файлов/музыки) ---

    fun requestDelete(messageIds: List<String>) =
        _uiState.update { it.copy(deleteDialogFor = messageIds, actionMenuFor = null) }

    private suspend fun moderateGroupDeletion(ids: Collection<String>, forEveryone: Boolean): Boolean? {
        if (!forEveryone) return null
        val context = com.anongram.app.core.db.AnonGramEncryptedDb.getAppContextOrNull() ?: return null
        val groups = com.anongram.app.features.chats.group.data.DbGroupRepository
        val group = groups.groupsFlow.value[sessionId] ?: return null
        val self = com.anongram.app.features.auth.data.crypto.KeystoreVault(context).loadIdentity()?.publicId.orEmpty()
        if (!groups.effectivePermissionsFor(group, self).moderateMessages) return null
        val validIds = ids.isNotEmpty() && ids.size <= 100 && ids.none { '#' in it }
        if (validIds && groups.moderateGroupMessages(sessionId, ids.toList()).isSuccess) return true
        val strings = com.anongram.app.features.chats.group.i18n.GroupI18n.forLanguage(
            com.anongram.app.core.i18n.LanguageSettingsStore.language.value
        )
        android.widget.Toast.makeText(context, strings.groupModerationDeleteFailed, android.widget.Toast.LENGTH_SHORT).show()
        return false
    }

    fun confirmDelete(forEveryone: Boolean) {
        val targets = _uiState.value.deleteDialogFor ?: return
        viewModelScope.launch {
            val moderated = moderateGroupDeletion(targets, forEveryone)
            if (moderated == false) return@launch
            val syncForEveryone = forEveryone && moderated != true
            val fullDeleteIds = targets.filter { "#" !in it }.toMutableSet()

            fun parseDeleteSubIndices(prefix: String): Map<String, List<Int>> =
                targets
                    .filter { "#${prefix}_" in it }
                    .mapNotNull { key ->
                        val parts = key.split("#${prefix}_")
                        val mId = parts.getOrNull(0) ?: return@mapNotNull null
                        val idx = parts.getOrNull(1)?.toIntOrNull() ?: return@mapNotNull null
                        mId to idx
                    }
                    .groupBy({ it.first }, { it.second })

            val photoDeletesByMsgId = parseDeleteSubIndices("photo")
            val fileDeletesByMsgId = parseDeleteSubIndices("file")
            val musicDeletesByMsgId = parseDeleteSubIndices("music")

            val updatedMessages = mutableListOf<ChatMessage>()
            for (msg in _uiState.value.messages) {
                if (msg.id in fullDeleteIds) {
                    repository.deleteMessage(sessionId, msg.id, syncForEveryone)
                    continue
                }
                val photoIndicesToDelete = photoDeletesByMsgId[msg.id]?.toSet()
                val fileIndicesToDelete = fileDeletesByMsgId[msg.id]?.toSet()
                val musicIndicesToDelete = musicDeletesByMsgId[msg.id]?.toSet()

                when (val att = msg.attachment) {
                    is MessageAttachment.MediaAlbum -> {
                        if (photoIndicesToDelete != null) {
                            val remaining = att.items.filterIndexed { idx, _ -> idx !in photoIndicesToDelete }
                            when {
                                remaining.isEmpty() -> {
                                    fullDeleteIds.add(msg.id)
                                    repository.deleteMessage(sessionId, msg.id, syncForEveryone)
                                }
                                remaining.size == 1 -> {
                                    val single = remaining[0]
                                    val modified = msg.copy(
                                        attachment = MessageAttachment.Photo(
                                            label = "",
                                            colorSeed = 1,
                                            isVideo = single.isVideo,
                                            uri = single.uri,
                                            hasSpoiler = single.hasSpoiler
                                        )
                                    )
                                    repository.updateMessage(sessionId, modified)
                                    updatedMessages.add(modified)
                                }
                                else -> {
                                    val modified = msg.copy(
                                        attachment = att.copy(
                                            items = remaining,
                                            hasSpoiler = remaining.any { it.hasSpoiler }
                                        )
                                    )
                                    repository.updateMessage(sessionId, modified)
                                    updatedMessages.add(modified)
                                }
                            }
                        } else {
                            updatedMessages.add(msg)
                        }
                    }
                    is MessageAttachment.FileGroup -> {
                        if (fileIndicesToDelete != null) {
                            val remaining = att.items.filterIndexed { idx, _ -> idx !in fileIndicesToDelete }
                            when {
                                remaining.isEmpty() -> {
                                    fullDeleteIds.add(msg.id)
                                    repository.deleteMessage(sessionId, msg.id, syncForEveryone)
                                }
                                remaining.size == 1 -> {
                                    val modified = msg.copy(attachment = remaining[0])
                                    repository.updateMessage(sessionId, modified)
                                    updatedMessages.add(modified)
                                }
                                else -> {
                                    val modified = msg.copy(attachment = MessageAttachment.FileGroup(remaining))
                                    repository.updateMessage(sessionId, modified)
                                    updatedMessages.add(modified)
                                }
                            }
                        } else {
                            updatedMessages.add(msg)
                        }
                    }
                    is MessageAttachment.MusicGroup -> {
                        if (musicIndicesToDelete != null) {
                            val remaining = att.items.filterIndexed { idx, _ -> idx !in musicIndicesToDelete }
                            when {
                                remaining.isEmpty() -> {
                                    fullDeleteIds.add(msg.id)
                                    repository.deleteMessage(sessionId, msg.id, syncForEveryone)
                                }
                                remaining.size == 1 -> {
                                    val modified = msg.copy(attachment = remaining[0])
                                    repository.updateMessage(sessionId, modified)
                                    updatedMessages.add(modified)
                                }
                                else -> {
                                    val modified = msg.copy(attachment = MessageAttachment.MusicGroup(remaining))
                                    repository.updateMessage(sessionId, modified)
                                    updatedMessages.add(modified)
                                }
                            }
                        } else {
                            updatedMessages.add(msg)
                        }
                    }
                    else -> {
                        updatedMessages.add(msg)
                    }
                }
            }

            var remainingPinned: List<String>? = null
            _uiState.update { state ->
                val filteredPinned = state.pinnedIds.filterNot { it in fullDeleteIds }
                if (filteredPinned != state.pinnedIds) remainingPinned = filteredPinned
                val nextIdx = state.pinnedIndex.coerceAtMost((filteredPinned.size - 1).coerceAtLeast(0))
                state.copy(
                    messages = updatedMessages,
                    deleteDialogFor = null,
                    selection = emptySet(),
                    pinnedIds = filteredPinned,
                    pinnedId = state.pinnedId?.takeUnless { it in fullDeleteIds } ?: filteredPinned.getOrNull(nextIdx),
                    pinnedIndex = nextIdx
                )
            }
            remainingPinned?.let {
                if (sessionId == SAVED_CHAT_ID) persistAndSyncPinned(it)
                else com.anongram.app.core.db.schema.chats.ChatsDbDao.savePinnedMessageIds(sessionId, it, notify = false)
            }
            if (syncForEveryone && com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[sessionId] != null) {
                com.anongram.app.core.db.AnonGramEncryptedDb.getAppContextOrNull()?.let { appCtx ->
                    com.anongram.app.features.chats.group.data.GroupRemoteApi.logRecentAction(
                        appCtx, sessionId, "MESSAGES", "MSG_DELETED", "${fullDeleteIds.size}"
                    )
                }
            }
        }
    }

    fun dismissDeleteDialog() =
        _uiState.update { it.copy(deleteDialogFor = null) }

    fun deleteMessages(ids: Collection<String>, forEveryone: Boolean = false) {
        if (ids.isEmpty()) return
        val idSet = ids.toSet()
        viewModelScope.launch {
            val moderated = moderateGroupDeletion(idSet, forEveryone)
            if (moderated == false) return@launch
            val syncForEveryone = forEveryone && moderated != true
            val groupInfo = com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[sessionId]
            val deletedIncomingTargets = _uiState.value.messages
                .filter { it.id in idSet && it.direction == MessageDirection.INCOMING && !it.isSystemEvent }
                .mapNotNull { it.senderName?.takeIf { n -> n.isNotBlank() } }
                .distinct()
            idSet.forEach { messageId ->
                repository.deleteMessage(sessionId, messageId, syncForEveryone)
            }
            if (groupInfo != null && syncForEveryone && deletedIncomingTargets.isNotEmpty()) {
                com.anongram.app.core.db.AnonGramEncryptedDb.getAppContextOrNull()?.let { appCtx ->
                    com.anongram.app.features.transfer.MultiDeviceChatSyncManager.sendGroupServiceEvent(
                        context = appCtx,
                        groupId = sessionId,
                        serviceAction = "MSG_DELETED_ADMIN",
                        targetName = deletedIncomingTargets.first()
                    )
                }
            }
            var remainingPinned: List<String>? = null
            _uiState.update { state ->
                val filteredPinned = state.pinnedIds.filterNot { it in idSet }
                if (filteredPinned != state.pinnedIds) remainingPinned = filteredPinned
                val nextIdx = state.pinnedIndex.coerceAtMost((filteredPinned.size - 1).coerceAtLeast(0))
                state.copy(
                    messages = state.messages.filterNot { it.id in idSet },
                    deleteDialogFor = null,
                    selection = state.selection - idSet,
                    pinnedIds = filteredPinned,
                    pinnedId = state.pinnedId?.takeUnless { it in idSet } ?: filteredPinned.getOrNull(nextIdx),
                    pinnedIndex = nextIdx
                )
            }
            remainingPinned?.let {
                if (sessionId == SAVED_CHAT_ID) persistAndSyncPinned(it)
                else com.anongram.app.core.db.schema.chats.ChatsDbDao.savePinnedMessageIds(sessionId, it, notify = false)
            }
            if (com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[sessionId] != null) {
                com.anongram.app.core.db.AnonGramEncryptedDb.getAppContextOrNull()?.let { appCtx ->
                    com.anongram.app.features.chats.group.data.GroupRemoteApi.logRecentAction(
                        appCtx, sessionId, "MESSAGES", "MSG_DELETED", "${idSet.size}"
                    )
                }
            }
        }
    }

    // --- История и удаление чата ---

    fun clearHistory(forEveryone: Boolean = false) {
        viewModelScope.launch {
            repository.clearHistory(sessionId, forEveryone && sessionId != SAVED_CHAT_ID)
            if (sessionId == SAVED_CHAT_ID) persistAndSyncPinned(emptyList())
            _uiState.update {
                it.copy(messages = emptyList(), pinnedIds = emptyList(), pinnedId = null, pinnedIndex = 0, firstUnreadId = null, unreadBadge = 0)
            }
        }
    }

    fun deleteChat(forEveryone: Boolean = false) {
        voiceRecorder.cancel()
        liveTranscription.cancel()
        viewModelScope.launch {
            voiceContext()?.let { ctx -> withContext(Dispatchers.IO) {
                VoiceCaptureDraftStore.delete(ctx,sessionId,voiceAccountScope)
                VoiceCaptureDraftStore.delete(ctx,pendingVoiceDraftKey,voiceAccountScope)
                wipeVoiceFile(transientVoiceReview?.file)
            } }
            localVoiceCaptureDraft=null;pendingVoiceDraft=null;transientVoiceReview=null
            _uiState.update{it.copy(voiceReviewDraft=null,recording=RecordingState())}
            val now = System.currentTimeMillis()
            if (sessionId != "0") {
                if (com.anongram.app.features.chats.group.data.DbGroupRepository.isGroup(sessionId)) {
                    com.anongram.app.features.chats.group.data.DbGroupRepository.deleteOrLeaveGroup(sessionId)
                }
                com.anongram.app.core.db.schema.chats.ChatsDbDao.markChatClearedBefore(sessionId, now)
                com.anongram.app.core.db.schema.chats.ChatsDbDao.deleteChatCompletely(sessionId)
                com.anongram.app.features.transfer.MultiDeviceChatSyncManager.publishChatDelete(
                    sessionId,
                    now,
                    forEveryone
                )
            } else {
                repository.clearHistory(sessionId, forEveryone)
            }
            _uiState.update {
                it.copy(messages = emptyList(), pinnedIds = emptyList(), pinnedId = null, pinnedIndex = 0, firstUnreadId = null, unreadBadge = 0)
            }
        }
    }

    // --- Paging истории (шаг 13) ---

    fun loadOlder() {
        val state = _uiState.value
        if (state.isLoadingOlder || !state.hasMoreOlder || state.messages.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingOlder = true) }
            val oldest = state.messages.minByOrNull { it.epochMs } ?: return@launch
            if (!repository.hasMoreOlder(sessionId)) {
                _uiState.update { it.copy(isLoadingOlder = false, hasMoreOlder = false) }
                return@launch
            }
            val page = repository.loadOlder(sessionId, oldest.epochMs)
            _uiState.update { s ->
                s.copy(messages = page + s.messages, isLoadingOlder = false)
            }
        }
    }

    // --- Непрочитанные (шаг 13) ---

    fun clearUnreadBadge() {
        if (_uiState.value.unreadBadge != 0) {
            _uiState.update { it.copy(unreadBadge = 0) }
        }
    }

    fun markAllRead() {
        viewModelScope.launch {
            repository.markAllRead(sessionId)
            _uiState.update { state ->
                state.copy(
                    messages = state.messages.map { if (it.isUnread) it.copy(isUnread = false) else it },
                    firstUnreadId = null
                )
            }
        }
    }

    // --- Поиск в чате (шаг 17) ---

    fun openSearch() = _uiState.update {
        it.copy(isSearchOpen = true, isAttachOpen = false, isEmojiOpen = false)
    }

    fun closeSearch() = _uiState.update {
        it.copy(isSearchOpen = false, searchQuery = "", searchMatches = emptyList(), searchIndex = 0)
    }

    private var dbSearchJob: kotlinx.coroutines.Job? = null

    /** Saved Messages is fully loaded; scope and private author/tag matches stay on-device. */
    fun onSavedSearchQueryChange(query: String, scope: String) {
        if(sessionId != SAVED_CHAT_ID) return
        dbSearchJob?.cancel()
        val trimmed=query.trim()
        _uiState.update { current ->
            val matches=if(trimmed.isEmpty())emptyList() else
                com.anongram.app.features.chats.saved.domain.savedMessagesFor(current.messages,scope)
                    .asReversed().filter{it.matchesSavedQuery(trimmed)}.map{it.id}
            val selected=current.searchMatches.getOrNull(current.searchIndex)
            val index=if(current.searchQuery==query)(selected?.let{matches.indexOf(it)} ?: -1).coerceAtLeast(0)else 0
            current.copy(searchQuery=query,searchMatches=matches,searchIndex=index)
        }
    }

    fun onSearchQueryChange(query: String) {
        val trimmed = query.trim()
        val inMemMatches = if (trimmed.isEmpty()) {
            emptyList()
        } else {
            // Новейшие совпадения первыми (снизу вверх по чату)
            _uiState.value.messages.asReversed()
                .filter { it.matchesQuery(trimmed) }
                .map { it.id }
        }
        _uiState.update {
            it.copy(searchQuery = query, searchMatches = inMemMatches, searchIndex = 0)
        }
        dbSearchJob?.cancel()
        if (trimmed.isEmpty() || !com.anongram.app.core.db.AnonGramEncryptedDb.isUnlocked()) return
        val sid = sessionId
        dbSearchJob = viewModelScope.launch {
            val dbMatches = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.anongram.app.core.db.schema.chats.ChatsDbDao.searchMessageIdsInChat(sid, trimmed)
            }
            if (_uiState.value.searchQuery.trim() == trimmed && dbMatches.isNotEmpty()) {
                val merged = (inMemMatches + dbMatches).distinct()
                if (merged != _uiState.value.searchMatches) {
                    _uiState.update { it.copy(searchMatches = merged) }
                }
            }
        }
    }

    fun highlightMessage(id: String) {
        highlightJob?.cancel()
        highlightJob = viewModelScope.launch {
            // Сбрасываем в null, чтобы гарантировать повторное срабатывание анимации даже при повторном клике того же id
            _uiState.update { it.copy(highlightedMessageId = null) }
            delay(32)
            _uiState.update { it.copy(highlightedMessageId = id) }
            delay(2500)
            _uiState.update {
                if (it.highlightedMessageId == id) it.copy(highlightedMessageId = null) else it
            }
        }
    }

    fun jumpToSearchMatch(index: Int) {
        val state = _uiState.value
        if (state.searchMatches.isEmpty()) return
        val clamped = index.coerceIn(0, state.searchMatches.lastIndex)
        val matchId = state.searchMatches[clamped]
        _uiState.update { it.copy(searchIndex = clamped) }
        ensureSearchMatchLoaded(matchId)
    }

    private var searchJumpJob: kotlinx.coroutines.Job? = null

    fun ensureSearchMatchLoaded(matchId: String) {
        if (_uiState.value.messages.any { it.id == matchId }) {
            highlightMessage(matchId)
            return
        }
        if (!com.anongram.app.core.db.AnonGramEncryptedDb.isUnlocked()) return
        searchJumpJob?.cancel()
        val sid = sessionId
        searchJumpJob = viewModelScope.launch {
            _uiState.update { it.copy(isSearchJumping = true) }
            val loaded = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.anongram.app.core.db.schema.chats.ChatsDbDao.loadMessagesDownTo(sid, matchId)
            }
            if (loaded.isNotEmpty()) {
                _uiState.update { st ->
                    val merged = (loaded + st.messages).distinctBy { it.id }.sortedBy { it.epochMs }
                    st.copy(messages = merged, isSearchJumping = false)
                }
                highlightMessage(matchId)
            } else {
                _uiState.update { it.copy(isSearchJumping = false) }
            }
        }
    }

    /** Стрелка ВВЕРХ (↑): переход к более старому найденному сообщению (вверх по истории чата). */
    fun searchMoveUp() = cycleSearch(+1)

    /** Стрелка ВНИЗ (↓): переход к более новому найденному сообщению (вниз по истории чата). */
    fun searchMoveDown() = cycleSearch(-1)

    fun nextSearchMatch() = searchMoveDown()

    fun previousSearchMatch() = searchMoveUp()

    private fun cycleSearch(delta: Int) {
        val state = _uiState.value
        if (state.searchMatches.isEmpty()) return
        val size = state.searchMatches.size
        val next = (state.searchIndex + delta + size) % size
        val matchId = state.searchMatches[next]
        _uiState.update { it.copy(searchIndex = next) }
        highlightMessage(matchId)
    }

    // --- Запись голоса и кружка (шаг 6) ---

    fun startRecording(mode: RecordMode, context: Context? = null) {
        val previous = _uiState.value
        if (previous.recording.mode != RecordMode.NONE || previous.voiceCaptureBusy) return
        if (mode == RecordMode.VOICE) {
            val ctx = context ?: voiceContext() ?: return
            if (!canSendGroupContent(sessionId,"",MessageAttachment.Voice(durationLabel="0:00",waveform=emptyList()))) return
            if(previous.voiceReviewDraft!=null && previous.editing==null &&
                (localVoiceCaptureDraft!=null || transientVoiceReview!=null || pendingVoiceDraft!=null)){
                resumeVoiceRecording(ctx)
            } else beginVoiceCapture(ctx, resume=false)
        } else {
            _uiState.update { it.copy(recording = RecordingState(mode = mode)) }
            startRecordingTimer()
        }
    }

    private fun beginVoiceCapture(context:Context,resume:Boolean) {
        val old = localVoiceCaptureDraft
        val transient = transientVoiceReview
        val duration = if(resume) transient?.durationMs ?: old?.durationMs ?: 0L else 0L
        TinyAsrSettingsStore.ensureInitialized(context)
        val enabled = TinyAsrSettingsStore.state.value.liveEnabled
        if (!resume) {
            selectedVoiceLanguage=null
            liveTranscription.cancel()
            lastSentTranscript=null
        }
        if (enabled) liveTranscription.start(context,selectedVoiceLanguage,appendToExisting=resume)
        val started=voiceRecorder.start(context,if(enabled) liveTranscription::offerPcm else null)
        if(!started) {
            liveTranscription.cancel()
            old?.let { liveTranscription.setText(it.transcript,it.language) }
            _uiState.update { it.copy(voiceCaptureError="recording_failed") }
            return
        }
        _uiState.update { it.copy(recording=RecordingState(mode=RecordMode.VOICE,
            isLocked=resume,elapsedTenths=(duration/100L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()),
            voiceReviewDraft=null,voiceCaptureError=null) }
        startRecordingTimer()
    }

    fun resumeVoiceRecording(context:Context) {
        val s=_uiState.value
        if(s.recording.mode!=RecordMode.NONE || s.voiceCaptureBusy || s.voiceReviewDraft==null || s.editing!=null) return
        if(localVoiceCaptureDraft==null && transientVoiceReview==null && pendingVoiceDraft==null) return
        if(!canSendGroupContent(sessionId,"",s.voiceReviewDraft)) return
        stopVoiceAsrFinalization()
        val pending=pendingVoiceDraft
        if(pending==null){beginVoiceCapture(context,resume=true);return}
        _uiState.update{it.copy(voiceCaptureBusy=true)}
        viewModelScope.launch {
            val recovered=withContext(Dispatchers.IO){recoverPendingVoice(context,localVoiceCaptureDraft,pending)}
            _uiState.update{it.copy(voiceCaptureBusy=false,voiceCaptureError=if(recovered==null)"merge_failed" else null)}
            if(recovered!=null) {
                pendingVoiceDraft=null;localVoiceCaptureDraft=recovered
                liveTranscription.setText(recovered.transcript,recovered.language)
                _uiState.update{it.copy(voiceReviewDraft=recovered.toVoice())}
                beginVoiceCapture(context,resume=true)
            }
        }
    }

    private fun startRecordingTimer() {
        recordingJob?.cancel()
        recordingJob = viewModelScope.launch {
            while (isActive) {
                delay(100)
                val recording = _uiState.value.recording
                if (recording.mode == RecordMode.NONE) break
                val nextTenths = recording.elapsedTenths + 1
                _uiState.update { it.copy(recording = it.recording.copy(elapsedTenths = nextTenths)) }
                if (recording.mode == RecordMode.CIRCLE && nextTenths >= 600) {
                    finishRecording(send = true)
                    break
                }
            }
        }
    }

    fun lockRecording() {
        if (_uiState.value.recording.mode != RecordMode.NONE) {
            _uiState.update { s -> s.copy(recording = s.recording.copy(isLocked = true)) }
        }
    }

    fun cancelRecording() {
        if (voiceTextDispatching) return
        val recording=_uiState.value.recording
        if(recording.mode==RecordMode.VOICE) {
            recordingJob?.cancel(); recordingJob=null
            voiceRecorder.cancel()
            liveTranscription.cancel()
            val saved=localVoiceCaptureDraft
            saved?.let { liveTranscription.setText(it.transcript,it.language) }
            _uiState.update { it.copy(recording=RecordingState(),
                voiceReviewDraft=saved?.toVoice() ?: transientVoiceReview?.toVoice()) }
        } else finishRecording(send=false)
    }

    /** Releasing an unlocked recording sends it; a locked recording is explicit. */
    fun endPress() {
        val recording = _uiState.value.recording
        when {
            recording.mode == RecordMode.VOICE && !recording.isLocked -> finishVoiceCapture(sendNow=true)
            recording.mode == RecordMode.CIRCLE && !recording.isLocked ->
                _uiState.update { it.copy(recording = it.recording.copy(finishRequested = true)) }
        }
    }

    fun stopLockedRecording() {
        if (_uiState.value.recording.mode == RecordMode.CIRCLE) {
            _uiState.update { it.copy(recording = it.recording.copy(finishRequested = true)) }
        } else finishVoiceCapture(sendNow=true)
    }

    fun pauseVoiceRecordingToDraft() = finishVoiceCapture(sendNow=false)

    fun preserveVoiceCapture() {
        if (_uiState.value.recording.mode==RecordMode.VOICE) finishVoiceCapture(sendNow=false)
        flushTranscriptDraft()
        // A previous failed save leaves a playable private transient recording;
        // retry the durable save on a normal navigation/background exit.
        if (!_uiState.value.voiceCaptureBusy && transientVoiceReview!=null && _uiState.value.editing==null) {
            val result=transientVoiceReview ?: return
            val ctx=voiceContext() ?: return
            _uiState.update { it.copy(voiceCaptureBusy=true) }
            viewModelScope.launch {
                try {
                    val text=liveTranscription.state.value.text
                    val lang=liveTranscription.state.value.language
                    val saved=withContext(Dispatchers.IO){VoiceCaptureDraftStore.save(ctx,sessionId,result,text,lang,voiceAccountScope)}
                    if(saved!=null) {
                        localVoiceCaptureDraft=saved
                        transientVoiceReview=null
                        withContext(Dispatchers.IO){wipeVoiceFile(result.file)}
                        _uiState.update { it.copy(voiceReviewDraft=saved.toVoice(),voiceCaptureError=null) }
                        persistDraft()
                    }
                } finally {_uiState.update{it.copy(voiceCaptureBusy=false)}}
            }
        }
    }

    private fun finishVoiceCapture(sendNow:Boolean) {
        val state=_uiState.value
        if(state.recording.mode!=RecordMode.VOICE || state.voiceCaptureBusy) return
        recordingJob?.cancel();recordingJob=null
        val ctx=voiceContext() ?: run {voiceRecorder.cancel();liveTranscription.cancel();_uiState.update { it.copy(recording=RecordingState()) };return}
        val accountEpoch=AnonGramEncryptedDb.scopeStateFlow.value.epoch
        _uiState.update { it.copy(recording=RecordingState(),voiceCaptureBusy=true,voiceAudioSending=sendNow,voicePausePreparing=!sendNow,voiceCaptureError=null) }
        viewModelScope.launch {
            var segment:VoiceRecordResult?=null
            var oldMaterialized:VoiceRecordResult?=null
            var combined:VoiceRecordResult?=null
            var preserveTransient=false
            val old=localVoiceCaptureDraft
            val oldTransient=transientVoiceReview
            val snapshot=liveTranscription.state.value
            try {
                // Sending audio does not need a final transcript: cancel inference
                // immediately and retain a snapshot only if audio dispatch fails.
                if(sendNow) liveTranscription.cancel()
                segment=withContext(Dispatchers.IO){voiceRecorder.stop()}
                val available=if(sendNow) snapshot else liveTranscription.state.value
                val recognized=available.text
                val language=available.language
                if(AnonGramEncryptedDb.scopeStateFlow.value.epoch!=accountEpoch || !AnonGramEncryptedDb.isUnlocked()) return@launch
                if(segment==null) {
                    if(!sendNow) liveTranscription.cancel()
                    old?.let {liveTranscription.setText(it.transcript,it.language)}
                    _uiState.update {it.copy(voiceReviewDraft=old?.toVoice()?:oldTransient?.toVoice(),voiceCaptureError="recording_failed")}
                    return@launch
                }
                oldMaterialized=if(old!=null&&oldTransient==null) withContext(Dispatchers.IO){VoiceCaptureDraftStore.materialize(ctx,old)} else null
                val prior=oldTransient?:oldMaterialized
                if(old!=null && prior==null) {
                    pendingVoiceDraft=withContext(Dispatchers.IO){
                        VoiceCaptureDraftStore.save(ctx,pendingVoiceDraftKey,requireNotNull(segment),recognized,language,voiceAccountScope)
                    }
                    if(!sendNow) liveTranscription.cancel()
                    old.let {liveTranscription.setText(it.transcript,it.language)}
                    _uiState.update {it.copy(voiceReviewDraft=old.toVoice(),voiceCaptureError="draft_failed")}
                    return@launch
                }
                combined=if(prior==null)segment else withContext(Dispatchers.IO){
                    VoiceRecordingSegments.merge(ctx,listOf(prior,requireNotNull(segment)))
                }
                if(combined==null) {
                    pendingVoiceDraft=withContext(Dispatchers.IO){
                        VoiceCaptureDraftStore.save(ctx,pendingVoiceDraftKey,requireNotNull(segment),recognized,language,voiceAccountScope)
                    }
                    if(!sendNow) liveTranscription.cancel()
                    old?.let {liveTranscription.setText(it.transcript,it.language)}
                    _uiState.update {it.copy(voiceReviewDraft=old?.toVoice()?:oldTransient?.toVoice(),voiceCaptureError="merge_failed")}
                    return@launch
                }
                val result=requireNotNull(combined)
                val attachment=result.toVoice()
                if(!sendNow) _uiState.update { it.copy(voiceReviewDraft=attachment) }
                val sendUri=if(sendNow&&canSendGroupContent(sessionId,"",attachment))withContext(Dispatchers.IO){
                    encryptVoiceForSend(ctx,result.file,result.durationMs)
                } else null
                val accepted=if(sendUri!=null && canSendGroupContent(sessionId,"",attachment)) {
                    val editing = _uiState.value.editing?.attachment is MessageAttachment.Voice
                    val outgoing=attachment.copy(uri=sendUri,isVoiceListened=true)
                    if(editing) { replaceEditingAttachment(outgoing);true }
                    else enqueueCapturedVoice(outgoing)
                } else false
                if(accepted) {
                    if(!clearCapturedVoice(keepTranscript=false))
                        _uiState.update{it.copy(voiceCaptureError="draft_failed")}
                } else if(_uiState.value.editing!=null) {
                    // Editing a sent voice is not a persisted unsent voice draft.
                    if(!sendNow) liveTranscription.cancel()
                    transientVoiceReview=result; preserveTransient=true
                    _uiState.update {it.copy(voiceReviewDraft=attachment)}
                } else {
                    val stored=withContext(Dispatchers.IO){VoiceCaptureDraftStore.save(ctx,sessionId,result,recognized,language,voiceAccountScope)}
                    if(stored!=null) {
                        localVoiceCaptureDraft=stored;transientVoiceReview=null
                        _uiState.update {it.copy(voiceReviewDraft=stored.toVoice(),voiceCaptureError=null)}
                    } else {
                        // Keep the real audio playable rather than inventing a waveform-only draft.
                        transientVoiceReview=result;preserveTransient=true
                        _uiState.update {it.copy(voiceReviewDraft=attachment,voiceCaptureError="draft_failed")}
                    }
                    if(sendNow) liveTranscription.setText(recognized,language)
                    else {
                        // Audio is already available and encrypted. Complete any queued
                        // recognition and update only the transcript metadata afterwards.
                        val expectedUri=_uiState.value.voiceReviewDraft?.uri
                        voiceAsrFinalizeJob?.cancel()
                        voiceAsrFinalizeJob=viewModelScope.launch {
                            liveTranscription.finish()
                            if(_uiState.value.recording.mode==RecordMode.NONE &&
                                _uiState.value.voiceReviewDraft?.uri==expectedUri) persistVoiceTranscript()
                        }
                    }
                    persistDraft()
                }
            } catch (_: Exception) {
                if(!sendNow) liveTranscription.cancel()
                if(sendNow && (old!=null || oldTransient!=null)) liveTranscription.setText(snapshot.text,snapshot.language)
                _uiState.update {it.copy(voiceReviewDraft=old?.toVoice()?:oldTransient?.toVoice(),voiceCaptureError="draft_failed")}
            } finally {
                val retain=if(preserveTransient)combined?.file else null
                withContext(kotlinx.coroutines.NonCancellable+Dispatchers.IO) {
                    listOfNotNull(segment?.file,oldMaterialized?.file,combined?.file).distinct().filter{it!=retain}.forEach(::wipeVoiceFile)
                    if(oldTransient!=null && oldTransient.file!=retain && transientVoiceReview!=oldTransient) wipeVoiceFile(oldTransient.file)
                }
                _uiState.update {it.copy(voiceCaptureBusy=voiceTextDispatching,voiceAudioSending=false,voicePausePreparing=false)}
            }
        }
    }

    fun setVoiceTranscriptionLanguage(language:String?) {
        selectedVoiceLanguage=language
        // A live native recognizer has one language. Apply the new selection
        // on the next segment, not by dropping samples mid-capture.
        if(_uiState.value.recording.mode==RecordMode.VOICE) {
            pauseVoiceRecordingToDraft()
        }
    }

    private fun stopVoiceAsrFinalization() {
        val finishing=voiceAsrFinalizeJob
        voiceAsrFinalizeJob=null
        if(finishing?.isActive==true) {
            finishing.cancel()
            liveTranscription.freeze()
        }
    }

    fun editVoiceTranscript(text:String,previous:String) {
        val recording=_uiState.value.recording
        if(recording.mode==RecordMode.VOICE && recording.isLocked) {
            liveTranscription.editLiveText(text,previous)
            lastSentTranscript=null
            return
        }
        if(recording.mode!=RecordMode.NONE || _uiState.value.voiceCaptureBusy) return
        stopVoiceAsrFinalization()
        liveTranscription.setText(text,liveTranscription.state.value.language)
        lastSentTranscript=null
        voiceDraftTextJob?.cancel()
        voiceDraftTextJob=viewModelScope.launch { delay(250);persistVoiceTranscript() }
    }

    private suspend fun persistVoiceTranscript() {
        val ctx=voiceContext()?:return
        val draft=localVoiceCaptureDraft?:return
        val text=liveTranscription.state.value.text
        val language=liveTranscription.state.value.language
        val ok=withContext(Dispatchers.IO){VoiceCaptureDraftStore.updateTranscript(ctx,sessionId,text,language,voiceAccountScope,expectedFileId=draft.fileId)}
        if(ok && localVoiceCaptureDraft?.fileId==draft.fileId) localVoiceCaptureDraft=draft.copy(transcript=text,language=language)
    }

    private fun flushTranscriptDraft() {
        voiceDraftTextJob?.cancel()
        if(localVoiceCaptureDraft!=null) viewModelScope.launch { persistVoiceTranscript() }
    }

    fun sendVoiceTranscript() {
        // The user's tap selects exactly the transcript available now.
        // Do not stop/encode audio or wait for the decoder before queueing text.
        sendCapturedText()
    }

    private fun sendCapturedText() {
        val text=liveTranscription.state.value.text.trim()
        if(text.isEmpty() || text==lastSentTranscript || voiceTextDispatching || _uiState.value.voiceCaptureBusy || _uiState.value.editing!=null) return
        if (!canSendGroupContent(sessionId,text,null)) return
        stopVoiceAsrFinalization()
        voiceTextDispatching=true
        lastSentTranscript=text
        _uiState.update {it.copy(voiceCaptureBusy=true,voiceTextSending=true)}
        val enqueued=enqueueNewText(text,clearComposer=false,onStored={
            // The message is already durable and visible. Stop live capture
            // without finalizing unused audio or waiting for local ASR.
            recordingJob?.cancel(); recordingJob=null
            if (_uiState.value.recording.mode == RecordMode.VOICE) {
                voiceRecorder.cancel()
            }
            _uiState.update { it.copy(recording=RecordingState(),voiceReviewDraft=null) }
            liveTranscription.cancel()
            // Delete the competing draft off the delivery path.
            viewModelScope.launch {
                try {
                    if(!clearCapturedVoice(keepTranscript=false)) {
                        _uiState.update {it.copy(voiceCaptureError="draft_failed")}
                    }
                } finally {
                    voiceTextDispatching=false
                    _uiState.update {it.copy(voiceCaptureBusy=false,voiceTextSending=false)}
                }
            }
        },onStoreFailure={
            lastSentTranscript=null
            voiceTextDispatching=false
            _uiState.update {it.copy(voiceCaptureBusy=false,voiceTextSending=false,voiceCaptureError="draft_failed")}
        })
        if(!enqueued) {
            lastSentTranscript=null
            voiceTextDispatching=false
            _uiState.update {it.copy(voiceCaptureBusy=false,voiceTextSending=false)}
        }
    }

    /** Consume only the voice capture; preserve an unrelated composer draft.
     * Deleting the voice from preview promotes its transcript into the regular
     * composer. Sending either alternative consumes the transcript and audio. */
    private suspend fun enqueueCapturedVoice(voice: MessageAttachment.Voice):Boolean {
        val stored=kotlinx.coroutines.CompletableDeferred<Boolean>()
        sendAttachment(voice,keepComposerDraft=true,onLocalStored={stored.complete(it)})
        return stored.await()
    }

    private suspend fun clearCapturedVoice(keepTranscript:Boolean):Boolean {
        voiceDraftTextJob?.cancel()
        stopVoiceAsrFinalization()
        val text=if(keepTranscript)liveTranscription.state.value.text else ""
        val ctx=voiceContext()
        val deleted=ctx!=null && withContext(Dispatchers.IO) {
            val a=VoiceCaptureDraftStore.delete(ctx,sessionId,voiceAccountScope)
            val b=VoiceCaptureDraftStore.delete(ctx,pendingVoiceDraftKey,voiceAccountScope)
            a && b
        }
        if(!deleted && (localVoiceCaptureDraft!=null||pendingVoiceDraft!=null)) return false
        withContext(Dispatchers.IO){wipeVoiceFile(transientVoiceReview?.file)}
        localVoiceCaptureDraft=null;transientVoiceReview=null;pendingVoiceDraft=null
        liveTranscription.cancel();lastSentTranscript=null
        _uiState.update { state ->
            state.copy(voiceReviewDraft=null,voiceCaptureError=null,
                input=mergeVoiceTranscriptIntoComposer(state.input,text))
        }
        persistDraft()
        return true
    }


    fun sendVoiceReview(
        startFraction:Float=0f,endFraction:Float=1f,context:Context?=null
    ) {
        val current=_uiState.value
        val voice=current.voiceReviewDraft?:return
        if(current.voiceCaptureBusy || !canSendGroupContent(sessionId,"",voice))return
        if(pendingVoiceDraft!=null){_uiState.update{it.copy(voiceCaptureError="merge_failed")};return}
        val ctx=context?:voiceContext()?:return
        val stored=localVoiceCaptureDraft?.takeIf{it.uri.toString()==voice.uri}
        val editing=current.editing?.attachment is MessageAttachment.Voice
        val tempReview=transientVoiceReview
        stopVoiceAsrFinalization()
        _uiState.update{it.copy(voiceCaptureBusy=true,voiceAudioSending=true,voiceCaptureError=null)}
        viewModelScope.launch {
            var scratch:VoiceRecordResult?=null
            var editScratch:java.io.File?=null
            var trimmed:java.io.File?=null
            var handed=false
            try {
                val raw=voice.uri?:return@launch
                scratch=if(stored!=null) withContext(Dispatchers.IO){VoiceCaptureDraftStore.materialize(ctx,stored)} else null
                if(stored!=null && scratch==null) { _uiState.update{it.copy(voiceCaptureError="draft_failed")};return@launch }
                val isTrimmed=startFraction>0.02f||endFraction<0.98f
                if(stored==null && isTrimmed) {
                    val fileId=MediaVaultManager.extractFileId(raw)
                    if(fileId!=null) {
                        editScratch=withContext(Dispatchers.IO){
                            val file=java.io.File.createTempFile("voice_edit_",".m4a",ctx.cacheDir)
                            try {
                                val stream=MediaVaultManager.openDecryptedStream(fileId) ?: error("Unavailable voice")
                                stream.use { source -> file.outputStream().use { source.copyTo(it) } }
                                file
                            } catch(e:Exception) { wipeVoiceFile(file);throw e }
                        }
                    }
                }
                val input=scratch?.file?.absolutePath?:editScratch?.absolutePath?:raw
                if(isTrimmed) {
                    trimmed=withContext(Dispatchers.IO){MediaTrimmer.trimMediaFile(ctx,input,
                        startFraction,endFraction,false)}
                    if(trimmed==null) {_uiState.update{it.copy(voiceCaptureError="merge_failed")};return@launch}
                }
                val durationMs=stored?.durationMs?:if(input.startsWith("/")) withContext(Dispatchers.IO){
                    MediaTrimmer.readDurationMs(java.io.File(input))
                } else voice.durationLabel.split(":").fold(0L){sum,part->sum*60+(part.toLongOrNull()?:0L)}*1000L
                val duration=(if(isTrimmed)durationMs*(endFraction-startFraction) else durationMs.toDouble()).toLong()
                val totalSec=(duration/1000L).coerceAtLeast(1L)
                val label=if(totalSec>=3600) "%d:%02d:%02d".format(totalSec/3600,totalSec%3600/60,totalSec%60)
                    else "%d:%02d".format(totalSec/60,totalSec%60)
                val waveform=if(isTrimmed&&voice.waveform.isNotEmpty()) {
                    val a=(startFraction*voice.waveform.size).toInt().coerceIn(0,voice.waveform.lastIndex)
                    val z=(endFraction*voice.waveform.size).toInt().coerceIn(a+1,voice.waveform.size)
                    voice.waveform.subList(a,z)
                } else voice.waveform
                val prepared=trimmed?.absolutePath?:input
                val media=if(prepared.startsWith("/")) withContext(Dispatchers.IO){
                    encryptVoiceForSend(ctx,java.io.File(prepared),duration)
                } else prepared
                if(media.isNullOrBlank()) {_uiState.update{it.copy(voiceCaptureError="draft_failed")};return@launch}
                val message=voice.copy(uri=media,durationLabel=label,waveform=waveform,isVoiceListened=true)
                if(!canSendGroupContent(sessionId,"",message))return@launch
                if(editing) {
                    replaceEditingAttachment(message)
                    _uiState.update{it.copy(voiceReviewDraft=null)}
                    transientVoiceReview=null
                } else {
                    if(!enqueueCapturedVoice(message)) {
                        _uiState.update{it.copy(voiceCaptureError="draft_failed")}
                        return@launch
                    }
                    if(!clearCapturedVoice(keepTranscript=false))
                        _uiState.update{it.copy(voiceCaptureError="draft_failed")}
                }
                handed=true
            } catch(_:Exception) {_uiState.update{it.copy(voiceCaptureError="draft_failed")}}
            finally {
                withContext(kotlinx.coroutines.NonCancellable+Dispatchers.IO){
                    wipeVoiceFile(scratch?.file);wipeVoiceFile(editScratch);if(trimmed!=null && trimmed!=scratch?.file)wipeVoiceFile(trimmed)
                    if(handed && tempReview?.file?.absolutePath==voice.uri)wipeVoiceFile(tempReview?.file)
                }
                _uiState.update{it.copy(voiceCaptureBusy=false,voiceAudioSending=false)}
            }
        }
    }

    fun discardVoiceReview() {
        val state=_uiState.value
        if(state.voiceCaptureBusy)return
        val editingUri=(state.editing?.attachment as? MessageAttachment.Voice)?.uri
        if(state.editing==null) {
            _uiState.update{it.copy(voiceCaptureBusy=true)}
            viewModelScope.launch {
                try {
                    if(!clearCapturedVoice(keepTranscript=true))
                        _uiState.update{it.copy(voiceCaptureError="draft_failed")}
                } finally {_uiState.update{it.copy(voiceCaptureBusy=false)}}
            }
        } else {
            state.voiceReviewDraft?.uri?.takeIf{it!=editingUri && it.startsWith("/")}?.let{java.io.File(it).delete()}
            transientVoiceReview=null
            _uiState.update {it.copy(voiceReviewDraft=null)}
        }
    }

    fun pauseVideoRecordingToDraft(uri: String?, durationLabel: String) {
        recordingJob?.cancel()
        recordingJob = null
        val fileOk = !uri.isNullOrBlank() && java.io.File(uri).let { it.exists() && it.length() > 4096L }
        if (!fileOk) {
            _uiState.update { it.copy(recording = RecordingState()) }
            return
        }
        _uiState.update {
            it.copy(
                recording = RecordingState(),
                videoReviewDraft = MessageAttachment.VideoCircle(
                    durationLabel = durationLabel,
                    uri = uri
                )
            )
        }
    }

    fun sendVideoReview(
        context: Context,
        startFraction: Float = 0f,
        endFraction: Float = 1f
    ) {
        val draft = _uiState.value.videoReviewDraft ?: return
        val isEditingSentVideo = _uiState.value.editing?.attachment is MessageAttachment.VideoCircle
        _uiState.update { it.copy(videoReviewDraft = null) }
        val isTrimmed = startFraction > 0.02f || endFraction < 0.98f
        val trimmedDurationLabel = if (isTrimmed) {
            val parts = draft.durationLabel.split(":")
            val origSec = if (parts.size == 2) {
                (parts[0].toIntOrNull() ?: 0) * 60 + (parts[1].toIntOrNull() ?: 1)
            } else 1
            val newSec = ((endFraction - startFraction) * origSec).toInt().coerceAtLeast(1)
            "%02d:%02d".format(newSec / 60, newSec % 60)
        } else {
            draft.durationLabel
        }
        viewModelScope.launch {
            val trimmedUri = if (isTrimmed && !draft.uri.isNullOrBlank()) {
                MediaTrimmer.trimMediaFile(
                    context = context,
                    inputPath = draft.uri,
                    startFraction = startFraction,
                    endFraction = endFraction,
                    isVideo = true
                )?.absolutePath ?: draft.uri
            } else {
                draft.uri
            }
            val finalVideo = draft.copy(uri = trimmedUri, durationLabel = trimmedDurationLabel)
            if (isEditingSentVideo) {
                replaceEditingAttachment(finalVideo)
            } else {
                sendAttachment(finalVideo)
            }
        }
    }

    fun discardVideoReview() {
        val state = _uiState.value
        val draft = state.videoReviewDraft
        val editingUri = (state.editing?.attachment as? MessageAttachment.VideoCircle)?.uri
        if (draft?.uri != null && draft.uri != editingUri) {
            runCatching { java.io.File(draft.uri).delete() }
        }
        _uiState.update { it.copy(videoReviewDraft = null) }
    }

    fun openExpandedVideoCircle(videoCircle: MessageAttachment.VideoCircle) {
        _uiState.update { it.copy(expandedVideoCircle = videoCircle) }
    }

    fun closeExpandedVideoCircle() {
        _uiState.update { it.copy(expandedVideoCircle = null) }
    }

    fun toggleCameraMode() =
        _uiState.update { it.copy(isCameraMode = !it.isCameraMode) }

    fun sendVideoCircle(uri: String?, durationLabel: String) {
        recordingJob?.cancel()
        recordingJob = null
        val isEditingSentVideo = _uiState.value.editing?.attachment is MessageAttachment.VideoCircle
        _uiState.update { it.copy(recording = RecordingState()) }
        val fileOk = !uri.isNullOrBlank() && java.io.File(uri).let { it.exists() && it.length() > 4096L }
        if (!fileOk) return
        val attachment = MessageAttachment.VideoCircle(
            durationLabel = durationLabel,
            uri = uri
        )
        if (isEditingSentVideo) {
            replaceEditingAttachment(attachment)
        } else {
            sendAttachment(attachment)
        }
    }

    private fun finishRecording(send: Boolean) {
        val recording = _uiState.value.recording
        if(recording.mode==RecordMode.VOICE) {
            if(send)finishVoiceCapture(sendNow=true) else cancelRecording()
            return
        }
        recordingJob?.cancel();recordingJob=null
        _uiState.update { it.copy(recording=RecordingState()) }
    }

    override fun onCleared() {
        if (draftJob?.isActive == true) {
            draftJob?.cancel()
            persistDraft()
        }
        liveTranscription.cancel()
        super.onCleared()
        voiceRecorder.cancel()
    }

    // --- Вложения / панели / обои / безопасность (шаги 3–5, 7, 18) ---

    fun openAttach() = _uiState.update {
        it.copy(isAttachOpen = true, isEmojiOpen = false)
    }

    fun closeAttach() = _uiState.update { it.copy(isAttachOpen = false) }

    fun toggleEmojiPanel() =
        _uiState.update { it.copy(isEmojiOpen = !it.isEmojiOpen, isAttachOpen = false) }

    fun closeEmojiPanel() = _uiState.update { it.copy(isEmojiOpen = false) }

    fun openKeyCheck() = _uiState.update { it.copy(isKeyCheckOpen = true) }

    fun closeKeyCheck() = _uiState.update { it.copy(isKeyCheckOpen = false) }

    fun openNotificationsMuteDialog() = _uiState.update { it.copy(isNotificationsMuteDialogOpen = true) }

    fun closeNotificationsMuteDialog() = _uiState.update { it.copy(isNotificationsMuteDialogOpen = false) }

    fun openNotifications() = _uiState.update { it.copy(isNotificationsOpen = true, isNotificationsMuteDialogOpen = false) }

    fun closeNotifications() = _uiState.update { it.copy(isNotificationsOpen = false) }

    fun cycleWallpaper() =
        _uiState.update { it.copy(wallpaperStyle = (it.wallpaperStyle + 1) % 3) }

    fun setSelfDestruct(value: SelfDestruct) {
        _uiState.update { it.copy(selfDestruct = value) }
        selfDestructJob?.cancel()
        if (value.ms > 0L) {
            selfDestructJob = viewModelScope.launch {
                while (isActive) {
                    delay(1_000)
                    val deadline = System.currentTimeMillis() - value.ms
                    val expired = _uiState.value.messages.filter { it.epochMs < deadline }
                    if (expired.isNotEmpty()) {
                        for (message in expired) repository.deleteMessage(sessionId, message.id)
                        _uiState.update { s ->
                            s.copy(messages = s.messages.filterNot { it.epochMs < deadline })
                        }
                    }
                }
            }
        }
    }

    fun toggleFlagSecure() =
        _uiState.update { it.copy(isFlagSecure = !it.isFlagSecure) }

    companion object {
        const val MAX_PINNED_LIMIT = 99
    }
}
