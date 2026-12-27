package com.anongram.app.features.chats.group.members

import android.content.Context
import android.widget.Toast
import kotlinx.coroutines.launch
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
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.features.chats.direct.PeerPresenceStore
import com.anongram.app.features.chats.group.i18n.GroupI18n
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.MessageDirection
import com.anongram.app.features.chats.messages.domain.MessageStatus
import com.anongram.app.features.contacts.common.Contact
import com.anongram.app.features.profile.avatar.ProfileAvatar
import com.anongram.app.features.profile.avatar.ProfileAvatarStore
import com.anongram.app.features.profile.avatar.ProfileAvatarView
import com.anongram.app.features.transfer.MultiDeviceChatSyncManager
import java.util.UUID

/**
 * Проверяет, запретил ли контакт прямое добавление в группы (`invitePolicy == NOBODY` или `CONTACTS` вне контактов).
 */
fun isContactInviteRestricted(contact: Contact, checkContactsOnServer: Boolean = false): Boolean {
    val cleanId = contact.publicIdHex.ifBlank { contact.id }
        .trim().lowercase().removePrefix("dm_").removePrefix("p2p_")
    val state = PeerPresenceStore.peerStates.value[cleanId]
    val policy = state?.invitePolicy?.uppercase() ?: "EVERYBODY"
    return policy == "NOBODY" || (policy == "CONTACTS" && !checkContactsOnServer)
}

/**
 * Отправляет пригласительную ссылку группы контакту в личный чат (1-на-1 DM).
 */
fun sendGroupInviteLinkDm(context: Context, contact: Contact, inviteUrl: String) {
    val cleanId = contact.publicIdHex.ifBlank { contact.id }
        .trim().lowercase().removePrefix("dm_").removePrefix("p2p_")
    if (cleanId.isBlank() || inviteUrl.isBlank()) return
    val dmChatId = "dm_$cleanId"
    val now = System.currentTimeMillis()
    val msg = ChatMessage(
        id = UUID.randomUUID().toString(),
        direction = MessageDirection.OUTGOING,
        text = inviteUrl,
        epochMs = now,
        status = MessageStatus.SENDING
    )
    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO).launch {
        com.anongram.app.core.db.schema.chats.ChatsDbDao.upsertMessage(dmChatId, msg)
        MultiDeviceChatSyncManager.publishMessageUpsert(dmChatId, msg, forceRetry = true)
        MultiDeviceChatSyncManager.flushPendingOutboxNow(context.applicationContext, forceHttp = true)
    }
}

/**
 * Нижняя шторка «Пригласить по ссылке», если пользователь запретил добавлять себя в группы.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupInviteRestrictedSheet(
    restrictedContacts: List<Contact>,
    inviteUrl: String,
    onDismiss: () -> Unit
) {
    if (restrictedContacts.isEmpty()) {
        onDismiss()
        return
    }
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = GroupI18n.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedIds by remember(restrictedContacts) {
        mutableStateOf(restrictedContacts.map { it.id }.toSet())
    }
    val peerStates by PeerPresenceStore.peerStates.collectAsState()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = scheme.card,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .safeNavigationBarPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(CircleShape)
                    .background(scheme.accent),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Link,
                    contentDescription = null,
                    tint = scheme.onAccent,
                    modifier = Modifier.size(26.dp)
                )
            }

            Spacer(Modifier.height(14.dp))

            Text(
                text = strings.inviteRestrictedTitle,
                color = scheme.textPrimary,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )

            Spacer(Modifier.height(8.dp))

            val bodyText = if (restrictedContacts.size == 1) {
                String.format(strings.inviteRestrictedSingle, restrictedContacts.first().name)
            } else {
                strings.inviteRestrictedMulti
            }
            Text(
                text = bodyText,
                color = scheme.textSecondary,
                fontSize = 14.sp,
                lineHeight = 19.sp,
                textAlign = TextAlign.Center
            )

            Spacer(Modifier.height(16.dp))

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                restrictedContacts.forEach { contact ->
                    val isChecked = contact.id in selectedIds
                    val cleanId = contact.publicIdHex.ifBlank { contact.id }
                        .trim().lowercase().removePrefix("dm_").removePrefix("p2p_")
                    val liveSpec = peerStates[cleanId]?.avatarSpec?.takeIf { it.isNotBlank() }
                        ?: contact.avatarUri?.takeIf { it.isNotBlank() }
                    val resolvedAvatar = remember(liveSpec) {
                        liveSpec?.let { ProfileAvatarStore.parseContactAvatarSpec(it) }
                            ?.takeIf { it !is ProfileAvatar.None }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable {
                                selectedIds = if (isChecked) selectedIds - contact.id else selectedIds + contact.id
                            }
                            .padding(horizontal = 6.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(modifier = Modifier.size(46.dp)) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(CircleShape)
                                    .background(scheme.accent.copy(alpha = 0.20f)),
                                contentAlignment = Alignment.Center
                            ) {
                                if (resolvedAvatar != null) {
                                    ProfileAvatarView(
                                        avatar = resolvedAvatar,
                                        displayName = contact.name,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    Text(
                                        text = contact.name.take(1).uppercase(),
                                        color = scheme.accent,
                                        fontSize = 18.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                            if (isChecked) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .size(18.dp)
                                        .clip(CircleShape)
                                        .background(scheme.accent)
                                        .border(1.5.dp, scheme.card, CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = scheme.onAccent,
                                        modifier = Modifier.size(12.dp)
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = contact.name,
                                color = scheme.textPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (contact.isOnline) strings.online else strings.lastSeenRecently,
                                color = if (contact.isOnline) scheme.accent else scheme.textSecondary,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(18.dp))

            Button(
                onClick = {
                    val toSend = restrictedContacts.filter { it.id in selectedIds }
                    toSend.forEach { sendGroupInviteLinkDm(context, it, inviteUrl) }
                    if (toSend.isNotEmpty()) {
                        Toast.makeText(context, strings.inviteLinkSentToast, Toast.LENGTH_SHORT).show()
                    }
                    onDismiss()
                },
                enabled = selectedIds.isNotEmpty() && inviteUrl.isNotBlank(),
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = scheme.accent,
                    contentColor = scheme.onAccent
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
            ) {
                Text(
                    text = String.format(strings.sendInviteLinkBtn, selectedIds.size),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}
