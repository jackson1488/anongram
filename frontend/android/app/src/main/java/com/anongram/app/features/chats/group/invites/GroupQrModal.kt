package com.anongram.app.features.chats.group.invites

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.chats.common.IChatSession
import com.anongram.app.features.chats.group.domain.GroupDetailsUi
import com.anongram.app.features.chats.group.domain.GroupType
import com.anongram.app.features.chats.group.i18n.GroupI18n
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.MessageDirection
import com.anongram.app.features.chats.messages.domain.MessageStatus
import com.anongram.app.features.chats.tools.ForwardTargetPickerScreen
import com.anongram.app.features.chats.tools.forward.PendingForwardItem
import com.anongram.app.features.chats.tools.forward.PendingForwardStore
import com.anongram.app.features.chats.tools.i18n.ToolsI18n
import com.anongram.app.features.settings.qr.ui.components.QrCodeCard

/**
 * Полноценное окно QR-кода группы:
 * - Красивый QR-код по актуальной публичной или пригласительной ссылке группы;
 * - Кнопка «Поделиться» через системный Share Sheet;
 * - Кнопка «Переслать» через готовый экран [ForwardTargetPickerScreen].
 */
@Composable
fun GroupQrModal(
    group: GroupDetailsUi,
    sourceSession: IChatSession? = null,
    activeSessions: List<IChatSession> = emptyList(),
    onOpenTargetSession: (IChatSession) -> Unit = {},
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = GroupI18n.current
    val toolsStrings = ToolsI18n.current

    val revision by com.anongram.app.features.chats.group.crypto.GroupRosterTrust.revision.collectAsState()
    val shareUrl = remember(group, revision) {
        group.primaryInviteLink?.url?.takeIf { it.isNotBlank() }?.let {
            com.anongram.app.features.chats.group.crypto.GroupTrustedInvite.forSharing(context, group, it)
        } ?: if (group.groupType == GroupType.PUBLIC && group.publicHandle.isNotBlank()) {
            "https://api.anongram.kairat.engineer/${group.publicHandle.trim().removePrefix("@")}"
        } else "anongram://group/${group.groupId}"
    }

    var showForwardPicker by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = {
            if (showForwardPicker) showForwardPicker = false else onDismiss()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        if (showForwardPicker) {
            val forwardItem = remember(shareUrl, group.groupId) {
                PendingForwardItem(
                    key = "grp_qr_${group.groupId}_${System.currentTimeMillis()}",
                    resolvedMessage = ChatMessage(
                        id = "grp_qr_${System.currentTimeMillis()}",
                        direction = MessageDirection.OUTGOING,
                        text = shareUrl,
                        epochMs = System.currentTimeMillis(),
                        status = MessageStatus.SENT
                    )
                )
            }
            Box(modifier = Modifier.fillMaxSize()) {
                ForwardTargetPickerScreen(
                    activeSessions = activeSessions,
                    onClose = { showForwardPicker = false },
                    onSelectSavedMessages = {
                        showForwardPicker = false
                        onDismiss()
                        val saved = activeSessions.firstOrNull {
                            it.id == "0" || it.title.equals("Избранное", ignoreCase = true)
                        }
                        if (saved != null && sourceSession != null) {
                            PendingForwardStore.start(sourceSession, saved.id, listOf(forwardItem))
                            onOpenTargetSession(saved)
                        }
                    },
                    onSelectSession = { targetSession ->
                        showForwardPicker = false
                        onDismiss()
                        if (sourceSession != null) {
                            PendingForwardStore.start(sourceSession, targetSession.id, listOf(forwardItem))
                        }
                        onOpenTargetSession(targetSession)
                    },
                    onSelectGlobalItem = { _, _ ->
                        showForwardPicker = false
                        onDismiss()
                    }
                )
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .clip(RoundedCornerShape(26.dp))
                    .background(scheme.card)
                    .border(0.8.dp, scheme.cardBorder, RoundedCornerShape(26.dp))
                    .padding(20.dp)
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(scheme.surface)
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = strings.back,
                        tint = scheme.textSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = strings.qrCodeTitle,
                        color = scheme.textPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(14.dp))

                    QrCodeCard(
                        handleText = group.title,
                        qrPayload = shareUrl,
                        qrColor = scheme.accent
                    )

                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = strings.qrCodeCaption,
                        color = scheme.textSecondary,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                        lineHeight = 16.sp
                    )
                    Spacer(Modifier.height(16.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp)
                                .clip(RoundedCornerShape(23.dp))
                                .background(scheme.surface)
                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(23.dp))
                                .clickable {
                                    val intent = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_TEXT, shareUrl)
                                    }
                                    runCatching {
                                        context.startActivity(Intent.createChooser(intent, strings.share))
                                    }
                                },
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Share,
                                contentDescription = strings.share,
                                tint = scheme.textPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = strings.share,
                                color = scheme.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        if (activeSessions.isNotEmpty() && sourceSession != null) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(46.dp)
                                    .clip(RoundedCornerShape(23.dp))
                                    .background(scheme.accent)
                                    .clickable { showForwardPicker = true },
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.Reply,
                                    contentDescription = toolsStrings.forward,
                                    tint = scheme.onAccent,
                                    modifier = Modifier
                                        .size(18.dp)
                                        .graphicsLayer { scaleX = -1f }
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = toolsStrings.forward,
                                    color = scheme.onAccent,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
