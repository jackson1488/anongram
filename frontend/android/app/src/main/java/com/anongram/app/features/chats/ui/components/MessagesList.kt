package com.anongram.app.features.chats.ui.components

import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.R
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.tools.UnreadDivider
import androidx.compose.runtime.State
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import com.anongram.app.core.theme.ChatTextSettingsStore
import com.anongram.app.features.settings.animations.data.AnimationsSettingsState
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import com.anongram.app.features.settings.modules.data.ModulesSettingsStore
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import com.anongram.app.features.chats.messages.domain.MessageRenderItem
import com.anongram.app.features.chats.messages.domain.isSameDay
import com.anongram.app.features.chats.media.player.ChatTrack
import com.anongram.app.features.chats.ui.animateScrollAndCenterItem
import com.anongram.app.features.chats.ui.components.bubble.MessageBubble
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Позволяет медиа-превью в пузырях откладывать старт декодеров на время активного скролла без перекомпозиции списка */
internal val LocalIsListScrollingState = compositionLocalOf<State<Boolean>> { mutableStateOf(false) }

/** Размер текста сообщений, прокинутый один раз на весь список */
internal val LocalMessageTextSizeSp = compositionLocalOf { 16 }

/** Настройки анимаций, прокинутые один раз на весь список */
internal val LocalAnimationsSettings = compositionLocalOf { AnimationsSettingsState() }

/** Флаг автоперевода входящих сообщений, прокинутый один раз на весь список */
internal val LocalAutoTranslateIncoming = compositionLocalOf { false }

/** Флаг запрета копирования/сохранения/пересылки контента в защищённой группе */
internal val LocalChatProtectContent = compositionLocalOf { false }
internal val LocalChatCanPin = compositionLocalOf { true }

/** Окно между сообщениями одной группы — 2dp, между группами — 8dp. */
private const val GROUP_GAP_MS = 5 * 60_000L

/**
 * Список сообщений (шаги 1, 9–11, 13): reverseLayout — новейшие внизу,
 * группировка одного автора, дат-чипы при смене суток, разделитель непрочитанных,
 * тап по цитате скроллит к оригиналу, выделение, свайп для ответа.
 */
