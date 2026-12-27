package com.anongram.app.features.chats.mainmenu.components

import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.features.chats.group.i18n.GroupI18n
import com.anongram.app.features.chats.group.i18n.groupServiceLabel
import kotlinx.coroutines.flow.collect
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material.icons.outlined.VolumeOff
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.navigation.PhysicsSprings
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.chats.common.IChatSession
import com.anongram.app.features.chats.group.GroupChatSession
import com.anongram.app.features.chats.mainmenu.i18n.ChatsMenuI18n
import com.anongram.app.features.chats.ui.accentColor
import com.anongram.app.features.settings.chat_settings.data.ChatListSwipeAction
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Карточка строки чата в стиле Telegram:
 * - Всегда 3-строчная система: 1 строка название + 2 строки сообщение/черновик;
 * - Свайп влево (когда `!selectionMode`) тянется до конца и выполняет настроенное действие.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ChatListItemCard(
    session: IChatSession,
    timeLabel: String,
    selectionMode: Boolean,
    isSelected: Boolean,
    draftText: String? = null,
    isArchiveMode: Boolean = false,
    swipeAction: ChatListSwipeAction = ChatListSwipeAction.ARCHIVE,
    onSwipeArchive: (() -> Unit)? = null,
    onSwipeAction: (() -> Unit)? = null,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val strings = ChatsMenuI18n.current
    val accent = session.accentColor
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val group = session is com.anongram.app.features.chats.group.GroupChatSession
    val latestGroupMessage by androidx.compose.runtime.produceState<com.anongram.app.features.chats.messages.domain.ChatMessage?>(
        null, session.id, group, session.lastMessageEpochMs
    ) {
        value = null
        if (group) {
            suspend fun readLatest() = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                ChatsDbDao.loadMessages(session.id, 1).firstOrNull()
            }
            value = readLatest()
            ChatsDbDao.chatUpdatesFlow.collect { if (it == session.id) value = readLatest() }
        }
    }
    val event = latestGroupMessage?.takeIf { !it.serviceAction.isNullOrBlank() }
    val eventLabel = if (event != null) {
        val groups by com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.collectAsState()
        groupServiceLabel(event, groups[session.id], GroupI18n.current)
    } else null
    val scope = rememberCoroutineScope()

    val effectiveSwipeCallback = onSwipeAction ?: onSwipeArchive
    val swipeThresholdPx = with(density) { 84.dp.toPx() }
    var rowWidthPx by remember { mutableFloatStateOf(with(density) { 360.dp.toPx() }) }
    val offsetX = remember { Animatable(0f) }
    var hapticTriggered by remember { mutableStateOf(false) }

    val rowBg by animateColorAsState(
        targetValue = if (isSelected) {
            scheme.accent.copy(alpha = 0.14f)
        } else {
            scheme.background
        },
        animationSpec = tween(160),
        label = "chatRowBg"
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .onSizeChanged { rowWidthPx = it.width.toFloat().coerceAtLeast(1f) }
            .height(IntrinsicSize.Min)
    ) {
        // Фоновая плашка действия при свайпе влево до конца
        if (!selectionMode && effectiveSwipeCallback != null && offsetX.value < -4f) {
            val isReady = offsetX.value <= -swipeThresholdPx
            val (actionIcon, actionLabel, baseBg) = when (swipeAction) {
                ChatListSwipeAction.ARCHIVE -> Triple(
                    if (isArchiveMode) Icons.Outlined.Unarchive else Icons.Outlined.Inventory2,
                    if (isArchiveMode) strings.fromArchive else strings.toArchive,
                    scheme.accent
                )
                ChatListSwipeAction.MUTE -> Triple(
                    if (session.isMuted) Icons.Outlined.VolumeUp else Icons.Outlined.VolumeOff,
                    if (session.isMuted) strings.unmute else strings.mute,
                    scheme.accent
                )
                ChatListSwipeAction.PIN -> Triple(
                    Icons.Rounded.PushPin,
                    if (session.isPinned) strings.unpin else strings.pin,
                    scheme.accent
                )
                ChatListSwipeAction.READ -> Triple(
                    Icons.Rounded.DoneAll,
                    strings.markRead,
                    scheme.accent
                )
                ChatListSwipeAction.DELETE -> Triple(
                    Icons.Outlined.DeleteOutline,
                    if (session is GroupChatSession) strings.leaveGroup else strings.delete,
                    MaterialTheme.colorScheme.error
                )
            }
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        baseBg.copy(alpha = if (isReady) 0.96f else 0.72f)
                    )
                    .padding(horizontal = 20.dp),
                contentAlignment = Alignment.CenterEnd
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = actionIcon,
                        contentDescription = null,
                        tint = scheme.onAccent,
                        modifier = Modifier
                            .size(22.dp)
                            .then(
                                if (swipeAction == ChatListSwipeAction.PIN) Modifier.rotate(35f)
                                else Modifier
                            )
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = actionLabel,
                        color = scheme.onAccent,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(offsetX.value.roundToInt(), 0) }
                .background(rowBg)
                .then(
                    if (!selectionMode && effectiveSwipeCallback != null) {
                        Modifier.pointerInput(session.id, selectionMode, swipeAction, rowWidthPx) {
                            detectHorizontalDragGestures(
                                onDragEnd = {
                                    val shouldTrigger = offsetX.value <= -swipeThresholdPx
                                    hapticTriggered = false
                                    scope.launch {
                                        if (shouldTrigger) {
                                            effectiveSwipeCallback()
                                        }
                                        offsetX.animateTo(0f, PhysicsSprings.screenSpringSpec())
                                    }
                                },
                                onDragCancel = {
                                    hapticTriggered = false
                                    scope.launch {
                                        offsetX.animateTo(0f, PhysicsSprings.screenSpringSpec())
                                    }
                                },
                                onHorizontalDrag = { _, dragAmount ->
                                    // Свайп влево до конца (до талого)
                                    val next = (offsetX.value + dragAmount).coerceIn(-rowWidthPx, 0f)
                                    scope.launch { offsetX.snapTo(next) }
                                    if (next <= -swipeThresholdPx && !hapticTriggered) {
                                        hapticTriggered = true
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    } else if (next > -swipeThresholdPx) {
                                        hapticTriggered = false
                                    }
                                }
                            )
                        }
                    } else {
                        Modifier
                    }
                )
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ChatAvatar(
                session = session,
                accent = accent,
                isSelected = isSelected
            )

            Spacer(modifier = Modifier.width(13.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f, fill = false)
                    ) {
                        if (session.isPinned) {
                            Icon(
                                imageVector = Icons.Rounded.PushPin,
                                contentDescription = null,
                                tint = scheme.accent.copy(alpha = 0.85f),
                                modifier = Modifier
                                    .size(13.dp)
                                    .rotate(35f)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                        }
                        val deletedIds by com.anongram.app.features.chats.direct.DeletedAccountsStore.deletedIds.collectAsState()
                        val peerStates by com.anongram.app.features.chats.direct.PeerPresenceStore.peerStates.collectAsState()
                        val contacts by com.anongram.app.features.contacts.data.InMemoryContactRepository.contactsFlow.collectAsState()
                        val remotePeer = com.anongram.app.features.chats.direct.PeerPresenceStore.getPeerState(
                            rawPeerId = session.id,
                            fallbackFingerprint = session.fingerprint,
                            snapshot = peerStates
                        )
                        val savedContact = contacts.firstOrNull { c ->
                            com.anongram.app.features.chats.direct.PeerPresenceStore.matchesPeer(c.publicIdHex.ifBlank { c.id }, session.id) ||
                                (session.fingerprint.isNotBlank() &&
                                    com.anongram.app.features.chats.direct.PeerPresenceStore.matchesPeer(c.publicIdHex.ifBlank { c.fingerprint }, session.fingerprint))
                        }
                        val isPeerDeleted = com.anongram.app.features.chats.direct.DeletedAccountsStore.normalize(session.id) in deletedIds ||
                            com.anongram.app.features.chats.direct.DeletedAccountsStore.normalize(session.fingerprint) in deletedIds ||
                            (remotePeer.publicId.isNotBlank() && remotePeer.publicId in deletedIds)
                        val displayTitle = when {
                            session.id == "0" -> com.anongram.app.features.chats.saved.i18n.SavedI18n.current.title
                            group -> session.title
                            isPeerDeleted -> com.anongram.app.features.chats.direct.DeletedAccountI18n.deletedAccountLabel
                            remotePeer.isBlockedByPeer && savedContact == null -> session.fingerprint.ifBlank { session.id.removePrefix("dm_") }
                            savedContact != null && savedContact.name.isNotBlank() -> savedContact.name
                            remotePeer.displayName.isNotBlank() -> remotePeer.displayName
                            remotePeer.handle.isNotBlank() -> remotePeer.handle.removePrefix("@")
                            else -> session.title
                        }
                        Text(
                            text = displayTitle,
                            fontWeight = FontWeight.Bold,
                            color = if (isPeerDeleted) scheme.textSecondary else scheme.textPrimary,
                            fontSize = 14.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (session.id.startsWith("p2p_", ignoreCase = true)) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(scheme.accent.copy(alpha = 0.16f))
                                    .border(0.6.dp, scheme.accent.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                                    .padding(horizontal = 6.dp, vertical = 1.dp)
                            ) {
                                Text(
                                    text = "P2P",
                                    color = scheme.accent,
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        val transferState by com.anongram.app.features.transfer.TransferProgressRegistry.state.collectAsState()
                        if (transferState.isChatSyncing(session.id)) {
                            Spacer(modifier = Modifier.width(6.dp))
                            androidx.compose.material3.CircularProgressIndicator(
                                strokeWidth = 1.6.dp,
                                color = scheme.accent,
                                modifier = Modifier.size(11.dp)
                            )
                        }
                    }
                    if (session.lastMessagePreview.isNotEmpty() || latestGroupMessage != null) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = timeLabel,
                            color = scheme.textMuted,
                            fontSize = 11.sp
                        )
                    }
                }

                Spacer(modifier = Modifier.height(3.dp))

                val att = latestGroupMessage?.attachment ?: session.lastMessageAttachment
                val cleanPreview = (latestGroupMessage?.text ?: session.lastMessagePreview).trim()
                val looksLikeProtocol = cleanPreview.equals(session.securityLabel, ignoreCase = true) ||
                    cleanPreview.contains("ML-KEM", ignoreCase = true) ||
                    cleanPreview.contains("Kyber", ignoreCase = true) ||
                    cleanPreview.contains("Ratchet", ignoreCase = true) ||
                    cleanPreview.contains("E2EE", ignoreCase = true) ||
                    cleanPreview.contains("SHA-256", ignoreCase = true) ||
                    cleanPreview.contains("zk-SNARK", ignoreCase = true) ||
                    cleanPreview.contains("obfs4", ignoreCase = true) ||
                    cleanPreview.contains("X3DH", ignoreCase = true) ||
                    cleanPreview.contains("ChaCha20", ignoreCase = true) ||
                    cleanPreview.contains("SAS", ignoreCase = false) ||
                    cleanPreview.contains("0x", ignoreCase = true)

                val attachmentFallbackLabel = when (att) {
                    is com.anongram.app.features.chats.messages.domain.MessageAttachment.Photo ->
                        if (att.isVideo) "Видео" else "Фото"
                    is com.anongram.app.features.chats.messages.domain.MessageAttachment.MediaAlbum -> "Альбом"
                    is com.anongram.app.features.chats.messages.domain.MessageAttachment.VideoCircle -> "Видеосообщение"
                    is com.anongram.app.features.chats.messages.domain.MessageAttachment.Voice -> "Голосовое сообщение"
                    is com.anongram.app.features.chats.messages.domain.MessageAttachment.File,
                    is com.anongram.app.features.chats.messages.domain.MessageAttachment.FileGroup -> "Файл"
                    is com.anongram.app.features.chats.messages.domain.MessageAttachment.Music,
                    is com.anongram.app.features.chats.messages.domain.MessageAttachment.MusicGroup -> "Музыка"
                    is com.anongram.app.features.chats.messages.domain.MessageAttachment.Contact -> "Контакт"
                    is com.anongram.app.features.chats.messages.domain.MessageAttachment.Geo -> "Геолокация"
                    is com.anongram.app.features.chats.messages.domain.MessageAttachment.Sticker -> att.symbol
                    null -> ""
                }

                val deletedIdsBottom by com.anongram.app.features.chats.direct.DeletedAccountsStore.deletedIds.collectAsState()
                val isPeerDeletedRow = com.anongram.app.features.chats.direct.DeletedAccountsStore.normalize(session.id) in deletedIdsBottom ||
                    com.anongram.app.features.chats.direct.DeletedAccountsStore.normalize(session.fingerprint) in deletedIdsBottom
                val typingPeers by com.anongram.app.features.transfer.MultiDeviceChatSyncManager.typingPeers.collectAsState()
                val appLang by com.anongram.app.core.i18n.LanguageSettingsStore.language.collectAsState()
                val isRu = appLang == com.anongram.app.core.i18n.AppLanguage.RU
                val cleanPeerPid = session.id.removePrefix("dm_").trim().lowercase()
                val fpPeerPid = session.fingerprint.removePrefix("0x").trim().lowercase()
                val isPeerTyping = !isPeerDeletedRow && (typingPeers[cleanPeerPid] != null || (fpPeerPid.isNotBlank() && typingPeers[fpPeerPid] != null))

                val hasMediaThumb = !isPeerTyping && draftText.isNullOrBlank() && (
                    att is com.anongram.app.features.chats.messages.domain.MessageAttachment.Photo ||
                        att is com.anongram.app.features.chats.messages.domain.MessageAttachment.MediaAlbum ||
                        att is com.anongram.app.features.chats.messages.domain.MessageAttachment.VideoCircle
                    )

                val preview = when {
                    isPeerTyping -> buildAnnotatedString {
                        withStyle(SpanStyle(color = scheme.accent, fontWeight = FontWeight.Medium)) {
                            append(if (isRu) "печатает…" else "typing…")
                        }
                    }
                    !draftText.isNullOrBlank() -> buildAnnotatedString {
                        withStyle(SpanStyle(color = scheme.accent, fontWeight = FontWeight.SemiBold)) {
                            append(strings.draftPrefix)
                        }
                        withStyle(SpanStyle(color = scheme.textSecondary)) {
                            append(draftText)
                        }
                    }
                    !eventLabel.isNullOrBlank() -> buildAnnotatedString { append(eventLabel) }
                    cleanPreview.isNotEmpty() && (group || !looksLikeProtocol) -> buildAnnotatedString {
                        append(cleanPreview)
                    }
                    attachmentFallbackLabel.isNotEmpty() -> buildAnnotatedString {
                        withStyle(SpanStyle(color = scheme.accent)) {
                            append(attachmentFallbackLabel)
                        }
                    }
                    else -> null
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Row(
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (hasMediaThumb && att != null) {
                            com.anongram.app.features.chats.input.reply.ReplyAttachmentMiniThumb(
                                message = com.anongram.app.features.chats.messages.domain.ChatMessage(
                                    id = "list_thumb_${session.id}",
                                    direction = com.anongram.app.features.chats.messages.domain.MessageDirection.OUTGOING,
                                    epochMs = session.lastMessageEpochMs,
                                    attachment = att
                                ),
                                accent = accent,
                                size = 18.dp
                            )
                        }
                        if (isPeerTyping) {
                            val inf = androidx.compose.animation.core.rememberInfiniteTransition(label = "listTypingDots")
                            val d1 by inf.animateFloat(
                                initialValue = 0.25f,
                                targetValue = 1f,
                                animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                                    animation = androidx.compose.animation.core.tween(450),
                                    repeatMode = androidx.compose.animation.core.RepeatMode.Reverse,
                                    initialStartOffset = androidx.compose.animation.core.StartOffset(0)
                                ),
                                label = "ld1"
                            )
                            val d2 by inf.animateFloat(
                                initialValue = 0.25f,
                                targetValue = 1f,
                                animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                                    animation = androidx.compose.animation.core.tween(450),
                                    repeatMode = androidx.compose.animation.core.RepeatMode.Reverse,
                                    initialStartOffset = androidx.compose.animation.core.StartOffset(150)
                                ),
                                label = "ld2"
                            )
                            val d3 by inf.animateFloat(
                                initialValue = 0.25f,
                                targetValue = 1f,
                                animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                                    animation = androidx.compose.animation.core.tween(450),
                                    repeatMode = androidx.compose.animation.core.RepeatMode.Reverse,
                                    initialStartOffset = androidx.compose.animation.core.StartOffset(300)
                                ),
                                label = "ld3"
                            )
                            Column {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Text(
                                        text = if (isRu) "печатает" else "typing",
                                        color = scheme.accent,
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 12.5.sp,
                                        lineHeight = 16.5.sp,
                                        maxLines = 1
                                    )
                                    Spacer(modifier = Modifier.width(1.dp))
                                    listOf(d1, d2, d3).forEach { alphaDot ->
                                        Box(
                                            modifier = Modifier
                                                .size(4.5.dp)
                                                .clip(CircleShape)
                                                .background(scheme.accent.copy(alpha = alphaDot))
                                        )
                                    }
                                }
                                Text(text = "", fontSize = 12.5.sp, lineHeight = 16.5.sp)
                            }
                        } else if (preview != null) {
                            Text(
                                text = preview,
                                color = scheme.textSecondary,
                                fontSize = 12.5.sp,
                                lineHeight = 16.5.sp,
                                minLines = 2,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        } else {
                            Text(
                                text = "",
                                color = scheme.textMuted,
                                fontSize = 12.5.sp,
                                lineHeight = 16.5.sp,
                                minLines = 2,
                                maxLines = 2
                            )
                        }
                    }

                    ChatTrailingBadges(session = session)
                }
            }
        }
    }
}
