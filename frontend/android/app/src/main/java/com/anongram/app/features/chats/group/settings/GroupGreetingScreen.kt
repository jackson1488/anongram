package com.anongram.app.features.chats.group.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.navigation.AnonGramSubScreenTransitionHost
import com.anongram.app.core.navigation.deferBackSwipeWhile
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.core.ui.AnonToastController
import com.anongram.app.features.chats.attach.permissions.rememberAttachPermissionCoordinator
import com.anongram.app.features.chats.common.IChatSession
import com.anongram.app.features.chats.group.domain.GROUP_GREETING_LIMIT
import com.anongram.app.features.chats.group.domain.GroupDetailsUi
import com.anongram.app.features.chats.group.domain.GroupGreetingUi
import com.anongram.app.features.chats.group.i18n.GroupI18n
import com.anongram.app.features.chats.input.bar.ChatInputBar
import com.anongram.app.features.chats.input.bar.parseRichInput
import com.anongram.app.features.chats.input.emoji.EmojiStickerPanel
import com.anongram.app.features.chats.input.i18n.InputI18n
import com.anongram.app.features.chats.input.i18n.LocalInputStrings
import com.anongram.app.features.chats.media.data.MediaVaultCategory
import com.anongram.app.features.chats.media.data.MediaVaultManager
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.MessageDirection
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import com.anongram.app.features.chats.messages.state.RecordingState
import com.anongram.app.features.chats.tools.ForwardTargetPickerScreen
import com.anongram.app.features.chats.tools.forward.PendingForwardItem
import com.anongram.app.features.chats.tools.forward.PendingForwardStore
import com.anongram.app.features.chats.tools.i18n.ToolsI18n
import com.anongram.app.features.profile.avatar.AnonPeerAvatarContent
import com.anongram.app.features.profile.avatar.ProfileAvatar
import com.anongram.app.features.profile.avatar.ProfileAvatarStore
import com.anongram.app.features.profile.avatar.ProfileAvatarView
import com.anongram.app.features.wallpapers.ui.WallpaperBackground
import com.anongram.app.features.wallpapers.ui.components.CustomGalleryPickerSheet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun GroupGreetingUi.hasContent() = text.isNotBlank() || photoSpec.isNotBlank()
internal fun greetingDraft(text: String, photoSpec: String): GroupGreetingUi? {
    val normalized = text.trim()
    if (normalized.codePointCount(0,normalized.length) > 1500) return null
    if (photoSpec.isNotBlank() && (!photoSpec.startsWith("img|") || photoSpec.length > 120_000)) return null
    return GroupGreetingUi(text=normalized,photoSpec=photoSpec).takeIf { it.hasContent() }
}

internal fun GroupGreetingUi.asDraftMessage() = ChatMessage(
    id = "group_greeting_template_$id",
    direction = MessageDirection.INCOMING,
    text = text,
    epochMs = joinedAtSec * 1000L
)

