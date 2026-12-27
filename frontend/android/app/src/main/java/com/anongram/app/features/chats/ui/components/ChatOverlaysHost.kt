package com.anongram.app.features.chats.ui.components

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.zIndex
import com.anongram.app.features.chats.attach.api.AttachSheet
import com.anongram.app.features.chats.attach.AttachTab
import com.anongram.app.features.chats.common.IChatSession
import com.anongram.app.features.chats.media.MediaCompressor
import com.anongram.app.features.chats.mediaeditor.api.EditableMediaItem
import com.anongram.app.features.chats.mediaeditor.api.MediaEditorScreen
import com.anongram.app.features.chats.media.player.ChatAudioController
import com.anongram.app.features.chats.media.player.ChatMusicPlayerSheet
import com.anongram.app.features.chats.media.player.MusicFullScreenPlayer
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import com.anongram.app.features.chats.messages.domain.MessageDirection
import com.anongram.app.features.chats.messages.domain.resolveSubItem
import com.anongram.app.features.chats.messages.state.ChatMessagesUiState
import com.anongram.app.features.chats.messages.state.ChatMessagesViewModel
import com.anongram.app.features.chats.tools.DeleteMessageDialog
import com.anongram.app.features.chats.tools.ForwardTargetPickerScreen
import com.anongram.app.features.chats.tools.MessageContextMenu
import com.anongram.app.features.chats.tools.PinnedMessagesScreen
import com.anongram.app.features.chats.ui.animateScrollAndCenterItem
import com.anongram.app.features.chats.ui.animations.LocalMessageSnapshotRegistry
import com.anongram.app.features.chats.ui.components.bubble.MessageFullTextViewerModal
import com.anongram.app.features.chats.ui.components.bubble.saveMessageMediaToDevice
import com.anongram.app.features.chats.ui.components.bubble.shareMessageMediaSystem
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import com.anongram.app.features.chats.input.ChatImeMetrics
import com.anongram.app.features.chats.input.attach.formatFullEditorMessageText
import com.anongram.app.features.chats.input.attach.mapSingleReplaceDraft
import com.anongram.app.features.chats.input.attach.sendAttachDraftsToChat
import com.anongram.app.features.chats.input.banner.ChatActionBannerBus
import com.anongram.app.features.chats.input.editor.ChatFullTextEditorScreen
import com.anongram.app.features.chats.input.reply.ReplyPreviewDialog
import com.anongram.app.features.chats.viewer.ChatGeoViewerScreen
import com.anongram.app.features.chats.viewer.ChatMediaFullscreenViewer
import com.anongram.app.features.wallpapers.api.WallpaperRoute
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Хост полноэкранных оверлеев и модальных диалогов чата,
 * разбитый на компактные функции для низкого числа Dalvik-регистров.
 */