@Composable
internal fun MessagesList(
    messages: List<ChatMessage>,
    peerName: String,
    listState: LazyListState,
    groupDetails: com.anongram.app.features.chats.group.domain.GroupDetailsUi? = null,
    groupAvatarUri: String? = null,
    isPeerTyping: Boolean = false,
    typingPeers: List<com.anongram.app.features.chats.messages.state.TypingPeerUi> = emptyList(),
    typingSenderName: String? = null,
    typingSenderAvatar: String? = null,
    searchQuery: String = "",
    selection: Set<String> = emptySet(),
    firstUnreadId: String? = null,
    highlightedMessageId: String? = null,
    pinnedIds: Set<String> = emptySet(),
    isVideoCircleExpanded: Boolean = false,
    topPadding: androidx.compose.ui.unit.Dp = 80.dp,
    bottomPadding: androidx.compose.ui.unit.Dp = 10.dp,
    onClick: (ChatMessage, Float, Float) -> Unit = { _, _, _ -> },
    onLongClick: (ChatMessage) -> Unit = {},
    onSwipeReply: (ChatMessage) -> Unit = {},
    onReplyMessage: (ChatMessage, Int?) -> Unit = { _, _ -> },
    onToggleReaction: (String, String) -> Unit = { _, _ -> },
    onSelectMessage: (String) -> Unit = {},
    onReplaceSelection: (Set<String>) -> Unit = {},
    onToggleAlbumPhoto: (String, Int, Int) -> Unit = { _, _, _ -> },
    onToggleFileGroupItem: (String, Int, Int) -> Unit = { _, _, _ -> },
    onToggleMusicGroupItem: (String, Int, Int) -> Unit = { _, _, _ -> },
    onEnterAlbumPhotoSelection: (String) -> Unit = {},
    onPinMessage: (String) -> Unit = {},
    onEditMessage: (ChatMessage, Int?) -> Unit = { _, _ -> },
    onRetryMessage: (String) -> Unit = {},
    onHighlightMessage: (String) -> Unit = {},
    onOpenMediaViewer: (ChatMessage, Int) -> Unit = { _, _ -> },
    onOpenUncompressedPhoto: (ChatMessage, String) -> Unit = { _, _ -> },
    onOpenContactChat: (String, String) -> Unit = { _, _ -> },
    onForwardSubItem: (String) -> Unit = {},
    onDeleteSubItem: (String) -> Unit = {},
    onPlayVideoCircle: (ChatMessage) -> Unit = {},
    onEmptyAreaTap: () -> Unit = {},
    onPlayVoice: (ChatMessage) -> Unit = {},
    onPlayMusic: (ChatTrack) -> Unit = {},
    onOpenFullTextMessage: (ChatMessage) -> Unit = {},
    onOpenGeoViewer: (ChatMessage) -> Unit = {},
    onOpenGroupMember: ((String) -> Unit)? = null
) {
    val knownIds = remember { HashSet<String>() }
    val animatingIds = remember { mutableStateMapOf<String, Boolean>() }
    val initializedHistory = remember { mutableStateOf(false) }

    remember(messages.size, messages.lastOrNull()?.id) {
        if (!initializedHistory.value) {
            if (messages.isNotEmpty()) {
                messages.forEach { knownIds.add(it.id) }
                initializedHistory.value = true
            }
        } else if (messages.isNotEmpty()) {
            val now = System.currentTimeMillis()
            val tailStart = (messages.size - 5).coerceAtLeast(0)
            for (i in tailStart until messages.size) {
                val msg = messages[i]
                if (knownIds.add(msg.id) && (now - msg.epochMs <= 5_000L || msg.epochMs == 0L)) {
                    animatingIds[msg.id] = true
                }
            }
        }
        true
    }

    if (messages.isEmpty()) {
        if (com.anongram.app.features.chats.saved.ui.LocalSavedOriginActions.current != null) com.anongram.app.features.chats.saved.ui.SavedEmptyHint() else EmptyThreadHint()
        return
    }

    val renderItems = remember(messages, firstUnreadId) { buildRenderItems(messages, firstUnreadId) }
    val displayIndexById = remember(renderItems) {
        renderItems.withIndex().associate { (index, item) -> item.message.id to index }
    }
    val messageById = remember(messages) { messages.associateBy { it.id } }
    val scope = rememberCoroutineScope()
    val scrollingState = remember(listState) { derivedStateOf { listState.isScrollInProgress } }
    val messageTextSizeSp by ChatTextSettingsStore.messageTextSizeSp.collectAsState()

    val context = LocalContext.current
    val animSettings by AnimationsSettingsStore.state.collectAsState()
    val moduleSettings by ModulesSettingsStore.state.collectAsState()
    val peerStates by com.anongram.app.features.chats.direct.PeerPresenceStore.peerStates.collectAsState()
    val contacts by com.anongram.app.features.contacts.data.InMemoryContactRepository.contactsFlow.collectAsState()
    LaunchedEffect(Unit) {
        AnimationsSettingsStore.ensureInitialized(context)
        ModulesSettingsStore.ensureInitialized(context)
    }

    val latestSelection by rememberUpdatedState(selection)
    val latestRenderItems by rememberUpdatedState(renderItems)
    val latestOnReplaceSelection by rememberUpdatedState(onReplaceSelection)
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current

    val dragSelectModifier = Modifier.pointerInput(Unit) {
        val railWidthPx = with(density) { 56.dp.toPx() }
        val edgePx = with(density) { 84.dp.toPx() }
        val maxScrollPx = with(density) { 18.dp.toPx() }

        fun findIndexAtY(screenY: Float): Int? {
            val layoutInfo = listState.layoutInfo
            val visible = layoutInfo.visibleItemsInfo
            if (visible.isEmpty()) return null
            val vpH = layoutInfo.viewportSize.height.toFloat()
            val bottomEdge = vpH - layoutInfo.beforeContentPadding.toFloat()
            var bestIdx = visible.first().index
            var bestDist = Float.MAX_VALUE
            for (item in visible) {
                val bottomY = bottomEdge - item.offset
                val topY = bottomY - item.size
                if (screenY in topY..bottomY) return item.index
                val dist = if (screenY < topY) topY - screenY else screenY - bottomY
                if (dist < bestDist) {
                    bestDist = dist
                    bestIdx = item.index
                }
            }
            return bestIdx
        }

        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val longPress = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            val initialSet = latestSelection.toSet()
            // Не перехватываем первичный longClick (контекстное меню / выделение отдельного фото в альбоме #photo_X)
            if (initialSet.isEmpty()) return@awaitEachGesture
            val items = latestRenderItems
            if (items.isEmpty()) return@awaitEachGesture
            val anchorIdx = findIndexAtY(longPress.position.y)?.coerceIn(0, items.lastIndex) ?: return@awaitEachGesture
            val anchorMsg = items[anchorIdx].message
            val anchorId = anchorMsg.id

            // Если сообщение уже выбрано и у него есть текст/подпись, и палец не в левой полосе галочек,
            // отдаём жест родному Android TextView для выделения слов без конфликтов.
            if (anchorId in initialSet && anchorMsg.text.isNotBlank() && longPress.position.x > railWidthPx) {
                return@awaitEachGesture
            }

            // Если это альбом/группа и палец не в левой полосе галочек, не затираем выделение отдельных подэлементов
            val hasSubItems = anchorMsg.attachment is MessageAttachment.MediaAlbum ||
                anchorMsg.attachment is MessageAttachment.FileGroup ||
                anchorMsg.attachment is MessageAttachment.MusicGroup
            if (hasSubItems && longPress.position.x > railWidthPx) {
                return@awaitEachGesture
            }

            val selecting = anchorId !in initialSet
            var currentY = longPress.position.y
            var lastEmitted: Set<String>? = null

            fun applyRange(targetIdx: Int) {
                val curItems = latestRenderItems
                if (curItems.isEmpty()) return
                val lo = minOf(anchorIdx, targetIdx).coerceIn(0, curItems.lastIndex)
                val hi = maxOf(anchorIdx, targetIdx).coerceIn(0, curItems.lastIndex)
                val next = initialSet.toMutableSet()
                for (i in lo..hi) {
                    val id = curItems[i].message.id
                    if (selecting) next.add(id) else next.remove(id)
                }
                if (next != lastEmitted) {
                    lastEmitted = next
                    latestOnReplaceSelection(next)
                }
            }

            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            applyRange(anchorIdx)

            val autoScrollJob = scope.launch {
                while (isActive) {
                    val vpH = listState.layoutInfo.viewportSize.height.toFloat()
                    val scrollDelta = when {
                        currentY < edgePx && vpH > 0f -> {
                            val ratio = ((edgePx - currentY) / edgePx).coerceIn(0.15f, 1f)
                            maxScrollPx * ratio
                        }
                        currentY > vpH - edgePx && vpH > 0f -> {
                            val ratio = ((currentY - (vpH - edgePx)) / edgePx).coerceIn(0.15f, 1f)
                            -maxScrollPx * ratio
                        }
                        else -> 0f
                    }
                    if (scrollDelta != 0f) {
                        listState.scrollBy(scrollDelta)
                        findIndexAtY(currentY)?.let { applyRange(it) }
                    }
                    delay(16L)
                }
            }

            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    currentY = change.position.y
                    change.consume()
                    findIndexAtY(currentY)?.let { applyRange(it) }
                }
            } finally {
                autoScrollJob.cancel()
            }
        }
    }

    val isSelectionMode = selection.isNotEmpty()
    val hasAnyAnimating = animatingIds.isNotEmpty()

    CompositionLocalProvider(
        LocalIsListScrollingState provides scrollingState,
        LocalMessageTextSizeSp provides messageTextSizeSp,
        LocalAnimationsSettings provides animSettings,
        LocalAutoTranslateIncoming provides moduleSettings.autoTranslateIncoming
    ) {
    LazyColumn(
        state = listState,
        reverseLayout = true,
        modifier = Modifier
            .fillMaxSize()
            .then(dragSelectModifier)
            .then(
                if (isVideoCircleExpanded) {
                    Modifier.pointerInput(Unit) {
                        detectTapGestures(onTap = { onEmptyAreaTap() })
                    }
                } else Modifier
            ),
        contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = topPadding, bottom = bottomPadding)
    ) {
        if (isPeerTyping && groupDetails != null) {
            item(key = "typing_indicator_bubble") {
                TypingIndicatorBubble(
                    typingPeers = typingPeers,
                    fallbackName = typingSenderName ?: peerName,
                    fallbackAvatar = typingSenderAvatar
                )
            }
        }
        itemsIndexed(
            renderItems,
            key = { _, item -> item.message.id },
            contentType = { _, item ->
                item.message.attachment?.let { it::class.java } ?: String::class.java
            }
        ) { _, item ->
            val msgId = item.message.id
            Column(
                modifier = Modifier.padding(top = item.spacingAboveDp.dp)
            ) {
                if (item.dateChipAbove) {
                    DateChip(epochMs = item.message.epochMs)
                }

                if (item.unreadDividerAbove) {
                    UnreadDivider()
                }

                if (item.message.isSystemEvent || item.message.serviceAction != null) {
                    GroupServiceEventRow(
                        msg = item.message,
                        groupDetails = groupDetails,
                        groupAvatarUri = groupAvatarUri,
                        groupTitle = peerName,
                        onOpenPhoto = { uri -> onOpenUncompressedPhoto(item.message, uri) }
                    )
                    return@Column
                }

                val att = item.message.attachment
                val selectedSubIndices = if (isSelectionMode && (att is MessageAttachment.MediaAlbum || att is MessageAttachment.FileGroup || att is MessageAttachment.MusicGroup)) {
                    val (count, prefix) = when (att) {
                        is MessageAttachment.MediaAlbum -> att.items.size to "photo"
                        is MessageAttachment.FileGroup -> att.items.size to "file"
                        is MessageAttachment.MusicGroup -> att.items.size to "music"
                        else -> 0 to ""
                    }
                    if (msgId in selection) {
                        (0 until count).toSet()
                    } else {
                        (0 until count).filter { idx ->
                            "$msgId#${prefix}_$idx" in selection
                        }.toSet()
                    }
                } else {
                    emptySet()
                }

                val isBubbleSelected = if (isSelectionMode) {
                    when (att) {
                        is MessageAttachment.MediaAlbum -> (msgId in selection) || (att.items.isNotEmpty() && selectedSubIndices.size == att.items.size)
                        is MessageAttachment.FileGroup -> (msgId in selection) || (att.items.isNotEmpty() && selectedSubIndices.size == att.items.size)
                        is MessageAttachment.MusicGroup -> (msgId in selection) || (att.items.isNotEmpty() && selectedSubIndices.size == att.items.size)
                        else -> msgId in selection
                    }
                } else {
                    false
                }

                val replyMsg = remember(item.message.replyToId, messageById) {
                    item.message.replyToId?.let { messageById[it] }
                }
                val shouldAnimateAppear = if (hasAnyAnimating) animatingIds.containsKey(msgId) else false
                val onAppearFinished = remember(msgId) { { animatingIds.remove(msgId); Unit } }
                val onQuoteClickStable: (String) -> Unit = remember(msgId, displayIndexById) {
                    { originalId ->
                        onHighlightMessage(originalId)
                        val index = displayIndexById[originalId]
                        if (index != null) {
                            scope.launch {
                                runCatching {
                                    listState.animateScrollAndCenterItem(index = index)
                                }
                            }
                        }
                    }
                }

                val senderPid = remember(item.message.senderId) {
                    item.message.senderId?.trim()?.lowercase()?.removePrefix("dm_")?.removePrefix("p2p_")
                }
                val groupMember = remember(groupDetails, senderPid, item.message.senderName) {
                    val members = groupDetails?.members.orEmpty()
                    when {
                        !senderPid.isNullOrBlank() -> members.firstOrNull { m ->
                            m.id.trim().lowercase().removePrefix("dm_").removePrefix("p2p_") == senderPid
                        }
                        !item.message.senderName.isNullOrBlank() -> members.firstOrNull { m ->
                            m.name.equals(item.message.senderName, ignoreCase = true)
                        }
                        else -> null
                    }
                }
                val senderPeerState = senderPid?.let { peerStates[it] }
                val senderContact = remember(contacts, senderPid) {
                    senderPid?.let { pid ->
                        contacts.firstOrNull {
                            it.publicIdHex.equals(pid, ignoreCase = true) ||
                                it.id.removePrefix("dm_").equals(pid, ignoreCase = true)
                        }
                    }
                }
                val resolvedSenderName = groupMember?.name?.takeIf { it.isNotBlank() && !it.equals(senderPid?.take(10), true) }
                    ?: senderContact?.name?.takeIf { it.isNotBlank() }
                    ?: senderPeerState?.displayName?.takeIf { it.isNotBlank() }
                    ?: item.message.senderName?.takeIf { it.isNotBlank() }
                    ?: senderPid?.take(10)
                val resolvedSenderAvatar = if (senderPeerState?.peerHidesAvatar == true) {
                    null
                } else {
                    senderPeerState?.avatarSpec?.takeIf { it.isNotBlank() }
                        ?: senderContact?.avatarUri?.takeIf { it.isNotBlank() }
                        ?: groupMember?.avatarUri?.takeIf { it.isNotBlank() }
                        ?: item.message.senderAvatarUri?.takeIf { it.isNotBlank() }
                }
                val isRuLocale = com.anongram.app.core.i18n.LanguageSettingsStore.language.collectAsState().value !=
                    com.anongram.app.core.i18n.AppLanguage.EN
                val groupRoleLabel = remember(groupMember, isRuLocale) {
                    when {
                        groupMember == null -> null
                        !groupMember.customTag.isNullOrBlank() -> groupMember.customTag
                        groupMember.role == com.anongram.app.features.chats.group.domain.GroupMemberRole.OWNER ->
                            if (isRuLocale) "владелец" else "owner"
                        groupMember.role == com.anongram.app.features.chats.group.domain.GroupMemberRole.ADMIN ->
                            if (isRuLocale) "админ" else "admin"
                        else -> null
                    }
                }
                MessageBubble(
                    item = item,
                    replyTo = replyMsg,
                    peerName = peerName,
                    isGroupChat = groupDetails != null,
                    groupSenderName = resolvedSenderName,
                    groupSenderAvatarSpec = resolvedSenderAvatar,
                    groupSenderRoleTag = groupRoleLabel,
                    groupSenderTagColor = groupMember?.tagColor ?: -1,
                    onOpenGroupSender = groupMember?.id?.takeIf { memberId ->
                        senderPid != null && memberId.removePrefix("dm_").equals(senderPid, ignoreCase = true)
                    }?.let { memberId -> onOpenGroupMember?.let { open -> { open(memberId) } } },
                    searchQuery = searchQuery,
                    isSelectionMode = isSelectionMode,
                    isSelected = isBubbleSelected,
                    selectedPhotoIndices = selectedSubIndices,
                    isHighlighted = msgId == highlightedMessageId,
                    isPinned = pinnedIds.isNotEmpty() && msgId in pinnedIds,
                    shouldAnimateAppear = shouldAnimateAppear,
                    onAppearAnimationFinished = onAppearFinished,
                    onQuoteClick = onQuoteClickStable,
                    onClick = { topY, bottomY -> onClick(item.message, topY, bottomY) },
                    onLongClick = { onLongClick(item.message) },
                    onSwipeReply = { onSwipeReply(item.message) },
                    onReplySubItem = { subIdx -> onReplyMessage(item.message, subIdx) },
                    onToggleReaction = { emoji -> onToggleReaction(item.message.id, emoji) },
                    onSelect = { onSelectMessage(item.message.id) },
                    onToggleAlbumPhoto = { subIdx ->
                        when (att) {
                            is MessageAttachment.MediaAlbum ->
                                onToggleAlbumPhoto(item.message.id, subIdx, att.items.size)
                            is MessageAttachment.FileGroup ->
                                onToggleFileGroupItem(item.message.id, subIdx, att.items.size)
                            is MessageAttachment.MusicGroup ->
                                onToggleMusicGroupItem(item.message.id, subIdx, att.items.size)
                            else -> Unit
                        }
                    },
                    onEnterAlbumPhotoSelection = { subIdx ->
                        val prefix = when (att) {
                            is MessageAttachment.FileGroup -> "file"
                            is MessageAttachment.MusicGroup -> "music"
                            else -> "photo"
                        }
                        onEnterAlbumPhotoSelection("$msgId#${prefix}_$subIdx")
                    },
                    onPin = { onPinMessage(item.message.id) },
                    onEdit = { onEditMessage(item.message, null) },
                    onEditSubItem = { subIdx -> onEditMessage(item.message, subIdx) },
                    onRetry = { onRetryMessage(item.message.id) },
                    onOpenMediaViewer = { photoIdx -> onOpenMediaViewer(item.message, photoIdx) },
                    onOpenUncompressedPhoto = { uri -> onOpenUncompressedPhoto(item.message, uri) },
                    onOpenContactChat = onOpenContactChat,
                    onForwardSubItem = onForwardSubItem,
                    onDeleteSubItem = onDeleteSubItem,
                    onPlayVideoCircle = onPlayVideoCircle,
                    onPlayVoice = onPlayVoice,
                    onPlayMusic = onPlayMusic,
                    onOpenFullTextMessage = onOpenFullTextMessage,
                    onOpenGeoViewer = { onOpenGeoViewer(item.message) }
                )
            }
        }
    }
    }
}