@Composable
internal fun GroupGreetingScreen(
    group: GroupDetailsUi,
    sourceSession: IChatSession,
    activeSessions: List<IChatSession>,
    onOpenTargetSession: (IChatSession) -> Unit,
    onOpenDirectPeer: ((String, String, (IChatSession) -> Unit) -> Unit)? = null,
    onInnerScreenActiveChange: (Boolean) -> Unit = {},
    onSave: suspend (GroupGreetingUi) -> Result<Unit>,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val appScheme = LocalAnonGramScheme.current
    val scheme = remember(group.appearance, appScheme) {
        resolveGroupChatScheme(group.appearance, appScheme.isDark) ?: appScheme
    }
    val strings = GroupI18n.current
    val tools = ToolsI18n.current
    val lang by LanguageSettingsStore.language.collectAsState()
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val greetings = group.greetings
    val greetingListState = rememberLazyListState()
    LaunchedEffect(greetings.lastOrNull()?.id) {
        if (greetings.isNotEmpty()) greetingListState.scrollToItem(greetings.size + 1)
    }
    var text by remember(group.groupId) { mutableStateOf("") }
    var photoSpec by remember(group.groupId) { mutableStateOf("") }
    var editingId by remember(group.groupId) { mutableStateOf<Long?>(null) }
    var selectedId by remember(group.groupId) { mutableStateOf<Long?>(null) }
    var draftClientId by remember(group.groupId) { mutableStateOf(newGreetingClientId()) }
    var saving by remember { mutableStateOf(false) }
    var readingPhoto by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var galleryOpen by remember { mutableStateOf(false) }
    var previewUri by remember { mutableStateOf<Uri?>(null) }
    var lastPreviewUri by remember { mutableStateOf<Uri?>(null) }
    var emojiOpen by remember { mutableStateOf(false) }
    var forwardOpen by remember { mutableStateOf(false) }
    var deleteOpen by remember { mutableStateOf(false) }
    val permission = rememberAttachPermissionCoordinator()
    val busy = saving || readingPhoto
    val viewerId = remember(context) { com.anongram.app.features.auth.data.crypto.KeystoreVault(context).loadIdentity()?.publicId }
    val restricted = group.protectContent || group.permissions.restrictCopyForward ||
        viewerId?.let { com.anongram.app.features.chats.group.data.DbGroupRepository.effectivePermissionsFor(group,it).restrictCopyForward } == true
    val atLimit = greetings.size >= GROUP_GREETING_LIMIT && editingId == null
    val savedGreeting = greetings.firstOrNull { it.id == selectedId }
    val editedGreeting = greetings.firstOrNull { it.id == editingId }

    fun cancelEdit() {
        editingId = null
        text = ""
        photoSpec = ""
        error = null
        draftClientId = newGreetingClientId()
    }
    fun save(next: GroupGreetingUi) {
        if (busy) return
        saving = true
        error = null
        scope.launch {
            val result = onSave(next)
            saving = false
            if (result.isSuccess) {
                cancelEdit()
            } else error = strings.groupGreetingFailed
        }
    }

    fun send() {
        if (atLimit) return
        greetingDraft(text, photoSpec)?.let {
            save(it.copy(id = editingId ?: 0, clientId = if (editingId == null) draftClientId else ""))
        }
    }
    fun acceptPhoto(uri: Uri) {
        if (busy) return
        readingPhoto=true
        scope.launch {
            val spec=withContext(Dispatchers.IO) {
                ProfileAvatarStore.encodeContactAvatarSpec(ProfileAvatar.Photo(uri.toString()),context)
            }
            if (spec!=null && spec.startsWith("img|") && spec.length<=120_000) {
                photoSpec=spec;error=null;previewUri=null;galleryOpen=false
            } else {
                AnonToastController.show(strings.groupGreetingPhotoFailed)
            }
            readingPhoto=false
        }
    }
    fun forwardTo(target: IChatSession) {
        val selected = savedGreeting ?: return
        if (restricted || busy) return
        saving = true
        scope.launch {
            val photo = selected.photoSpec
            val attachment = if (photo.isBlank()) null else withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = Base64.decode(photo.removePrefix("img|"), Base64.DEFAULT)
                    MediaVaultManager.encryptAndStore(context, sourceSession.id, MediaVaultCategory.PHOTO,
                        bytes.inputStream(), "image/jpeg", knownTotalBytes=bytes.size.toLong())?.let {
                        MessageAttachment.Photo(label="", colorSeed=0, uri=MediaVaultManager.buildVaultUri(it.fileId))
                    }
                }.getOrNull()
            }
            saving = false
            if (photo.isNotBlank() && attachment == null) {
                AnonToastController.show(strings.groupGreetingPhotoFailed)
                return@launch
            }
            val msg = selected.asDraftMessage().copy(attachment=attachment)
            PendingForwardStore.start(sourceSession, target.id, listOf(PendingForwardItem(msg.id, msg)))
            forwardOpen = false
            onOpenTargetSession(target)
        }
    }
    SideEffect { onInnerScreenActiveChange(galleryOpen || emojiOpen || forwardOpen || menuOpen || deleteOpen) }
    DisposableEffect(Unit) { onDispose { onInnerScreenActiveChange(false) } }
    BackHandler(emojiOpen && !galleryOpen && !forwardOpen) { emojiOpen=false }
    val wallpaper = remember(group.appearance) { resolveGroupWallpaper(group.appearance) }
    CompositionLocalProvider(LocalAnonGramScheme provides scheme, LocalInputStrings provides InputI18n.forLanguage(lang)) {
        Box(Modifier.fillMaxSize().deferBackSwipeWhile { galleryOpen || emojiOpen || forwardOpen || menuOpen || deleteOpen }) {
            AnonGramSubScreenTransitionHost(
                targetState=forwardOpen, previousState=false.takeIf { forwardOpen },
                depthOf={if(it)1 else 0}, canGoBack=forwardOpen && !busy,
                onBack={forwardOpen=false}, captureSwipeInitialPass=true, keepSwipeBackAvailable=true
            ) { forwarding ->
                if (forwarding) {
                    ForwardTargetPickerScreen(
                        activeSessions=activeSessions,
                        onClose={forwardOpen=false},
                        onSelectSession=::forwardTo,
                        onSelectSavedMessages={
                            activeSessions.firstOrNull { it.id=="0" }?.let(::forwardTo)
                                ?: AnonToastController.show(strings.groupGreetingFailed)
                        },
                        onSelectGlobalItem={name, handle ->
                            onOpenDirectPeer?.invoke(name,handle,::forwardTo)
                                ?: AnonToastController.show(strings.groupGreetingFailed)
                        }
                    )
                } else AnonGramScreenSurface(applySystemBarsPadding = false) {
                    // Wallpaper occupies the entire window, including both system bars.
                    // Only the interactive content is inset, like the ordinary chat.
                    WallpaperBackground(
                        chatId = groupWallpaperChatId(group.groupId, group.appearance),
                        previewWallpaper = wallpaper,
                        blurOverride = group.appearance.wallpaperBlur,
                        adaptWallpaperPolarity = false,
                        modifier = Modifier.matchParentSize()
                    )
                    Column(Modifier.fillMaxSize().safeStatusBarPadding().navigationBarsPadding().imePadding()) {
                        Box(Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=6.dp).height(48.dp)) {
                            IconButton(onClick=onBack, modifier=Modifier.align(Alignment.CenterStart).size(48.dp)
                                .clip(CircleShape).background(scheme.islandBg)) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack,strings.back,tint=scheme.textPrimary)
                            }
                            Text(strings.greeting,modifier=Modifier.align(Alignment.Center).clip(RoundedCornerShape(24.dp))
                                .background(scheme.islandBg).padding(horizontal=22.dp,vertical=13.dp),
                                color=scheme.textPrimary,fontSize=17.sp,fontWeight=FontWeight.SemiBold)
                        }
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            if (greetings.isEmpty()) {
                                Column(Modifier.align(Alignment.Center).widthIn(max=240.dp)
                                    .clip(RoundedCornerShape(24.dp)).background(scheme.card)
                                    .padding(horizontal=24.dp,vertical=26.dp),
                                    horizontalAlignment=Alignment.CenterHorizontally,
                                    verticalArrangement=Arrangement.spacedBy(12.dp)) {
                                    Icon(Icons.Outlined.WavingHand,null,tint=scheme.textPrimary,modifier=Modifier.size(54.dp))
                                    Text(strings.groupGreetingEmpty,color=scheme.textPrimary,fontWeight=FontWeight.SemiBold)
                                    Text(strings.groupGreetingIntro,color=scheme.textPrimary,textAlign=TextAlign.Center,fontSize=14.sp)
                                    Text(strings.groupGreetingDetails,color=scheme.textSecondary,textAlign=TextAlign.Center,fontSize=11.sp)
                                }
                            } else LazyColumn(
                                Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(bottom = 8.dp),
                                state = greetingListState,
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                item { GreetingHint(strings.groupGreetingNewMembers) }
                                item { GreetingHint(strings.groupGreetingTapHint) }
                                items(greetings.size, key = { greetings[it].id }) { index ->
                                  val entry = greetings[index]
                                  Box(Modifier.fillMaxWidth()) {
                                    GroupGreetingCard(group.title, entry.text, entry.photoSpec,
                                        avatarUri = sourceSession.avatarUri, onClick = {
                                            keyboard?.hide()
                                            emojiOpen = false
                                            selectedId = entry.id
                                            menuOpen = true
                                        })
                                    DropdownMenu(expanded = menuOpen && selectedId == entry.id,onDismissRequest={menuOpen=false},
                                        containerColor=scheme.card) {
                                        if (!restricted && entry.text.isNotBlank()) DropdownMenuItem(
                                            text={Text(tools.copy,color=scheme.textPrimary)},
                                            leadingIcon={Icon(Icons.Outlined.ContentCopy,null,tint=scheme.textPrimary)},
                                            onClick={
                                                menuOpen=false
                                                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                                                    .setPrimaryClip(ClipData.newPlainText(strings.greeting,parseRichInput(entry.text).first))
                                            })
                                        DropdownMenuItem(text={Text(tools.edit,color=scheme.textPrimary)},
                                            leadingIcon={Icon(Icons.Outlined.Edit,null,tint=scheme.textPrimary)},
                                            onClick={menuOpen=false;editingId=entry.id;text=entry.text;photoSpec=entry.photoSpec})
                                        if (!restricted) DropdownMenuItem(text={Text(tools.forward,color=scheme.textPrimary)},
                                            leadingIcon={Icon(Icons.Outlined.Forward,null,tint=scheme.textPrimary)},
                                            onClick={menuOpen=false;forwardOpen=true})
                                        DropdownMenuItem(text={Text(tools.delete,color=scheme.textPrimary)},
                                            leadingIcon={Icon(Icons.Outlined.DeleteOutline,null,tint=scheme.textPrimary)},
                                            onClick={menuOpen=false;deleteOpen=true})
                                    }
                                  }
                                }
                            }
                        }
                        if (photoSpec.isNotBlank()) Row(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=3.dp),
                            verticalAlignment=Alignment.CenterVertically) {
                            ProfileAvatarView(ProfileAvatar.Photo(photoSpec),group.title,Modifier.size(52.dp).clip(RoundedCornerShape(12.dp)))
                            Spacer(Modifier.width(8.dp))
                            Text(strings.groupGreetingPhoto,color=scheme.textPrimary,modifier=Modifier.weight(1f))
                            IconButton(onClick={photoSpec=""},enabled=!busy) {
                                Icon(Icons.Outlined.Close,strings.groupGreetingRemovePhoto,tint=scheme.textPrimary)
                            }
                        }
                        if (atLimit) GreetingHint(strings.groupGreetingLimit)
                        error?.let { GreetingHint(it) }
                        ChatInputBar(
                            input=text,canSend=!busy && !atLimit && (text.isNotBlank() || photoSpec.isNotBlank()),
                            replyTo=null,editing=editedGreeting?.asDraftMessage(),
                            recording=RecordingState(),isCameraMode=false,allowText=!busy && !atLimit,allowEmoji=!atLimit,
                            allowStickers=false,allowAttach=!busy && !atLimit,allowVoice=false,allowVideo=false,
                            isEmojiOpen=emojiOpen,
                            onInputChange={ if(!busy && it.codePointCount(0,it.length)<=1500)text=it },
                            onSend=::send,onCancelReply={},onCancelEdit=::cancelEdit,
                            onToggleEmoji={if(!busy){ keyboard?.hide(); emojiOpen=!emojiOpen }},
                            onOpenAttach={ if(!busy){keyboard?.hide();emojiOpen=false;permission.openWallpaperFlow{galleryOpen=true}} },
                            onToggleCameraMode={},onStartRecording={},onLockRecording={},onCancelRecording={},
                            onStopLockedRecording={},onFocusInput={emojiOpen=false},
                            onOpenFullEditor=null,allowAttachWhileEditing=true
                        )
                        if (emojiOpen) EmojiStickerPanel(
                            onEmojiClick={if(!busy && (text+it).codePointCount(0,(text+it).length)<=1500)text+=it},
                            onStickerClick={_,_->},allowStickers=false)
                    }
                    if (deleteOpen) AlertDialog(
                        onDismissRequest={deleteOpen=false},
                        containerColor=scheme.card,
                        title={Text(tools.delete,color=scheme.textPrimary)},
                        text={Text(strings.groupGreetingDeleteConfirm,color=scheme.textSecondary)},
                        confirmButton={TextButton(onClick={deleteOpen=false;savedGreeting?.let { save(GroupGreetingUi(id = it.id)) }}){Text(tools.delete,color=scheme.accent)}},
                        dismissButton={TextButton(onClick={deleteOpen=false}){Text(strings.cancel,color=scheme.textPrimary)}}
                    )
                }
            }
            if (galleryOpen) CustomGalleryPickerSheet(
                onDismiss={if(!readingPhoto){galleryOpen=false;previewUri=null;lastPreviewUri=null}},
                onPickUri={uri -> if(!readingPhoto){lastPreviewUri=uri;previewUri=uri}},
                previewUri=previewUri,
                onPreviewBack={if(!readingPhoto)previewUri=null},
                busy=readingPhoto,
                previewContent={
                    lastPreviewUri?.let { uri ->
                        AnonGramScreenSurface {
                            Column(Modifier.fillMaxSize(),horizontalAlignment=Alignment.CenterHorizontally) {
                                Row(Modifier.fillMaxWidth().padding(8.dp),verticalAlignment=Alignment.CenterVertically) {
                                    IconButton(onClick={if(!readingPhoto)previewUri=null},enabled=!readingPhoto) {
                                        Icon(Icons.AutoMirrored.Filled.ArrowBack,strings.back,tint=scheme.textPrimary)
                                    }
                                    Text(strings.groupGreetingPhoto,color=scheme.textPrimary,fontWeight=FontWeight.SemiBold)
                                }
                                ProfileAvatarView(ProfileAvatar.Photo(uri.toString()),group.title,
                                    Modifier.weight(1f).fillMaxWidth(),fitInside=true)
                                Button(onClick={acceptPhoto(uri)},enabled=!readingPhoto,
                                    modifier=Modifier.fillMaxWidth().padding(12.dp),shape=RoundedCornerShape(24.dp),
                                    colors=ButtonDefaults.buttonColors(containerColor=scheme.accent,contentColor=scheme.onAccent)) {
                                    Text(strings.groupGreetingPhoto)
                                }
                            }
                        }
                    }
                }
            )
        }
    }
}