@Composable
internal fun ChatOverlaysHost(
    session: IChatSession,
    state: ChatMessagesUiState,
    viewModel: ChatMessagesViewModel,
    listState: LazyListState,
    audioController: ChatAudioController,
    imeMetrics: ChatImeMetrics,
    inputFocusRequester: FocusRequester,
    activeSessions: List<IChatSession>,
    onOpenTargetSession: (IChatSession) -> Unit,
    onOpenDirectPeer: (name: String, handleOrPhone: String, onSessionReady: (IChatSession) -> Unit) -> Unit,
    isFullEditorOpen: Boolean,
    onCloseFullEditor: () -> Unit,
    isWallpaperOpen: Boolean,
    onCloseWallpaper: () -> Unit,
    isReplyPreviewOpen: Boolean,
    onCloseReplyPreview: () -> Unit,
    isReplaceAttachSheetOpen: Boolean,
    replaceInitialTab: AttachTab,
    onCloseReplaceAttach: () -> Unit,
    isEditMediaEditorOpen: Boolean = false,
    onCloseEditMediaEditor: () -> Unit = {},
    forwardingMessageIds: List<String>?,
    onStartForward: (List<String>) -> Unit,
    onCloseForward: () -> Unit,
    viewingMediaMessage: ChatMessage?,
    viewingMediaInitialIndex: Int,
    viewingOverrideSingleUri: String?,
    viewingMediaNewestFirst: Boolean = false,
    wasKeyboardOpenBeforeViewer: Boolean,
    onUpdateMediaViewer: (ChatMessage?) -> Unit,
    onCloseMediaViewer: (restoreKeyboard: Boolean) -> Unit,
    actionMenuAnchorTopY: Float,
    actionMenuAnchorBottomY: Float,
    isMusicSheetOpen: Boolean,
    isAudioSheetOpen: Boolean,
    isAudioFullScreenOpen: Boolean,
    onCloseMusicSheet: () -> Unit,
    fullTextMessageModal: ChatMessage?,
    onCloseFullTextModal: () -> Unit,
    viewingGeoMessage: ChatMessage? = null,
    onCloseGeoViewer: () -> Unit = {},
    onBeforeShowInChat: () -> Unit = {}
) {
    ChatInputAndMediaOverlays(
        session = session,
        state = state,
        viewModel = viewModel,
        listState = listState,
        imeMetrics = imeMetrics,
        inputFocusRequester = inputFocusRequester,
        isFullEditorOpen = isFullEditorOpen,
        onCloseFullEditor = onCloseFullEditor,
        isReplyPreviewOpen = isReplyPreviewOpen,
        onCloseReplyPreview = onCloseReplyPreview,
        isReplaceAttachSheetOpen = isReplaceAttachSheetOpen,
        replaceInitialTab = replaceInitialTab,
        onCloseReplaceAttach = onCloseReplaceAttach,
        isEditMediaEditorOpen = isEditMediaEditorOpen,
        onCloseEditMediaEditor = onCloseEditMediaEditor,
        viewingMediaMessage = viewingMediaMessage,
        viewingMediaInitialIndex = viewingMediaInitialIndex,
        viewingOverrideSingleUri = viewingOverrideSingleUri,
        viewingMediaNewestFirst = viewingMediaNewestFirst,
        wasKeyboardOpenBeforeViewer = wasKeyboardOpenBeforeViewer,
        onUpdateMediaViewer = onUpdateMediaViewer,
        onCloseMediaViewer = onCloseMediaViewer,
        onStartForward = onStartForward,
        onBeforeShowInChat = onBeforeShowInChat
    )

    ChatMessageActionAndSettingsOverlays(
        session = session,
        state = state,
        viewModel = viewModel,
        listState = listState,
        inputFocusRequester = inputFocusRequester,
        activeSessions = activeSessions,
        onOpenTargetSession = onOpenTargetSession,
        onOpenDirectPeer = onOpenDirectPeer,
        actionMenuAnchorTopY = actionMenuAnchorTopY,
        actionMenuAnchorBottomY = actionMenuAnchorBottomY,
        forwardingMessageIds = forwardingMessageIds,
        onStartForward = onStartForward,
        onCloseForward = onCloseForward,
        isWallpaperOpen = isWallpaperOpen,
        onCloseWallpaper = onCloseWallpaper
    )

    ChatPlayerAndTextOverlays(
        state = state,
        viewModel = viewModel,
        listState = listState,
        audioController = audioController,
        isMusicSheetOpen = isMusicSheetOpen,
        isAudioSheetOpen = isAudioSheetOpen,
        isAudioFullScreenOpen = isAudioFullScreenOpen,
        onCloseMusicSheet = onCloseMusicSheet,
        onStartForward = onStartForward,
        fullTextMessageModal = fullTextMessageModal,
        onCloseFullTextModal = onCloseFullTextModal
    )

    val geoAtt = viewingGeoMessage?.attachment as? MessageAttachment.Geo
    if (viewingGeoMessage != null && geoAtt != null) {
        ChatGeoViewerScreen(
            message = viewingGeoMessage,
            geo = geoAtt,
            peerName = session.title,
            onBack = onCloseGeoViewer
        )
    }
}