private fun buildRenderItems(messages: List<ChatMessage>, firstUnreadId: String?): List<MessageRenderItem> =
    messages.mapIndexed { index, message ->
        val previous = messages.getOrNull(index - 1)
        val next = messages.getOrNull(index + 1)
        val groupedWithPrev = previous != null &&
            previous.direction == message.direction && previous.savedOrigin?.chatId == message.savedOrigin?.chatId && previous.savedOrigin?.wasMine == message.savedOrigin?.wasMine &&
            previous.savedOrigin?.authorId == message.savedOrigin?.authorId &&
            (message.epochMs - previous.epochMs) < GROUP_GAP_MS
        val groupedWithNext = next != null &&
            next.direction == message.direction && next.savedOrigin?.chatId == message.savedOrigin?.chatId && next.savedOrigin?.wasMine == message.savedOrigin?.wasMine &&
            next.savedOrigin?.authorId == message.savedOrigin?.authorId &&
            (next.epochMs - message.epochMs) < GROUP_GAP_MS
        MessageRenderItem(
            message = message,
            dateChipAbove = previous == null || !isSameDay(previous.epochMs, message.epochMs),
            unreadDividerAbove = message.id == firstUnreadId,
            isFirstInGroup = !groupedWithPrev,
            isLastInGroup = !groupedWithNext,
            spacingAboveDp = if (groupedWithPrev) 2 else 8
        )
    }.asReversed()

