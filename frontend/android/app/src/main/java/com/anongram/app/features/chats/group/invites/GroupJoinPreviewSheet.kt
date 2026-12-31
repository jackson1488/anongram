package com.anongram.app.features.chats.group.invites

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.features.chats.group.data.DbGroupRepository
import com.anongram.app.features.chats.group.data.GroupRemoteApi
import com.anongram.app.features.chats.group.domain.GroupDetailsUi
import com.anongram.app.features.chats.group.i18n.GroupI18n
import com.anongram.app.features.chats.group.domain.GroupType
import com.anongram.app.features.profile.avatar.ProfileAvatar
import com.anongram.app.features.profile.avatar.ProfileAvatarStore
import com.anongram.app.features.profile.avatar.ProfileAvatarView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Шина показа шторки превью группы по пригласительной ссылке (`+code`).
 */
object GroupInvitePreviewBus {
    private val _pendingCode = MutableStateFlow<String?>(null)
    val pendingCode: StateFlow<String?> = _pendingCode.asStateFlow()

    fun show(code: String) {
        val clean = code.trim().removePrefix("+")
        if (clean.isNotBlank()) _pendingCode.value = clean
    }

    fun dismiss() {
        _pendingCode.value = null
    }
}

/**
 * Нижняя шторка превью группы по ссылке (аватар, название, описание, кнопка «Вступить» или «Подать заявку»).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupJoinPreviewSheet(
    code: String,
    onJoined: (GroupDetailsUi) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val lang by LanguageSettingsStore.language.collectAsState()
    val isRu = lang != AppLanguage.EN
    val groupStrings = GroupI18n.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var preview by remember(code) { mutableStateOf<GroupRemoteApi.GroupInvitePreviewDto?>(null) }
    var isLoading by remember(code) { mutableStateOf(true) }
    var isSubmitting by remember(code) { mutableStateOf(false) }
    var errorText by remember(code) { mutableStateOf<String?>(null) }

    LaunchedEffect(code) {
        val trustedLink = com.anongram.app.features.chats.group.crypto.GroupTrustedInvite.parse(code)
        trustedLink?.let { link ->
            DbGroupRepository.groupsFlow.value[link.groupId]?.let { existing ->
                com.anongram.app.features.chats.group.crypto.GroupTrustedInvite.remember(link)
                DbGroupRepository.upsertFromServerSnapshot(existing)
                onJoined(existing)
                return@LaunchedEffect
            }
        }
        DbGroupRepository.findByInviteOrHandle(code)?.let { localMatch ->
            onJoined(localMatch)
            return@LaunchedEffect
        }
        isLoading = true
        errorText = null
        GroupRemoteApi.previewInvite(context, code)
            .onSuccess { dto ->
                val alreadyIn = DbGroupRepository.groupsFlow.value[dto.groupId]
                if (alreadyIn != null) {
                    onJoined(alreadyIn)
                } else {
                    preview = dto
                }
            }
            .onFailure { err ->
                val rawErr = err.message.orEmpty()
                errorText = when {
                    rawErr.contains("invite_expired", true) ->
                        groupStrings.inviteExpiredError
                    rawErr.contains("invite_limit_reached", true) ->
                        groupStrings.inviteLimitError
                    rawErr.contains("invite_revoked", true) ->
                        groupStrings.inviteRevokedError
                    rawErr.contains("invite_not_found", true) || rawErr.contains("invalid_invite_code", true) ->
                        groupStrings.inviteInvalidError
                    else -> groupStrings.inviteNetworkError
                }
            }
        isLoading = false
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = scheme.card,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .safeNavigationBarPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(32.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onDismiss),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = null,
                    tint = scheme.textSecondary,
                    modifier = Modifier.size(22.dp)
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (isLoading) {
                    Spacer(Modifier.height(28.dp))
                    CircularProgressIndicator(color = scheme.accent)
                    Spacer(Modifier.height(28.dp))
                } else if (errorText != null || preview == null) {
                    Spacer(Modifier.height(20.dp))
                    Text(
                        text = errorText ?: (if (isRu) "Не удалось загрузить группу" else "Failed to load group"),
                        color = scheme.textSecondary,
                        fontSize = 15.sp,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(20.dp))
                } else {
                    val info = preview!!
                    val avatar = remember(info.avatarSpec) {
                        info.avatarSpec.takeIf { it.isNotBlank() }
                            ?.let { ProfileAvatarStore.parseContactAvatarSpec(it) }
                            ?.takeIf { it !is ProfileAvatar.None }
                    }
                    Box(
                        modifier = Modifier
                            .size(80.dp)
                            .clip(CircleShape)
                            .background(scheme.accent.copy(alpha = 0.22f))
                            .border(1.dp, scheme.cardBorder, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        if (avatar != null) {
                            ProfileAvatarView(
                                avatar = avatar,
                                displayName = info.title,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Text(
                                text = info.title.take(1).uppercase().ifBlank { "G" },
                                color = scheme.accent,
                                fontSize = 30.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    Text(
                        text = info.title,
                        color = scheme.textPrimary,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )

                    Spacer(Modifier.height(4.dp))

                    val typeText = if (info.groupType == GroupType.PUBLIC) {
                        if (isRu) "публичная группа" else "public group"
                    } else {
                        if (isRu) "частная группа" else "private group"
                    }
                    Text(
                        text = if (info.memberCount > 0) "$typeText • ${info.memberCount}" else typeText,
                        color = scheme.textSecondary,
                        fontSize = 13.sp
                    )

                    if (info.description.isNotBlank()) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = info.description,
                            color = scheme.textPrimary,
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Spacer(Modifier.height(22.dp))

                    val existingGroups by DbGroupRepository.groupsFlow.collectAsState()
                    val alreadyMemberGroup = existingGroups[info.groupId]
                    val btnLabel = when {
                        alreadyMemberGroup != null -> if (isRu) "Открыть группу" else "Open Group"
                        info.requiresApproval -> if (isRu) "Подать заявку" else "Request to Join"
                        else -> if (isRu) "Вступить" else "Join Group"
                    }

                    Button(
                        onClick = {
                            if (alreadyMemberGroup != null) {
                                onJoined(alreadyMemberGroup)
                                return@Button
                            }
                            if (isSubmitting) return@Button
                            isSubmitting = true
                            scope.launch {
                                GroupRemoteApi.joinByInviteWithApproval(context, code)
                                    .onSuccess { outcome ->
                                        when (outcome) {
                                            is GroupRemoteApi.JoinInviteOutcome.Joined -> {
                                                DbGroupRepository.upsertJoinedGroupFromServerSnapshot(outcome.group)
                                                if (outcome.group.recentActionsRevision == 0L) {
                                                    com.anongram.app.features.transfer.MultiDeviceChatSyncManager.sendGroupServiceEvent(
                                                        context = context,
                                                        groupId = outcome.group.groupId,
                                                        serviceAction = "MEMBER_JOINED_LINK"
                                                    )
                                                }
                                                onJoined(outcome.group)
                                            }
                                            is GroupRemoteApi.JoinInviteOutcome.PendingApproval -> {
                                                Toast.makeText(
                                                    context,
                                                    if (isRu) "Заявка на вступление отправлена" else "Join request sent",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                                onDismiss()
                                            }
                                        }
                                    }
                                    .onFailure {
                                        Toast.makeText(
                                            context,
                                            if (isRu) "Не удалось выполнить запрос" else "Failed to join",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                isSubmitting = false
                            }
                        },
                        enabled = !isSubmitting,
                        shape = RoundedCornerShape(24.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = scheme.accent,
                            contentColor = scheme.onAccent
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                    ) {
                        if (isSubmitting) {
                            CircularProgressIndicator(
                                color = scheme.onAccent,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(20.dp)
                            )
                        } else {
                            Text(
                                text = btnLabel,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    if (info.requiresApproval) {
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = if (isRu) {
                                "Новые участники могут вступить в группу только после одобрения администраторами."
                            } else {
                                "New members can join this group only after approval by an administrator."
                            },
                            color = scheme.textSecondary,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}
