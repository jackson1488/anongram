package com.anongram.app.features.chats.shortcuts.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.navigation.AnonGramSubScreenTransitionHost
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.AnonToastController
import com.anongram.app.features.chats.common.IChatSession
import com.anongram.app.features.chats.direct.PeerPresenceStore
import com.anongram.app.features.chats.group.GroupChatSession
import com.anongram.app.features.chats.group.data.GroupAvatarStore
import com.anongram.app.features.chats.shortcuts.data.ChatShortcutManager
import com.anongram.app.features.chats.shortcuts.i18n.ShortcutI18n
import com.anongram.app.features.profile.avatar.ProfileAvatar
import com.anongram.app.features.profile.avatar.ProfileAvatarStore
import com.anongram.app.features.profile.avatar.decodeAvatarBitmap
import com.anongram.app.features.profile.avatar.extractAvatarVideoFrameBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Keep composed over a profile/chat to preserve its exact previous screen during back animation. */
@Composable
fun ChatShortcutPreviewHost(
    session: IChatSession, visible: Boolean, onClose: () -> Unit, modifier: Modifier = Modifier
) {
    AnonGramSubScreenTransitionHost(
        targetState = visible,
        previousState = if (visible) false else null,
        depthOf = { if (it) 1 else 0 },
        canGoBack = visible,
        onBack = onClose,
        modifier = modifier
    ) { open ->
        if (open) ChatShortcutPreviewScreen(session, onClose)
    }
}

private enum class PinUiState { IDLE, PENDING, UNCONFIRMED, UNSUPPORTED, PERMISSION_DENIED, FAILED }

@Composable
fun ChatShortcutPreviewScreen(session: IChatSession, onBack: () -> Unit) {
    val context = LocalContext.current
    val strings = ShortcutI18n.current
    val scheme = LocalAnonGramScheme.current
    val title = if (session.id == "0") com.anongram.app.features.chats.saved.i18n.SavedI18n.current.title else session.title
    val accountScope = remember(session.id) { AnonGramEncryptedDb.activeAccountScope }
    var label by rememberSaveable(session.id) { mutableStateOf(title.take(40)) }
    var pinToken by rememberSaveable(session.id) { mutableStateOf<String?>(null) }
    var pinState by rememberSaveable(session.id) { mutableStateOf(PinUiState.IDLE) }
    var attempt by rememberSaveable(session.id) { mutableIntStateOf(0) }
    val currentBack by rememberUpdatedState(onBack)
    val currentStrings by rememberUpdatedState(strings)
    val groupAvatars by GroupAvatarStore.avatarsByGroup.collectAsState()
    val peers by PeerPresenceStore.peerStates.collectAsState()
    val peer = PeerPresenceStore.getPeerState(session.id, session.fingerprint, peers)
    val avatar = when {
        session.id == "0" -> ProfileAvatar.None
        session is GroupChatSession -> groupAvatars[session.id]?.firstOrNull()
            ?: ProfileAvatarStore.parseContactAvatarSpec(session.avatarUri.orEmpty())
        peer.peerHidesAvatar -> ProfileAvatar.None
        else -> ProfileAvatarStore.parseContactAvatarSpec(peer.avatarSpec.ifBlank { session.avatarUri.orEmpty() })
    }
    val accent = scheme.accent.toArgb()
    val onAccent = scheme.onAccent.toArgb()
    val icon by produceState<Bitmap?>(null, session.id, avatar, accent, onAccent, title) {
        value = withContext(Dispatchers.IO) {
            renderIcon(context, session.id == "0", avatar,
                session.avatarResId.takeUnless { peer.peerHidesAvatar }, title, accent, onAccent)
        }
    }
    // The pin request is asynchronous. A rejected/cancelled request has no
    // official callback; only a confirmed pin may close this preview.
    LaunchedEffect(pinToken, attempt) {
        val token = pinToken ?: return@LaunchedEffect
        var elapsed = 0L
        while (true) {
            if (withContext(Dispatchers.IO) { ChatShortcutManager.isPinned(context, token) }) {
                AnonToastController.show(currentStrings.created)
                currentBack()
                return@LaunchedEffect
            }
            if (elapsed >= 20_000L && pinState == PinUiState.PENDING) {
                pinState = if (ChatShortcutManager.isShortcutPermissionDenied(context)) {
                    PinUiState.PERMISSION_DENIED
                } else PinUiState.UNCONFIRMED
            }
            val pause = if (pinState == PinUiState.PENDING) 500L else 2_000L
            delay(pause)
            elapsed += pause
        }
    }
    val waiting = pinState == PinUiState.PENDING
    val xiaomi = remember { ChatShortcutManager.isXiaomiDevice() }
    val statusText = when (pinState) {
        PinUiState.IDLE -> null
        PinUiState.PENDING -> strings.pending
        PinUiState.UNCONFIRMED -> strings.notConfirmed
        PinUiState.UNSUPPORTED -> strings.unsupported
        PinUiState.PERMISSION_DENIED -> strings.miuiPermission
        PinUiState.FAILED -> strings.failed
    }
    val showPermissionHelp = xiaomi && pinState in setOf(
        PinUiState.PERMISSION_DENIED, PinUiState.UNCONFIRMED, PinUiState.UNSUPPORTED, PinUiState.FAILED
    )
    AnonGramScreenSurface {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 16.dp).verticalScroll(rememberScrollState()).imePadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp).clip(CircleShape).background(scheme.islandBg)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, strings.back, tint = scheme.textPrimary)
                }
                Text(strings.create, color = scheme.textPrimary, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            }
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(scheme.card)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(Modifier.size(54.dp).clip(CircleShape).background(scheme.islandBg), contentAlignment = Alignment.Center) {
                    icon?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize()) }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(label, color = scheme.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    Text(strings.preview, color = scheme.textSecondary, fontSize = 13.sp)
                }
            }
            OutlinedTextField(value = label, onValueChange = { label = it.take(40) },
                label = { Text(strings.name) }, singleLine = true, enabled = !waiting,
                shape = RoundedCornerShape(20.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = scheme.textPrimary, unfocusedTextColor = scheme.textPrimary,
                    focusedBorderColor = scheme.accent, unfocusedBorderColor = scheme.islandBorder,
                    focusedLabelColor = scheme.accent, unfocusedLabelColor = scheme.textSecondary
                ), modifier = Modifier.fillMaxWidth())
            Text(strings.warning, color = scheme.textSecondary, fontSize = 13.sp, lineHeight = 18.sp,
                modifier = Modifier.padding(horizontal = 4.dp))
            if (statusText != null) {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(scheme.card).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (waiting) CircularProgressIndicator(Modifier.size(20.dp), color = scheme.accent, strokeWidth = 2.dp)
                        Text(statusText, color = scheme.textPrimary, fontSize = 13.sp, lineHeight = 18.sp,
                            modifier = Modifier.weight(1f))
                    }
                    if (showPermissionHelp) {
                        if (pinState != PinUiState.PERMISSION_DENIED) {
                            Text(strings.miuiPermission, color = scheme.textSecondary, fontSize = 13.sp, lineHeight = 18.sp)
                        }
                        TextButton(onClick = {
                            if (!ChatShortcutManager.openAppPermissions(context)) AnonToastController.show(strings.failed)
                        }) { Text(strings.settings, color = scheme.accent) }
                    }
                }
            }
            Button(
                onClick = {
                    val bitmap = icon ?: return@Button
                    when (val result = ChatShortcutManager.request(context, accountScope, session.id, label.trim(), bitmap, pinToken)) {
                        is ChatShortcutManager.PinResult.Requested -> {
                            pinToken = result.token
                            pinState = PinUiState.PENDING
                            attempt++
                        }
                        is ChatShortcutManager.PinResult.AlreadyPinned -> {
                            AnonToastController.show(strings.created)
                            onBack()
                        }
                        ChatShortcutManager.PinResult.Unsupported -> pinState = PinUiState.UNSUPPORTED
                        ChatShortcutManager.PinResult.PermissionDenied -> pinState = PinUiState.PERMISSION_DENIED
                        ChatShortcutManager.PinResult.Failed -> pinState = PinUiState.FAILED
                    }
                },
                enabled = label.isNotBlank() && icon != null && !waiting,
                modifier = Modifier.fillMaxWidth().height(48.dp), shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(containerColor = scheme.accent, contentColor = scheme.onAccent)
            ) { Text(if (pinState == PinUiState.IDLE || waiting) strings.create else strings.retry, fontSize = 15.sp) }
        }
    }
}