@Composable
private fun GroupServiceEventRow(
    msg: ChatMessage,
    groupDetails: com.anongram.app.features.chats.group.domain.GroupDetailsUi?,
    onOpenPhoto: (String) -> Unit,
    groupAvatarUri: String? = null,
    groupTitle: String = ""
) {
    val scheme = LocalAnonGramScheme.current
    val groupStrings = com.anongram.app.features.chats.group.i18n.GroupI18n.current
    if (msg.serviceAction == "GROUP_GREETING") {
        com.anongram.app.features.chats.group.settings.GroupGreetingCard(
            title = groupDetails?.title ?: groupTitle,
            text = msg.text,
            photoSpec = msg.senderAvatarUri.orEmpty(),
            modifier = Modifier.padding(vertical = 6.dp),
            avatarUri = groupAvatarUri
        )
        return
    }
    val label = com.anongram.app.features.chats.group.i18n.groupServiceLabel(msg, groupDetails, groupStrings)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp, horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(16.dp))
                .background(scheme.card.copy(alpha = 0.86f))
                .border(0.5.dp, scheme.cardBorder, RoundedCornerShape(16.dp))
                .padding(horizontal = 12.dp, vertical = 5.dp)
        ) {
            Text(
                text = label,
                color = scheme.textPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
        }
        val avSpec = msg.senderAvatarUri?.takeIf { it.isNotBlank() }
        if (msg.serviceAction == "AVATAR_UPDATED" && avSpec != null) {
            val av = remember(avSpec) {
                com.anongram.app.features.profile.avatar.ProfileAvatarStore.parseContactAvatarSpec(avSpec)
                    .takeIf { it !is com.anongram.app.features.profile.avatar.ProfileAvatar.None }
            }
            if (av != null) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .border(1.dp, scheme.cardBorder, CircleShape)
                        .clickable {
                            val rawUri = (av as? com.anongram.app.features.profile.avatar.ProfileAvatar.Photo)?.uriString
                                ?: (av as? com.anongram.app.features.profile.avatar.ProfileAvatar.Video)?.uriString
                            if (!rawUri.isNullOrBlank()) onOpenPhoto(rawUri)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    com.anongram.app.features.profile.avatar.ProfileAvatarView(
                        avatar = av,
                        displayName = groupDetails?.title.orEmpty(),
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyThreadHint() {
    val scheme = LocalAnonGramScheme.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                painter = painterResource(id = R.drawable.ic_stat_anongram),
                contentDescription = null,
                tint = scheme.accent.copy(alpha = 0.7f),
                modifier = Modifier.size(48.dp)
            )
            Spacer(modifier = Modifier.padding(top = 12.dp))
            Text(
                text = "Сообщений пока нет",
                color = scheme.textPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp
            )
            Spacer(modifier = Modifier.padding(top = 6.dp))
            Text(
                text = "Напишите первое зашифрованное сообщение",
                color = scheme.textSecondary,
                fontSize = 12.sp
            )
        }
    }
}

@Composable
private fun TypingIndicatorBubble(
    typingPeers: List<com.anongram.app.features.chats.messages.state.TypingPeerUi>,
    fallbackName: String,
    fallbackAvatar: String?
) {
    val scheme = LocalAnonGramScheme.current
    val inf = androidx.compose.animation.core.rememberInfiniteTransition(label = "chatTypingBubble")
    val d1 by inf.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            animation = androidx.compose.animation.core.tween(420),
            repeatMode = androidx.compose.animation.core.RepeatMode.Reverse,
            initialStartOffset = androidx.compose.animation.core.StartOffset(0)
        ),
        label = "td1"
    )
    val d2 by inf.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            animation = androidx.compose.animation.core.tween(420),
            repeatMode = androidx.compose.animation.core.RepeatMode.Reverse,
            initialStartOffset = androidx.compose.animation.core.StartOffset(140)
        ),
        label = "td2"
    )
    val d3 by inf.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            animation = androidx.compose.animation.core.tween(420),
            repeatMode = androidx.compose.animation.core.RepeatMode.Reverse,
            initialStartOffset = androidx.compose.animation.core.StartOffset(280)
        ),
        label = "td3"
    )
    val displayPeers = remember(typingPeers, fallbackName, fallbackAvatar) {
        if (typingPeers.isNotEmpty()) typingPeers.take(3)
        else listOf(com.anongram.app.features.chats.messages.state.TypingPeerUi("peer", fallbackName, fallbackAvatar))
    }
    val namesLabel = remember(typingPeers, fallbackName) {
        when {
            typingPeers.isEmpty() -> fallbackName
            typingPeers.size == 1 -> typingPeers[0].name
            typingPeers.size == 2 -> "${typingPeers[0].name}, ${typingPeers[1].name}"
            else -> "${typingPeers[0].name}, ${typingPeers[1].name} +${typingPeers.size - 2}"
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 6.dp, end = 64.dp, top = 6.dp, bottom = 4.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.Start
    ) {
        // Стек мини-аватарок (до 3 одновременно печатающих)
        Box(
            modifier = Modifier.width((28 + (displayPeers.size - 1) * 14).dp)
        ) {
            displayPeers.forEachIndexed { idx, tp ->
                val resolvedAvatar = remember(tp.avatarSpec) {
                    tp.avatarSpec?.takeIf { it.isNotBlank() }?.let {
                        com.anongram.app.features.profile.avatar.ProfileAvatarStore.parseContactAvatarSpec(it)
                    }?.takeIf { it !is com.anongram.app.features.profile.avatar.ProfileAvatar.None }
                }
                Box(
                    modifier = Modifier
                        .padding(start = (idx * 14).dp)
                        .size(28.dp)
                        .clip(androidx.compose.foundation.shape.CircleShape)
                        .background(scheme.accent.copy(alpha = 0.22f))
                        .border(1.2.dp, scheme.background, androidx.compose.foundation.shape.CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    if (resolvedAvatar != null) {
                        com.anongram.app.features.profile.avatar.ProfileAvatarView(
                            avatar = resolvedAvatar,
                            displayName = tp.name,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Text(
                            text = tp.name.take(1).uppercase().ifBlank { "?" },
                            color = scheme.accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
        Spacer(modifier = Modifier.width(6.dp))
        Column(
            modifier = Modifier
                .clip(
                    androidx.compose.foundation.shape.RoundedCornerShape(
                        topStart = 18.dp,
                        topEnd = 18.dp,
                        bottomEnd = 18.dp,
                        bottomStart = 6.dp
                    )
                )
                .background(scheme.card)
                .border(
                    0.6.dp,
                    scheme.cardBorder,
                    androidx.compose.foundation.shape.RoundedCornerShape(
                        topStart = 18.dp,
                        topEnd = 18.dp,
                        bottomEnd = 18.dp,
                        bottomStart = 6.dp
                    )
                )
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            if (namesLabel.isNotBlank()) {
                Text(
                    text = namesLabel,
                    color = scheme.accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
                Spacer(modifier = Modifier.height(4.dp))
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                listOf(d1, d2, d3).forEach { alphaVal ->
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .graphicsLayer {
                                alpha = alphaVal
                                val s = 0.78f + alphaVal * 0.28f
                                scaleX = s
                                scaleY = s
                            }
                            .clip(androidx.compose.foundation.shape.CircleShape)
                            .background(scheme.accent)
                    )
                }
            }
        }
    }
}