private fun newGreetingClientId() = java.util.UUID.randomUUID().toString().replace("-", "")

@Composable
private fun GreetingHint(text: String) {
    val scheme=LocalAnonGramScheme.current
    Box(Modifier.fillMaxWidth().padding(horizontal=10.dp),contentAlignment=Alignment.Center) {
        Text(text,color=scheme.textPrimary,fontSize=12.sp,textAlign=TextAlign.Center,
            modifier=Modifier.clip(RoundedCornerShape(16.dp)).background(scheme.card.copy(alpha=.92f))
                .padding(horizontal=12.dp,vertical=5.dp))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun GroupGreetingCard(
    title: String, text: String, photoSpec: String, modifier: Modifier = Modifier,
    avatarUri: String? = null, onClick: (() -> Unit)? = null, onPhotoClick: (() -> Unit)? = null
) {
    val scheme = LocalAnonGramScheme.current
    Row(modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.Bottom,
        horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        AnonPeerAvatarContent(title,avatarUri=avatarUri,modifier=Modifier.size(38.dp).clip(CircleShape)
            .background(scheme.accent.copy(alpha=.25f)))
        val shape=RoundedCornerShape(16.dp,16.dp,16.dp,4.dp)
        Column(Modifier.widthIn(max=300.dp).clip(shape).background(scheme.incomingBubbleBg)
            .border(1.dp,scheme.incomingBubbleBorder,shape)
            .then(if(onClick!=null)Modifier.combinedClickable(onClick=onClick,onLongClick=onClick) else Modifier)
            .padding(horizontal=12.dp,vertical=8.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            Text(title,color=scheme.accent,fontSize=14.sp,fontWeight=FontWeight.SemiBold)
            if(photoSpec.startsWith("img|")) {
                ProfileAvatarView(ProfileAvatar.Photo(photoSpec),title,
                    Modifier.width(220.dp).height(160.dp).clip(RoundedCornerShape(12.dp))
                        .then(if(onPhotoClick!=null)Modifier.combinedClickable(onClick=onPhotoClick) else Modifier),
                    fitInside=true)
            }
            if(text.isNotBlank()) {
                val annotated = com.anongram.app.features.chats.ui.components.bubble.buildRichAnnotatedText(text,scheme.accent)
                val spoilers = annotated.getStringAnnotations("SPOILER", 0, annotated.length)
                val safeText = androidx.compose.ui.text.AnnotatedString.Builder(annotated).apply {
                    spoilers.forEach { addStyle(androidx.compose.ui.text.SpanStyle(
                        color=scheme.textMuted,background=scheme.textMuted),it.start,it.end) }
                }.toAnnotatedString()
                Text(safeText,color=scheme.incomingText,fontSize=16.sp)
            }
        }
    }
}