private fun renderIcon(
    context: Context, saved: Boolean, avatar: ProfileAvatar, resId: Int?,
    title: String, accent: Int, foreground: Int
): Bitmap {
    val size = 144
    val result = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(result)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { color = accent }
    val mid = size / 2f
    canvas.drawCircle(mid, mid, mid, paint)
    val clip = Path().apply { addCircle(mid, mid, mid, Path.Direction.CW) }
    canvas.save()
    canvas.clipPath(clip)
    val photo = when (avatar) {
        is ProfileAvatar.Photo -> decodeAvatarBitmap(context, avatar.uriString)
        is ProfileAvatar.Video -> extractAvatarVideoFrameBitmap(context, avatar.uriString, avatar.uri, avatar.thumbnailFrameMs)
        else -> null
    } ?: resId?.let { runCatching { BitmapFactory.decodeResource(context.resources, it) }.getOrNull() }
    if (!saved && photo != null && photo.width > 0 && photo.height > 0) {
        val edge = minOf(photo.width, photo.height)
        val left = (photo.width - edge) / 2
        val top = (photo.height - edge) / 2
        canvas.drawBitmap(photo, Rect(left, top, left + edge, top + edge), RectF(0f, 0f, size.toFloat(), size.toFloat()), paint)
    } else if (saved) {
        paint.color = foreground
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 8f
        paint.strokeJoin = Paint.Join.ROUND
        val bookmark = Path().apply { moveTo(46f, 30f); lineTo(98f, 30f); lineTo(98f, 112f); lineTo(72f, 93f); lineTo(46f, 112f); close() }
        canvas.drawPath(bookmark, paint)
    } else {
        if (avatar is ProfileAvatar.Emoji) {
            paint.color = avatar.bgStart.toArgb()
            canvas.drawCircle(mid, mid, mid, paint)
        }
        paint.color = foreground
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textSize = 52f
        val text = if (avatar is ProfileAvatar.Emoji) avatar.emoji else title.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.take(2).joinToString("") { it.take(1).uppercase() }.ifBlank { "·" }
        canvas.drawText(text, mid, mid - (paint.ascent() + paint.descent()) / 2, paint)
    }
    canvas.restore()
    return result
}
