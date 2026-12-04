package com.anongram.app.features.chats.mainmenu.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.FlameOrange
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.chats.common.IChatSession
import com.anongram.app.features.chats.direct.DirectChatSession
import com.anongram.app.features.chats.group.GroupChatSession
import com.anongram.app.features.chats.otp.OtpBurnChatSession

/**
 * Диалог подтверждения удаления (Telegram-style):
 * группа — «Покинуть чат», 1-на-1 — «Удалить чат» с галочкой
 * «Также удалить у собеседника», OTP — «Сжечь пад», мульти — «Удалить чаты».
 */
@Composable
internal fun DeleteSessionsDialog(
    sessions: List<IChatSession>,
    onConfirm: (alsoForPeer: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val strings = com.anongram.app.features.chats.mainmenu.i18n.ChatsMenuI18n.current
    val context = androidx.compose.ui.platform.LocalContext.current
    var alsoForPeer by remember { mutableStateOf(false) }
    var blockPeer by remember { mutableStateOf(false) }

    val single = sessions.singleOrNull()
    val title = when {
        single != null -> "${single.deleteActionLabel}?"
        else -> "Удалить чаты?"
    }
    val message = when {
        single is GroupChatSession -> "Вы покинете этот чат. История останется у участников."
        single is OtpBurnChatSession -> "Неиспользованные страницы пада будут сожжены безвозвратно."
        single is DirectChatSession -> "Чат будет удалён только у вас."
        else -> "Выбрано чатов: ${sessions.size}"
    }
    val confirmLabel = when (single) {
        is GroupChatSession -> strings.leaveGroup
        is OtpBurnChatSession -> "Сжечь"
        else -> strings.delete
    }
    val showPeerCheckbox = single is DirectChatSession

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = scheme.card,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (single != null) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                    ) {
                        com.anongram.app.features.profile.avatar.AnonPeerAvatarContent(
                            title = single.title,
                            avatarUri = single.avatarUri,
                            avatarResId = single.avatarResId,
                            monogram = single.avatarMonogram,
                            monogramFontSize = 14.sp,
                            emojiFontSize = 20.sp,
                            textColor = scheme.textPrimary,
                            modifier = Modifier.size(40.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                }
                Text(text = title, color = scheme.textPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            }
        },
        text = {
            androidx.compose.foundation.layout.Column {
                Text(text = message, color = scheme.textSecondary, fontSize = 13.sp)
                if (showPeerCheckbox) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { alsoForPeer = !alsoForPeer }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = alsoForPeer,
                            onCheckedChange = { alsoForPeer = it },
                            colors = CheckboxDefaults.colors(
                                checkedColor = scheme.accent,
                                uncheckedColor = scheme.textSecondary,
                                checkmarkColor = scheme.onAccent
                            )
                        )
                        Text(
                            text = "Также удалить у собеседника",
                            color = scheme.textPrimary,
                            fontSize = 13.sp
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { blockPeer = !blockPeer }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = blockPeer,
                            onCheckedChange = { blockPeer = it },
                            colors = CheckboxDefaults.colors(
                                checkedColor = scheme.accent,
                                uncheckedColor = scheme.textSecondary,
                                checkmarkColor = scheme.onAccent
                            )
                        )
                        Text(
                            text = "${strings.blockPeer} (${single?.title.orEmpty()})",
                            color = scheme.textPrimary,
                            fontSize = 13.sp
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (blockPeer && single is DirectChatSession) {
                    com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.block(context, single.id)
                }
                onConfirm(alsoForPeer)
            }) {
                Text(text = confirmLabel, color = FlameOrange, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "Отмена", color = scheme.textSecondary)
            }
        }
    )
}