@Composable
private fun ChatInputAndMediaOverlays(
    session: IChatSession,
    state: ChatMessagesUiState,
    viewModel: ChatMessagesViewModel,
    listState: LazyListState,
    imeMetrics: ChatImeMetrics,
    inputFocusRequester: FocusRequester,
    isFullEditorOpen: Boolean,
    onCloseFullEditor: () -> Unit,
    isReplyPreviewOpen: Boolean,
    onCloseReplyPreview: () -> Unit,
    isReplaceAttachSheetOpen: Boolean,
    replaceInitialTab: AttachTab,
    onCloseReplaceAttach: () -> Unit,
    isEditMediaEditorOpen: Boolean = false,
    onCloseEditMediaEditor: () -> Unit = {},
    viewingMediaMessage: ChatMessage?,
    viewingMediaInitialIndex: Int,
    viewingOverrideSingleUri: String?,
    viewingMediaNewestFirst: Boolean = false,
    wasKeyboardOpenBeforeViewer: Boolean,
    onUpdateMediaViewer: (ChatMessage?) -> Unit,
    onCloseMediaViewer: (restoreKeyboard: Boolean) -> Unit,
    onStartForward: (List<String>) -> Unit,
    onBeforeShowInChat: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyboardController = LocalSoftwareKeyboardController.current
    var viewerEditTarget by remember { mutableStateOf<Pair<ChatMessage, String>?>(null) }

    if (isFullEditorOpen) {
        ChatFullTextEditorScreen(
            initialText = state.input,
            onClose = { textAfterEdit ->
                viewModel.onInputChange(textAfterEdit)
                onCloseFullEditor()
            },
            onOpenNativeAttach = {
                if (imeMetrics.isKeyboardVisible) {
                    imeMetrics.imeState.wasKeyboardOpenWhenAttached = true
                    imeMetrics.imeState.frozenKeyboardHeightPx = imeMetrics.imeState.lastKeyboardHeightPx
                } else {
                    imeMetrics.imeState.wasKeyboardOpenWhenAttached = false
                    imeMetrics.imeState.frozenKeyboardHeightPx = 0
                }
                viewModel.openAttach()
            },
            onSend = { textToSend, format, language, attachment ->
                val formattedToSend = formatFullEditorMessageText(textToSend, format, language)
                if (attachment != null) {
                    viewModel.sendAttachment(attachment, caption = formattedToSend)
                } else {
                    viewModel.onInputChange(formattedToSend)
                    viewModel.send()
                }
                onCloseFullEditor()
                scope.launch { listState.animateScrollToItem(0) }
            }
        )
    }

    if (state.isAttachOpen) {
        AttachSheet(
            visible = true,
            chatId = session.id,
            recipientName = session.title,
            keyboardHeightPx = imeMetrics.imeState.frozenKeyboardHeightPx,
            wasKeyboardOpen = imeMetrics.imeState.wasKeyboardOpenWhenAttached,
            onRestoreKeyboard = {
                runCatching {
                    inputFocusRequester.requestFocus()
                    keyboardController?.show()
                }
            },
            onDismiss = {
                imeMetrics.imeState.wasKeyboardOpenWhenAttached = false
                imeMetrics.imeState.frozenKeyboardHeightPx = 0
                viewModel.closeAttach()
            },
            onSend = { drafts ->
                imeMetrics.imeState.wasKeyboardOpenWhenAttached = false
                imeMetrics.imeState.frozenKeyboardHeightPx = 0
                viewModel.closeAttach()
                viewModel.dispatchBackgroundAttachDrafts(context, drafts)
            }
        )
    }

    if (isReplaceAttachSheetOpen) {
        AttachSheet(
            visible = true,
            chatId = session.id,
            recipientName = session.title,
            initialTab = replaceInitialTab,
            isSingleReplaceMode = true,
            keyboardHeightPx = imeMetrics.imeState.frozenKeyboardHeightPx,
            wasKeyboardOpen = imeMetrics.imeState.wasKeyboardOpenWhenAttached,
            onRestoreKeyboard = {
                runCatching {
                    inputFocusRequester.requestFocus()
                    keyboardController?.show()
                }
            },
            onSingleReplace = { draft ->
                imeMetrics.imeState.wasKeyboardOpenWhenAttached = false
                imeMetrics.imeState.frozenKeyboardHeightPx = 0
                onCloseReplaceAttach()
                val (newAttachment, sheetCaption) = mapSingleReplaceDraft(draft)
                if (newAttachment != null) {
                    viewModel.replaceEditingAttachment(newAttachment, sheetCaption?.ifBlank { null })
                }
            },
            onDismiss = {
                imeMetrics.imeState.wasKeyboardOpenWhenAttached = false
                imeMetrics.imeState.frozenKeyboardHeightPx = 0
                onCloseReplaceAttach()
            },
            onSend = {}
        )
    }

    if (isReplyPreviewOpen && state.replyTo != null) {
        ReplyPreviewDialog(
            chatId = session.id,
            replyMessage = state.replyTo,
            replyToSubIndex = state.replyToSubIndex,
            peerName = session.title,
            onRemoveReply = {
                viewModel.cancelReply()
                onCloseReplyPreview()
            },
            onJumpToMessage = {
                val targetId = state.replyTo.id
                viewModel.highlightMessage(targetId)
                val index = state.messages.asReversed().indexOfFirst { it.id == targetId }
                if (index >= 0) {
                    scope.launch {
                        runCatching { listState.animateScrollAndCenterItem(index) }
                    }
                }
                onCloseReplyPreview()
            },
            onDismiss = onCloseReplyPreview
        )
    }

    fun closeViewerAndRestoreIme() {
        val shouldRestore = wasKeyboardOpenBeforeViewer
        onCloseMediaViewer(false)
        if (shouldRestore) {
            scope.launch {
                delay(80)
                runCatching {
                    inputFocusRequester.requestFocus()
                    keyboardController?.show()
                }
            }
        }
    }

    LaunchedEffect(state.messages, viewingMediaMessage) {
        val current = viewingMediaMessage ?: return@LaunchedEffect
        val updated = state.messages.firstOrNull { it.id == current.id }
        if (updated == null) {
            closeViewerAndRestoreIme()
        } else if (updated != current) {
            onUpdateMediaViewer(updated)
        }
    }

    viewingMediaMessage?.let { mediaMessage ->
        ChatMediaFullscreenViewer(
            message = mediaMessage,
            initialPhotoIndex = viewingMediaInitialIndex,
            peerName = session.title,
            allChatMessages = state.messages,
            overrideSingleUri = viewingOverrideSingleUri,
            newestFirst = viewingMediaNewestFirst,
            onClose = { closeViewerAndRestoreIme() },
            onShowInChat = { msg ->
                onBeforeShowInChat()
                closeViewerAndRestoreIme()
                viewModel.highlightMessage(msg.id)
                val index = state.messages.asReversed().indexOfFirst { it.id == msg.id }
                if (index >= 0) {
                    scope.launch {
                        runCatching { listState.animateScrollAndCenterItem(index) }
                    }
                }
            },
            onReply = { msg, subIdx ->
                onCloseMediaViewer(false)
                viewModel.startReply(msg, subIdx)
                scope.launch {
                    delay(80)
                    runCatching {
                        inputFocusRequester.requestFocus()
                        keyboardController?.show()
                    }
                }
            },
            onForward = { ids ->
                onCloseMediaViewer(false)
                onStartForward(ids)
            },
            onEditPhoto = { msg, uriStr ->
                viewerEditTarget = msg to uriStr
            },
            onRequestDelete = { msg, photoIdx ->
                when (msg.attachment) {
                    is MessageAttachment.MediaAlbum -> viewModel.requestDelete(listOf("${msg.id}#photo_$photoIdx"))
                    is MessageAttachment.FileGroup -> viewModel.requestDelete(listOf("${msg.id}#file_$photoIdx"))
                    else -> viewModel.requestDelete(listOf(msg.id))
                }
            }
        )
    }

    // Редактор фото/видео из полноэкранного просмотра в чате (своё -> замена, собеседника -> отправка от моего имени)
    viewerEditTarget?.let { (msg, uriStr) ->
        val parsedUri = runCatching { Uri.parse(uriStr) }.getOrNull()
        if (parsedUri != null) {
            val isVid = when (val att = msg.attachment) {
                is MessageAttachment.Photo -> att.isVideo
                is MessageAttachment.MediaAlbum -> att.items.firstOrNull { it.uri == uriStr }?.isVideo == true
                else -> false
            }
            val prevEditState = com.anongram.app.features.chats.mediaeditor.model.VideoLiveEditRegistry.getState(uriStr)
                ?: com.anongram.app.features.chats.mediaeditor.model.PhotoEditState()
            MediaEditorScreen(
                items = listOf(
                    EditableMediaItem(
                        uri = parsedUri,
                        isVideo = isVid,
                        editState = prevEditState
                    )
                ),
                recipientName = session.title,
                onSend = { editedList ->
                    val edited = editedList.firstOrNull()
                    if (edited != null) {
                        val photoAtt = MessageAttachment.Photo(
                            label = if (edited.isVideo) "Видео" else "Фото",
                            colorSeed = 0,
                            isVideo = edited.isVideo,
                            uri = edited.uri.toString(),
                            coverUri = edited.coverUri?.toString()
                        )
                        if (msg.direction == MessageDirection.OUTGOING) {
                            viewModel.startEdit(msg)
                            viewModel.replaceEditingAttachment(
                                photoAtt,
                                edited.caption.ifBlank { null }
                            )
                        } else {
                            viewModel.sendAttachment(photoAtt, edited.caption)
                            scope.launch {
                                runCatching { listState.scrollToItem(0) }
                            }
                        }
                    }
                    viewerEditTarget = null
                    onCloseMediaViewer(false)
                },
                onAddMore = { viewerEditTarget = null },
                onBack = { viewerEditTarget = null },
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(400f)
            )
        }
    }

    // Редактор фото/видео по кнопке кисточки в FusedEditBar (повторное редактирование сообщения)
    val editingMsg = state.editing
    if (isEditMediaEditorOpen && editingMsg != null) {
        val (editUriStr, editIsVideo) = when (val att = editingMsg.attachment) {
            is MessageAttachment.Photo -> att.uri to att.isVideo
            is MessageAttachment.MediaAlbum -> {
                val sub = att.items.getOrNull(state.editingSubIndex ?: 0)
                sub?.uri to (sub?.isVideo == true)
            }
            else -> null to false
        }
        val parsedUri = editUriStr?.let { runCatching { Uri.parse(it) }.getOrNull() }
        if (parsedUri != null) {
            // Reset crop rotation to 0 if the video file at parsedUri already has the rotation remuxed into its container,
            // while preserving any live strokes, text, adjustments, curves, and blur from VideoLiveEditRegistry!
            val prevState = com.anongram.app.features.chats.mediaeditor.model.VideoLiveEditRegistry.getState(editUriStr)
            val initialEditState = prevState?.copy(
                crop = prevState.crop.copy(baseRotation90 = 0)
            ) ?: com.anongram.app.features.chats.mediaeditor.model.PhotoEditState()

            MediaEditorScreen(
                items = listOf(
                    EditableMediaItem(
                        uri = parsedUri,
                        isVideo = editIsVideo,
                        caption = state.input,
                        editState = initialEditState
                    )
                ),
                recipientName = session.title,
                onSend = { editedList ->
                    val edited = editedList.firstOrNull()
                    if (edited != null) {
                        viewModel.replaceEditingAttachment(
                            MessageAttachment.Photo(
                                label = if (edited.isVideo) "Видео" else "Фото",
                                colorSeed = 0,
                                isVideo = edited.isVideo,
                                uri = edited.uri.toString(),
                                coverUri = edited.coverUri?.toString()
                            ),
                            edited.caption.ifBlank { null }
                        )
                    }
                    onCloseEditMediaEditor()
                },
                onAddMore = { onCloseEditMediaEditor() },
                onBack = { onCloseEditMediaEditor() },
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(400f)
            )
        }
    }
}

@Composable
private fun ChatMessageActionAndSettingsOverlays(
    session: IChatSession,
    state: ChatMessagesUiState,
    viewModel: ChatMessagesViewModel,
    listState: LazyListState,
    inputFocusRequester: FocusRequester,
    activeSessions: List<IChatSession>,
    onOpenTargetSession: (IChatSession) -> Unit,
    onOpenDirectPeer: (name: String, handleOrPhone: String, onSessionReady: (IChatSession) -> Unit) -> Unit,
    actionMenuAnchorTopY: Float,
    actionMenuAnchorBottomY: Float,
    forwardingMessageIds: List<String>?,
    onStartForward: (List<String>) -> Unit,
    onCloseForward: () -> Unit,
    isWallpaperOpen: Boolean,
    onCloseWallpaper: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val groupsMap by com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.collectAsState()
    val groupDetails = if (session is com.anongram.app.features.chats.group.GroupChatSession) groupsMap[session.id] else null
    val myPublicId = remember(context) {
        com.anongram.app.features.auth.data.crypto.KeystoreVault(context).loadIdentity()?.publicId.orEmpty()
    }
    val isGroupPrivileged = groupDetails?.members?.any {
        it.id == myPublicId &&
            (it.role == com.anongram.app.features.chats.group.domain.GroupMemberRole.OWNER ||
                it.role == com.anongram.app.features.chats.group.domain.GroupMemberRole.ADMIN)
    } == true
    val copyRestricted = LocalChatProtectContent.current

    state.actionMenuFor?.let { message ->
        MessageContextMenu(
            message = message,
            anchorTopYPx = actionMenuAnchorTopY,
            anchorBottomYPx = actionMenuAnchorBottomY,
            isPinned = state.pinnedIds.contains(message.id),
            onReaction = { emoji ->
                viewModel.toggleReaction(message.id, emoji)
                viewModel.closeActionMenu()
            },
            onReply = {
                viewModel.startReply(message)
                runCatching { inputFocusRequester.requestFocus() }
                keyboardController?.show()
            },
            onCopy = {
                if (copyRestricted) {
                    viewModel.closeActionMenu()
                    android.widget.Toast.makeText(context, "Копирование запрещено настройками группы", android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    val rawCopyText = when (val att = message.attachment) {
                        is MessageAttachment.Contact -> message.text.ifBlank { "${att.name}: ${att.phone}" }
                        is MessageAttachment.Geo -> message.text.ifBlank { att.address }
                        else -> message.text
                    }
                    val cleanCopyText = com.anongram.app.features.chats.input.bar.stripRichFormattingForClipboard(rawCopyText)
                    clipboard.setText(AnnotatedString(cleanCopyText))
                    viewModel.closeActionMenu()
                    ChatActionBannerBus.show(Icons.Outlined.ContentCopy) { it.bannerCopiedToClipboard }
                }
            },
            onSave = {
                viewModel.closeActionMenu()
                if (copyRestricted) {
                    android.widget.Toast.makeText(context, "Сохранение запрещено настройками группы", android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    scope.launch { saveMessageMediaToDevice(context, message) }
                }
            },
            onShare = {
                viewModel.closeActionMenu()
                if (copyRestricted) {
                    android.widget.Toast.makeText(context, "Пересылка запрещена настройками группы", android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    scope.launch { shareMessageMediaSystem(context, message) }
                }
            },
            onEdit = {
                viewModel.startEdit(message)
                val att = message.attachment
                if (att !is MessageAttachment.Voice && att !is MessageAttachment.VideoCircle) {
                    runCatching { inputFocusRequester.requestFocus() }
                    keyboardController?.show()
                }
            },
            onForward = {
                viewModel.closeActionMenu()
                if (copyRestricted) {
                    android.widget.Toast.makeText(context, "Пересылка запрещена настройками группы", android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    onStartForward(listOf(message.id))
                }
            },
            onPin = {
                if (groupDetails != null && !isGroupPrivileged && !groupDetails.permissions.pinMessages) {
                    viewModel.closeActionMenu()
                    android.widget.Toast.makeText(context, "Закрепление ограничено правами группы", android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    viewModel.togglePinMessage(message.id)
                }
            },
            onDelete = { viewModel.requestDelete(listOf(message.id)) },
            onDismiss = viewModel::closeActionMenu
        )
    }

    LaunchedEffect(copyRestricted, forwardingMessageIds) {
        if (copyRestricted && forwardingMessageIds != null) onCloseForward()
    }
    forwardingMessageIds?.takeUnless { copyRestricted }?.let { idsToForward ->
        val itemsToForward = idsToForward.mapNotNull { key ->
            val msgId = when {
                "#photo_" in key -> key.substringBefore("#photo_")
                "#file_" in key -> key.substringBefore("#file_")
                "#music_" in key -> key.substringBefore("#music_")
                else -> key
            }
            val subIdx = when {
                "#photo_" in key -> key.substringAfter("#photo_").toIntOrNull()
                "#file_" in key -> key.substringAfter("#file_").toIntOrNull()
                "#music_" in key -> key.substringAfter("#music_").toIntOrNull()
                else -> null
            }
            val msg = state.messages.firstOrNull { it.id == msgId } ?: return@mapNotNull null
            com.anongram.app.features.chats.tools.forward.PendingForwardItem(
                key = key,
                resolvedMessage = msg.resolveSubItem(subIdx)
            )
        }
        com.anongram.app.features.chats.tools.ForwardTargetPickerScreen(
            activeSessions = activeSessions,
            onClose = onCloseForward,
            onSelectSavedMessages = {
                viewModel.clearSelection()
                onCloseForward()
                val savedExisting = activeSessions.firstOrNull { it.id == "0" }
                if (savedExisting != null) {
                    com.anongram.app.features.chats.tools.forward.PendingForwardStore.start(session, savedExisting.id, itemsToForward)
                    onOpenTargetSession(savedExisting)
                }
            },
            onSelectSession = { targetSession ->
                viewModel.clearSelection()
                onCloseForward()
                com.anongram.app.features.chats.tools.forward.PendingForwardStore.start(session, targetSession.id, itemsToForward)
                onOpenTargetSession(targetSession)
            },
            onSelectGlobalItem = { name, handle ->
                viewModel.clearSelection()
                onCloseForward()
                onOpenDirectPeer(name, handle) { createdSession ->
                    com.anongram.app.features.chats.tools.forward.PendingForwardStore.start(session, createdSession.id, itemsToForward)
                    onOpenTargetSession(createdSession)
                }
            }
        )
    }

    val deleteSnapshotRegistry = LocalMessageSnapshotRegistry.current
    val deleteCoroutineScope = rememberCoroutineScope()
    state.deleteDialogFor?.let { targets ->
        val canDeleteEveryoneInGroup = if (groupDetails == null || isGroupPrivileged) {
            true
        } else {
            targets.all { targetKey ->
                val baseId = targetKey.substringBefore('#')
                state.messages.firstOrNull { it.id == baseId }?.direction == MessageDirection.OUTGOING
            }
        }
        val confirmDeletion: (Boolean) -> Unit = { forEveryone ->
            val effectiveForEveryone = forEveryone && canDeleteEveryoneInGroup
            val animState = AnimationsSettingsStore.state.value
            deleteCoroutineScope.launch {
                deleteSnapshotRegistry?.triggerDeleteAnimations(
                    targetKeys = targets,
                    style = animState.messageDeleteStyle,
                    speedMultiplier = animState.speedMultiplier,
                    reduceMotion = animState.reduceMotionEnabled
                )
                viewModel.confirmDelete(effectiveForEveryone)
            }
        }
        if (session.id == "0") {
            com.anongram.app.features.chats.saved.ui.SavedDeleteConfirmation(
                kind = com.anongram.app.features.chats.saved.ui.SavedDeleteKind.MESSAGE,
                count = targets.size,
                // Saved's existing own-device journal handles replication regardless
                // of the peer-wide deletion flag. Never send a peer delete.
                onConfirm = { confirmDeletion(false) },
                onDismiss = viewModel::dismissDeleteDialog
            )
        } else DeleteMessageDialog(
            count = targets.size,
            peerName = session.title,
            onConfirm = confirmDeletion,
            onDismiss = viewModel::dismissDeleteDialog
        )
    }

    if (state.isNotificationsOpen) {
        NotificationsSettingsDialog(
            peerName = session.title,
            onDismiss = viewModel::closeNotifications
        )
    }

    if (state.isPinnedMessagesScreenOpen) {
        PinnedMessagesScreen(
            chatId = session.id,
            pinnedMessages = state.pinnedMessages,
            peerName = session.title,
            selection = state.selection,
            limitWarning = state.limitWarning,
            onBack = viewModel::closePinnedMessages,
            onMessageClick = { message ->
                if (state.isSelectionMode) {
                    viewModel.toggleSelection(message.id)
                } else {
                    viewModel.closePinnedMessages()
                    viewModel.highlightMessage(message.id)
                    val index = state.messages.asReversed().indexOfFirst { it.id == message.id }
                    if (index >= 0) {
                        scope.launch {
                            runCatching { listState.animateScrollAndCenterItem(index) }
                        }
                    }
                }
            },
            onMessageLongClick = { viewModel.enterSelection(it.id) },
            onSelectMessage = viewModel::toggleSelection,
            onSwipeReply = viewModel::startReply,
            onToggleReaction = viewModel::toggleReaction,
            onUnpinAll = viewModel::unpinAllMessages,
            onTriggerLimitDemo = viewModel::triggerDemoPinnedLimitWarning,
            onDismissLimitWarning = viewModel::dismissLimitWarning
        )
    }

    if (state.isKeyCheckOpen) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(35f)
        ) {
            com.anongram.app.features.chats.direct.verification.ui.EncryptionVerificationScreen(
                peerPublicId = session.id,
                peerName = session.title,
                peerFingerprintFallback = session.fingerprint,
                onBack = viewModel::closeKeyCheck
            )
        }
    }

    if (isWallpaperOpen) {
        WallpaperRoute(
            chatId = session.id,
            onDismiss = {
                if (session is com.anongram.app.features.chats.group.GroupChatSession && isGroupPrivileged && groupDetails != null) {
                    scope.launch {
                        val saved = com.anongram.app.features.wallpapers.api.WallpaperModule
                            .getRepository(context)
                            .getWallpaper(session.id)
                        val newWid = when (val src = saved?.source) {
                            is com.anongram.app.features.wallpapers.model.WallpaperSource.Theme -> src.themeId
                            is com.anongram.app.features.wallpapers.model.WallpaperSource.None -> ""
                            else -> null
                        }
                        if (newWid != null && newWid != groupDetails.appearance.wallpaperId) {
                            com.anongram.app.features.chats.group.data.DbGroupRepository.updateAppearance(
                                groupId = groupDetails.groupId,
                                appearance = groupDetails.appearance.copy(wallpaperId = newWid)
                            )
                        }
                    }
                }
                onCloseWallpaper()
            }
        )
    }
}

@Composable
private fun ChatPlayerAndTextOverlays(
    state: ChatMessagesUiState,
    viewModel: ChatMessagesViewModel,
    listState: LazyListState,
    audioController: ChatAudioController,
    isMusicSheetOpen: Boolean,
    isAudioSheetOpen: Boolean,
    isAudioFullScreenOpen: Boolean,
    onCloseMusicSheet: () -> Unit,
    onStartForward: (List<String>) -> Unit,
    fullTextMessageModal: ChatMessage?,
    onCloseFullTextModal: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    val protectAudioExport = com.anongram.app.features.chats.ui.components.LocalChatProtectContent.current
    if (isMusicSheetOpen || isAudioSheetOpen) {
        ChatMusicPlayerSheet(
            controller = audioController,
            onDismiss = {
                onCloseMusicSheet()
                audioController.closeSheet()
            },
            onForwardTrack = { track ->
                if (protectAudioExport) return@ChatMusicPlayerSheet
                onCloseMusicSheet()
                audioController.closeSheet()
                onStartForward(listOf(track.id.substringBefore("_")))
            },
            onShareTrack = { track ->
                if (protectAudioExport) return@ChatMusicPlayerSheet
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, "${track.performer} - ${track.title}")
                }
                context.startActivity(Intent.createChooser(shareIntent, "Поделиться треком"))
            },
            onShowInChat = { track ->
                onCloseMusicSheet()
                audioController.closeSheet()
                val msgId = track.id.substringBefore("_")
                viewModel.highlightMessage(msgId)
                val index = state.messages.asReversed().indexOfFirst { it.id == msgId }
                if (index >= 0) {
                    scope.launch {
                        runCatching { listState.animateScrollAndCenterItem(index) }
                    }
                }
            }
        )
    }

    if (isAudioFullScreenOpen) {
        MusicFullScreenPlayer(
            controller = audioController,
            onDismiss = { audioController.closeFullScreen() },
            onForwardTrack = { track ->
                audioController.closeFullScreen()
                onStartForward(listOf(track.id.substringBefore("_")))
            },
            onJumpToMessage = { msgId ->
                audioController.closeFullScreen()
                viewModel.highlightMessage(msgId)
                val index = state.messages.asReversed().indexOfFirst { it.id == msgId }
                if (index >= 0) {
                    scope.launch {
                        runCatching { listState.animateScrollAndCenterItem(index) }
                    }
                }
            }
        )
    }

    fullTextMessageModal?.let { msg ->
        MessageFullTextViewerModal(
            message = msg,
            onClose = onCloseFullTextModal
        )
    }
}
