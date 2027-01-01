package com.anongram.app.features.chats.ui

import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.NotificationsPaused
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VolumeOff
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material.icons.outlined.WifiTethering
import com.anongram.app.features.chats.mainmenu.components.MuteDurationSheet
import com.anongram.app.features.settings.notifications.data.ChatNotificationSettings
import com.anongram.app.features.settings.notifications.data.NotificationDelivery
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.R
import com.anongram.app.core.theme.FlameOrange
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.chats.common.IChatSession
import com.anongram.app.features.chats.messages.state.SelfDestruct

/**
 * Верхняя панель чата — парящие закругленные «таблетки»:
 * - Слева: кнопка назад
 * - По центру: аватар + имя + нежный статус «в сети»
 * - Справа: аудиозвонок и три точки ВМЕСТЕ в одной таблетке.
 */
@Composable
internal fun ChatTopBar(
    session: IChatSession,
    isPeerTyping: Boolean,
    peerActivity: String?,
    selfDestruct: SelfDestruct,
    onBack: () -> Unit,
    onOpenSearch: () -> Unit,
    onCycleWallpaper: () -> Unit,
    onOpenChatTheme: () -> Unit = {},
    onOpenKeyCheck: () -> Unit,
    onSelfDestruct: () -> Unit,
    onClearHistory: (forEveryone: Boolean) -> Unit,
    onDeleteChat: (forEveryone: Boolean) -> Unit,
    onOpenNotifications: () -> Unit,
    onOpenProfile: () -> Unit = {},
    onOpenDirectP2p: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Таблетка 1: Назад (высота 50dp, ширина 50dp)
        TopPill(modifier = Modifier.size(50.dp)) {
            CompactIconButton(
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                description = "Назад",
                tint = scheme.textSecondary,
                onClick = onBack
            )
        }

        // Таблетка 2: Аватар + Имя + Нежный статус (растягивается между кнопками слева и справа, высота 50dp)
        TopPill(
            modifier = Modifier
                .weight(1f)
                .height(50.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenProfile)
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val deletedIds by com.anongram.app.features.chats.direct.DeletedAccountsStore.deletedIds.collectAsState()
                val peerStates by com.anongram.app.features.chats.direct.PeerPresenceStore.peerStates.collectAsState()
                val myPrivacy by com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore.state.collectAsState()
                val contacts by com.anongram.app.features.contacts.data.InMemoryContactRepository.contactsFlow.collectAsState()
                val appLang by com.anongram.app.core.i18n.LanguageSettingsStore.language.collectAsState()
                val isRu = appLang == com.anongram.app.core.i18n.AppLanguage.RU
                val devState by com.anongram.app.features.settings.dev.data.DevModeStore.state.collectAsState()
                val deviceNetOnline by com.anongram.app.features.transfer.MultiDeviceChatSyncManager.deviceNetworkOnlineFlow.collectAsState()
                val wsHealthy by com.anongram.app.features.transfer.MultiDeviceChatSyncManager.wsHealthyFlow.collectAsState()
                val isLocalOnline = (!devState.enabled || devState.networkEnabled) && deviceNetOnline && wsHealthy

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

                val isGroupSession = session is com.anongram.app.features.chats.group.GroupChatSession
                val groupStrings = com.anongram.app.features.chats.group.i18n.GroupI18n.current
                val allGroupsMap by com.anongram.app.features.chats.group.data.InMemoryGroupRepository.groupsFlow.collectAsState()
                val groupDetailsState = remember(allGroupsMap, session.id, isGroupSession) {
                    if (isGroupSession) {
                        allGroupsMap[session.id]
                            ?: com.anongram.app.features.chats.group.data.InMemoryGroupRepository.ensureGroup(
                                session = session as com.anongram.app.features.chats.group.GroupChatSession,
                                ownerName = "Anon"
                            )
                    } else null
                }
                val groupAvatarsMap by com.anongram.app.features.chats.group.data.GroupAvatarStore.avatarsByGroup.collectAsState()
                val groupPrimaryAvatar = remember(groupAvatarsMap, session.id, isGroupSession) {
                    if (isGroupSession) {
                        com.anongram.app.features.chats.group.data.GroupAvatarStore.primaryAvatarFor(session.id)
                    } else com.anongram.app.features.profile.avatar.ProfileAvatar.None
                }

                // 3-слойное правило имени:
                // 1) Группа -> живое название из GroupRepository
                // 2) Удалённый аккаунт -> "Удалённый аккаунт"
                // 3) Локальный контакт / сервер
                val displayTitle = when {
                    isGroupSession -> groupDetailsState?.title?.ifBlank { session.title } ?: session.title
                    isPeerDeleted -> com.anongram.app.features.chats.direct.DeletedAccountI18n.deletedAccountLabel
                    remotePeer.isBlockedByPeer && savedContact == null -> session.fingerprint.ifBlank { session.id.removePrefix("dm_") }
                    savedContact != null && savedContact.name.isNotBlank() -> savedContact.name
                    remotePeer.displayName.isNotBlank() -> remotePeer.displayName
                    remotePeer.handle.isNotBlank() -> remotePeer.handle.removePrefix("@")
                    else -> session.title
                }
                val effectiveAvatarUri = when {
                    isGroupSession -> session.avatarUri
                    isPeerDeleted || remotePeer.peerHidesAvatar -> null
                    remotePeer.avatarSpec.isNotBlank() -> remotePeer.avatarSpec
                    remotePeer.publicId.isNotBlank() -> null
                    else -> session.avatarUri
                }
                if (isGroupSession && groupPrimaryAvatar !is com.anongram.app.features.profile.avatar.ProfileAvatar.None) {
                    com.anongram.app.features.profile.avatar.ProfileAvatarView(
                        avatar = groupPrimaryAvatar,
                        displayName = displayTitle,
                        modifier = Modifier.size(34.dp).clip(CircleShape)
                    )
                } else if (!isGroupSession && isPeerDeleted) {
                    com.anongram.app.features.chats.direct.DeletedAccountGhostAvatar(
                        modifier = Modifier.size(34.dp)
                    )
                } else {
                    PeerAvatar(
                        title = displayTitle,
                        accent = scheme.accent,
                        avatarResId = session.avatarResId,
                        avatarUri = effectiveAvatarUri
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = displayTitle,
                            color = if (isPeerDeleted) scheme.textSecondary else scheme.textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(
                            imageVector = Icons.Outlined.Lock,
                            contentDescription = "Сквозное шифрование",
                            tint = scheme.accent,
                            modifier = Modifier.size(10.dp)
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val transferState by com.anongram.app.features.transfer.TransferProgressRegistry.state.collectAsState()
                        val isSyncingChat = transferState.isChatSyncing(session.id)
                        val transferStrings = com.anongram.app.features.transfer.i18n.TransferI18n.current
                        if (isSyncingChat) {
                            androidx.compose.material3.CircularProgressIndicator(
                                strokeWidth = 1.6.dp,
                                color = scheme.accent,
                                modifier = Modifier.size(10.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                        }
                        val isPeerInContacts = savedContact != null
                        val resolvedStatus = when {
                            isGroupSession -> groupStrings.membersCount(
                                groupDetailsState?.members?.size
                                    ?: (session as com.anongram.app.features.chats.group.GroupChatSession).memberCount
                            )
                            isPeerDeleted -> com.anongram.app.features.chats.direct.PeerPresenceStore.formatStatusLine(
                                rawPeerId = session.id,
                                isOnlineFallback = false,
                                lastMessageEpochMs = 0L,
                                isPeerInContacts = isPeerInContacts,
                                myPolicy = myPrivacy,
                                snapshot = peerStates,
                                fallbackFingerprint = session.fingerprint,
                                isRu = isRu,
                                isDeleted = true,
                                isLocalOnline = isLocalOnline
                            )
                            isSyncingChat -> transferStrings.chatSyncingSubtitle
                            peerActivity != null -> peerActivity
                            isPeerTyping -> if (isRu) "печатает…" else "typing…"
                            else -> com.anongram.app.features.chats.direct.PeerPresenceStore.formatStatusLine(
                                rawPeerId = session.id,
                                isOnlineFallback = session.isOnline,
                                lastMessageEpochMs = session.lastMessageEpochMs,
                                isPeerInContacts = isPeerInContacts,
                                myPolicy = myPrivacy,
                                snapshot = peerStates,
                                fallbackFingerprint = session.fingerprint,
                                isRu = isRu,
                                isDeleted = false,
                                isLocalOnline = isLocalOnline
                            )
                        }
                        val isOnlineHighlight = resolvedStatus == "в сети" || resolvedStatus == "online"
                        val showTypingDots = !isSyncingChat && !isPeerDeleted && (isPeerTyping || peerActivity != null)
                        if (showTypingDots) {
                            val inf = androidx.compose.animation.core.rememberInfiniteTransition(label = "typingDots")
                            val p1 by inf.animateFloat(
                                initialValue = 0.25f,
                                targetValue = 1f,
                                animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                                    animation = androidx.compose.animation.core.tween(450),
                                    repeatMode = androidx.compose.animation.core.RepeatMode.Reverse,
                                    initialStartOffset = androidx.compose.animation.core.StartOffset(0)
                                ),
                                label = "d1"
                            )
                            val p2 by inf.animateFloat(
                                initialValue = 0.25f,
                                targetValue = 1f,
                                animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                                    animation = androidx.compose.animation.core.tween(450),
                                    repeatMode = androidx.compose.animation.core.RepeatMode.Reverse,
                                    initialStartOffset = androidx.compose.animation.core.StartOffset(150)
                                ),
                                label = "d2"
                            )
                            val p3 by inf.animateFloat(
                                initialValue = 0.25f,
                                targetValue = 1f,
                                animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                                    animation = androidx.compose.animation.core.tween(450),
                                    repeatMode = androidx.compose.animation.core.RepeatMode.Reverse,
                                    initialStartOffset = androidx.compose.animation.core.StartOffset(300)
                                ),
                                label = "d3"
                            )
                            val typingLabel = resolvedStatus.trimEnd('…', '.')
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.5.dp)
                            ) {
                                Text(
                                    text = typingLabel,
                                    color = scheme.accent.copy(alpha = 0.9f),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                Spacer(modifier = Modifier.width(2.dp))
                                listOf(p1, p2, p3).forEach { a ->
                                    Box(
                                        modifier = Modifier
                                            .size(3.5.dp)
                                            .clip(CircleShape)
                                            .background(scheme.accent.copy(alpha = a))
                                    )
                                }
                            }
                        } else {
                            Text(
                                text = resolvedStatus,
                                color = if (isSyncingChat || isOnlineHighlight) {
                                    scheme.accent.copy(alpha = 0.85f)
                                } else {
                                    scheme.textMuted
                                },
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (selfDestruct != SelfDestruct.OFF) {
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.Outlined.Timer,
                                contentDescription = "Таймер самоуничтожения: ${selfDestruct.label}",
                                tint = FlameOrange,
                                modifier = Modifier.size(11.dp)
                            )
                            Spacer(modifier = Modifier.width(2.dp))
                            Text(
                                text = selfDestruct.label,
                                color = FlameOrange,
                                fontSize = 9.sp
                            )
                        }
                    }
                }
                if (session is com.anongram.app.features.chats.direct.DirectChatSession) {
                    Spacer(modifier = Modifier.width(6.dp))
                    com.anongram.app.features.chats.direct.verification.ui.E2eeAnimatedBadge(
                        onClick = onOpenKeyCheck,
                        size = 34.dp,
                        playKey = session.id
                    )
                }
            }
        }

        // Таблетка 3: Аудиозвонок и Три точки ВМЕСТЕ (высота 50dp)
        val topBarDeletedIds by com.anongram.app.features.chats.direct.DeletedAccountsStore.deletedIds.collectAsState()
        val topBarPeerStates by com.anongram.app.features.chats.direct.PeerPresenceStore.peerStates.collectAsState()
        val topBarRemotePeer = com.anongram.app.features.chats.direct.PeerPresenceStore.getPeerState(
            rawPeerId = session.id,
            fallbackFingerprint = session.fingerprint,
            snapshot = topBarPeerStates
        )
        val topBarPeerDeleted = com.anongram.app.features.chats.direct.DeletedAccountsStore.normalize(session.id) in topBarDeletedIds ||
            com.anongram.app.features.chats.direct.DeletedAccountsStore.normalize(session.fingerprint) in topBarDeletedIds ||
            (topBarRemotePeer.publicId.isNotBlank() && topBarRemotePeer.publicId in topBarDeletedIds)
        val devicePerms by com.anongram.app.features.settings.devices.remote.data.LocalDevicePermissionsStore.state.collectAsState()
        val isGroupTopBar = session is com.anongram.app.features.chats.group.GroupChatSession
        val canCallPeer = !isGroupTopBar && devicePerms.acceptCalls && !topBarPeerDeleted && !topBarRemotePeer.isBlockedByPeer && topBarRemotePeer.allowCalls
        TopPill(modifier = Modifier.height(50.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 4.dp)
            ) {
                if (canCallPeer) {
                    CompactIconButton(
                        painter = painterResource(id = R.drawable.ic_phone),
                        description = "Аудиозвонок",
                        tint = scheme.textSecondary,
                        onClick = { /* Аудиозвонок */ }
                    )
                }
                if (isGroupTopBar) {
                    val contextForRole = androidx.compose.ui.platform.LocalContext.current
                    val allGroupsForMenu by com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.collectAsState()
                    val currentGroup = allGroupsForMenu[session.id]
                    val myIdForMenu = remember(contextForRole) {
                        com.anongram.app.features.auth.data.crypto.KeystoreVault(contextForRole).loadIdentity()
                            ?.publicId?.trim()?.lowercase().orEmpty()
                    }
                    val myRoleForMenu = remember(currentGroup, myIdForMenu) {
                        currentGroup?.members?.firstOrNull {
                            it.id.trim().lowercase().removePrefix("dm_") == myIdForMenu
                        }?.role ?: if (currentGroup?.members?.firstOrNull()?.id == "self_owner") {
                            com.anongram.app.features.chats.group.domain.GroupMemberRole.OWNER
                        } else {
                            com.anongram.app.features.chats.group.domain.GroupMemberRole.MEMBER
                        }
                    }
                    ChatMenu(
                        session = session,
                        accent = scheme.accent,
                        isGroup = true,
                        groupRole = myRoleForMenu,
                        onOpenSearch = onOpenSearch,
                        onCycleWallpaper = onCycleWallpaper,
                        onOpenChatTheme = onOpenChatTheme,
                        onOpenNotifications = onOpenNotifications,
                        onClearHistory = onClearHistory,
                        onDeleteChat = onDeleteChat
                    )
                } else {
                    ChatMenu(
                        session = session,
                        accent = scheme.accent,
                        isGroup = false,
                        groupRole = null,
                        onOpenSearch = onOpenSearch,
                        onCycleWallpaper = onCycleWallpaper,
                        onOpenChatTheme = onOpenChatTheme,
                        onOpenNotifications = onOpenNotifications,
                        onClearHistory = onClearHistory,
                        onDeleteChat = onDeleteChat
                    )
                }
            }
        }
    }
}

private fun statusLine(isPeerTyping: Boolean, peerActivity: String?, session: IChatSession): String =
    when {
        peerActivity != null -> peerActivity
        isPeerTyping -> "печатает…"
        session.isOnline -> "в сети"
        else -> "был(а) недавно"
    }

/**
 * Меню чата (три точки):
 * Раскрывается ПРЯМО ПОВЕРХ самой кнопки трёх точек (Telegram-style).
 */
@Composable
private fun ChatMenu(
    session: IChatSession,
    accent: Color,
    isGroup: Boolean = false,
    groupRole: com.anongram.app.features.chats.group.domain.GroupMemberRole? = null,
    onOpenSearch: () -> Unit,
    onCycleWallpaper: () -> Unit,
    onOpenChatTheme: () -> Unit,
    onOpenNotifications: () -> Unit,
    onClearHistory: (forEveryone: Boolean) -> Unit,
    onDeleteChat: (forEveryone: Boolean) -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val toolsStrings = com.anongram.app.features.chats.tools.i18n.ToolsI18n.current
    val devicePerms by com.anongram.app.features.settings.devices.remote.data.LocalDevicePermissionsStore.state.collectAsState()
    val soundContext = androidx.compose.ui.platform.LocalContext.current
    val soundStrings = com.anongram.app.features.settings.notifications.i18n.NotificationsI18n.current
    val notificationRevision by ChatNotificationSettings.changes.collectAsState()
    val chatPrefs = remember(soundContext, session.id, notificationRevision) {
        ChatNotificationSettings.get(soundContext, session.id)
    }
    val soundMuted = ChatNotificationSettings.effectiveDelivery(
        ChatNotificationSettings.get(soundContext), chatPrefs
    ) == NotificationDelivery.QUIET
    val isGroupOwner = isGroup && groupRole == com.anongram.app.features.chats.group.domain.GroupMemberRole.OWNER
    val isGroupPrivileged = isGroup && (isGroupOwner || groupRole == com.anongram.app.features.chats.group.domain.GroupMemberRole.ADMIN)
    var menuOpen by remember { mutableStateOf(false) }
    var isNotificationsSubmenu by remember { mutableStateOf(false) }
    var durationMode by remember { mutableStateOf<NotificationDelivery?>(null) }
    var showClearHistoryDialog by remember { mutableStateOf(false) }
    var showDeleteChatDialog by remember { mutableStateOf(false) }

    Box {
        CompactIconButton(
            icon = Icons.Outlined.MoreVert,
            description = "Меню чата",
            tint = scheme.textSecondary,
            onClick = {
                isNotificationsSubmenu = false
                menuOpen = true
            }
        )

        // Меню перекрывает саму кнопку трёх точек (offset y = -44.dp), непрозрачный фон
        DropdownMenu(
            expanded = menuOpen,
            onDismissRequest = {
                menuOpen = false
                isNotificationsSubmenu = false
            },
            offset = DpOffset(x = 0.dp, y = (-44).dp),
            shape = RoundedCornerShape(16.dp),
            containerColor = scheme.islandBg,
            border = BorderStroke(1.dp, scheme.islandBorder)
        ) {
            if (!isNotificationsSubmenu) {
                // 1. Уведомления > (Колокольчик)
                MenuAction(
                    icon = Icons.Outlined.Notifications,
                    label = if (toolsStrings.isRussian) "Уведомления" else "Notifications",
                    trailing = Icons.AutoMirrored.Outlined.KeyboardArrowRight
                ) {
                    isNotificationsSubmenu = true
                }

                // 2. Видеозвонок (1-на-1)
                if (!isGroup && devicePerms.acceptCalls) {
                    MenuAction(
                        painter = painterResource(id = R.drawable.ic_video),
                        label = if (toolsStrings.isRussian) "Видеозвонок" else "Video call"
                    ) {
                        menuOpen = false
                    }
                }

                // 3. Поиск
                MenuAction(
                    painter = painterResource(id = R.drawable.ic_search),
                    label = toolsStrings.searchPlaceholder
                ) {
                    menuOpen = false
                    onOpenSearch()
                }

                if (!isGroup || isGroupOwner) {
                    // 4. Тема чата
                    MenuAction(
                        icon = androidx.compose.material.icons.Icons.Outlined.Palette,
                        label = com.anongram.app.features.chats.input.i18n.LocalInputStrings.current.chatThemeTitle
                    ) {
                        menuOpen = false
                        onOpenChatTheme()
                    }

                    // 5. Изменить обои
                    MenuAction(
                        painter = painterResource(id = R.drawable.ic_gallery_horizontal_end),
                        label = if (toolsStrings.isRussian) "Изменить обои" else "Change wallpaper"
                    ) {
                        menuOpen = false
                        onCycleWallpaper()
                    }
                }

                if (devicePerms.canClearHistory || isGroup) {
                    // 6. Очистить историю (у обычного участника группы — только локально)
                    MenuAction(
                        painter = painterResource(id = R.drawable.ic_broom),
                        label = toolsStrings.clearHistoryTitle
                    ) {
                        menuOpen = false
                        showClearHistoryDialog = true
                    }
                }

                if (isGroup || devicePerms.canClearHistory) {
                    // 7. Удалить чат (1-на-1) / Удалить и покинуть (Owner) / Покинуть группу (Admin & Member)
                    val destructiveLabel = when {
                        !isGroup -> toolsStrings.deleteChatTitle
                        isGroupOwner -> toolsStrings.deleteGroupTitle
                        else -> toolsStrings.leaveGroupTitle
                    }
                    MenuAction(
                        painter = painterResource(id = R.drawable.ic_trash),
                        label = destructiveLabel,
                        tint = Color(0xFFFF5252)
                    ) {
                        menuOpen = false
                        showDeleteChatDialog = true
                    }
                }
            } else {
                // Подменю «Уведомления» (Фото 2)
                // 1. ← Назад
                MenuAction(
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    label = "Назад"
                ) {
                    isNotificationsSubmenu = false
                }

                // 2. Выключить звук
                MenuAction(
                    icon = Icons.Outlined.VolumeOff,
                    label = if (soundMuted) soundStrings.sound else soundStrings.silent
                ) {
                    ChatNotificationSettings.set(soundContext, session.id, chatPrefs.copy(
                        delivery = if (soundMuted) NotificationDelivery.ALERT else NotificationDelivery.QUIET,
                        quietUntil = 0
                    ))
                    menuOpen = false
                    isNotificationsSubmenu = false
                }

                // 3. Выключить на время... (Фото 3)
                MenuAction(
                    icon = Icons.Outlined.NotificationsPaused,
                    label = soundStrings.muteTemporarily
                ) {
                    menuOpen = false
                    isNotificationsSubmenu = false
                    durationMode = NotificationDelivery.OFF
                }

                MenuAction(icon = Icons.Outlined.VolumeOff, label = soundStrings.quietTemporarily) {
                    menuOpen = false
                    isNotificationsSubmenu = false
                    durationMode = NotificationDelivery.QUIET
                }

                // 4. Настроить
                MenuAction(
                    icon = Icons.Outlined.Tune,
                    label = "Настроить"
                ) {
                    menuOpen = false
                    isNotificationsSubmenu = false
                    onOpenNotifications()
                }

                // 5. Выключить уведомления (красным)
                MenuAction(
                    icon = Icons.Outlined.NotificationsOff,
                    label = if (session.isMuted) soundStrings.sound else soundStrings.off
                ) {
                    ChatNotificationSettings.setChatMuted(session.id, if (session.isMuted) null else 0L)
                    menuOpen = false
                    isNotificationsSubmenu = false
                }
            }
        }
    }

    // Bottom-sheet выбора времени отключения уведомлений (Фото 3)
    durationMode?.let { mode ->
        MuteDurationSheet(
            onSelect = { duration ->
                val until = duration.untilEpochMs()
                if (mode == NotificationDelivery.OFF) {
                    ChatNotificationSettings.setChatMuted(session.id, until)
                } else {
                    ChatNotificationSettings.set(soundContext, session.id, chatPrefs.copy(
                        delivery = if (until == 0L) NotificationDelivery.QUIET else chatPrefs.delivery,
                        quietUntil = until
                    ))
                }
                durationMode = null
            },
            onDismiss = { durationMode = null },
            title = if (mode == NotificationDelivery.QUIET) soundStrings.quietTemporarily else soundStrings.muteTemporarily
        )
    }

    // Диалог подтверждения очистки истории
    if (showClearHistoryDialog) {
        ClearHistoryDialog(
            peerName = session.title,
            isGroup = isGroup,
            canClearForEveryone = !isGroup || isGroupPrivileged,
            onConfirm = { alsoForPeer ->
                showClearHistoryDialog = false
                onClearHistory(if (!isGroup || isGroupPrivileged) alsoForPeer else false)
            },
            onDismiss = { showClearHistoryDialog = false }
        )
    }

    // Диалог подтверждения удаления чата / выхода из группы
    if (showDeleteChatDialog) {
        DeleteChatDialog(
            peerName = session.title,
            accent = accent,
            avatarResId = session.avatarResId,
            avatarUri = session.avatarUri,
            isGroup = isGroup,
            isGroupOwner = isGroupOwner,
            onConfirm = { alsoForPeer ->
                showDeleteChatDialog = false
                onDeleteChat(if (isGroup) isGroupOwner else alsoForPeer)
            },
            onDismiss = { showDeleteChatDialog = false }
        )
    }
}

/**
 * Диалог подтверждения очистки истории (для обычных участников группы — строго локально без галочки).
 */
@Composable
private fun ClearHistoryDialog(
    peerName: String,
    isGroup: Boolean = false,
    canClearForEveryone: Boolean = true,
    onConfirm: (alsoDeleteForPeer: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val strings = com.anongram.app.features.chats.tools.i18n.ToolsI18n.current
    var alsoDeleteForPeer by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(20.dp),
        containerColor = scheme.card,
        title = {
            Text(
                text = strings.clearHistoryTitle,
                color = scheme.textPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = if (isGroup) strings.clearGroupHistoryPrompt(peerName) else strings.clearHistoryPrompt(peerName),
                    color = scheme.textSecondary,
                    fontSize = 14.sp
                )
                if (canClearForEveryone) {
                    Spacer(modifier = Modifier.height(14.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { alsoDeleteForPeer = !alsoDeleteForPeer }
                            .padding(vertical = 4.dp)
                    ) {
                        Checkbox(
                            checked = alsoDeleteForPeer,
                            onCheckedChange = { alsoDeleteForPeer = it },
                            colors = CheckboxDefaults.colors(
                                checkedColor = scheme.accent,
                                checkmarkColor = scheme.onAccent,
                                uncheckedColor = scheme.textSecondary
                            )
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (isGroup) strings.alsoClearForAllMembers else strings.alsoClearForPeer(peerName),
                            color = scheme.textPrimary,
                            fontSize = 13.sp
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(if (canClearForEveryone) alsoDeleteForPeer else false) }) {
                Text(
                    text = strings.clear,
                    color = androidx.compose.material3.MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.SemiBold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = strings.cancel, color = scheme.textSecondary)
            }
        }
    )
}

/**
 * Диалог удаления чата / выхода из группы (сверху аватарка, затем имя и подтверждение).
 */
@Composable
private fun DeleteChatDialog(
    peerName: String,
    accent: Color,
    avatarResId: Int? = null,
    avatarUri: String? = null,
    isGroup: Boolean = false,
    isGroupOwner: Boolean = false,
    onConfirm: (alsoDeleteForPeer: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val strings = com.anongram.app.features.chats.tools.i18n.ToolsI18n.current
    var alsoDeleteForPeer by remember { mutableStateOf(false) }

    val dialogTitle = when {
        !isGroup -> strings.deleteChatTitle
        isGroupOwner -> strings.deleteGroupTitle
        else -> strings.leaveGroupTitle
    }
    val dialogPrompt = when {
        !isGroup -> strings.deleteChatPrompt(peerName)
        isGroupOwner -> strings.deleteGroupPrompt(peerName)
        else -> strings.leaveGroupPrompt(peerName)
    }
    val confirmLabel = when {
        !isGroup || isGroupOwner -> strings.delete
        else -> strings.leaveGroupConfirm
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(20.dp),
        containerColor = scheme.card,
        title = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth()
            ) {
                PeerAvatar(
                    title = peerName,
                    accent = accent,
                    avatarResId = avatarResId,
                    avatarUri = avatarUri,
                    size = 52.dp
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = dialogTitle,
                    color = scheme.textPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = dialogPrompt,
                    color = scheme.textSecondary,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
                if (!isGroup) {
                    Spacer(modifier = Modifier.height(14.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { alsoDeleteForPeer = !alsoDeleteForPeer }
                            .padding(vertical = 4.dp)
                    ) {
                        Checkbox(
                            checked = alsoDeleteForPeer,
                            onCheckedChange = { alsoDeleteForPeer = it },
                            colors = CheckboxDefaults.colors(
                                checkedColor = scheme.accent,
                                checkmarkColor = scheme.onAccent,
                                uncheckedColor = scheme.textSecondary
                            )
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = strings.alsoDeleteForPeer(peerName),
                            color = scheme.textPrimary,
                            fontSize = 13.sp
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(if (isGroup) isGroupOwner else alsoDeleteForPeer) }) {
                Text(
                    text = confirmLabel,
                    color = androidx.compose.material3.MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.SemiBold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = strings.cancel, color = scheme.textSecondary)
            }
        }
    )
}

@Composable
private fun MenuAction(
    label: String,
    painter: Painter? = null,
    icon: ImageVector? = null,
    tint: Color = LocalAnonGramScheme.current.textPrimary,
    trailing: ImageVector? = null,
    onClick: () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    DropdownMenuItem(
        text = {
            Text(text = label, color = tint, fontSize = 14.sp, fontWeight = FontWeight.Normal)
        },
        leadingIcon = {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (tint == scheme.textPrimary) scheme.textSecondary else tint,
                    modifier = Modifier.size(19.dp)
                )
            } else if (painter != null) {
                Icon(
                    painter = painter,
                    contentDescription = null,
                    tint = if (tint == scheme.textPrimary) scheme.textSecondary else tint,
                    modifier = Modifier.size(19.dp)
                )
            }
        },
        trailingIcon = if (trailing != null) {
            {
                Icon(
                    imageVector = trailing,
                    contentDescription = null,
                    tint = scheme.textSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }
        } else null,
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
    )
}

@Composable
private fun TopPill(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    val scheme = LocalAnonGramScheme.current
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(scheme.islandBg)
            .border(width = 1.dp, color = scheme.islandBorder, shape = RoundedCornerShape(50)),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

@Composable
private fun CompactIconButton(
    icon: ImageVector,
    description: String,
    tint: Color,
    onClick: () -> Unit
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(38.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = tint,
            modifier = Modifier.size(19.dp)
        )
    }
}

@Composable
private fun CompactIconButton(
    painter: Painter,
    description: String,
    tint: Color,
    onClick: () -> Unit
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(38.dp)
    ) {
        Icon(
            painter = painter,
            contentDescription = description,
            tint = tint,
            modifier = Modifier.size(19.dp)
        )
    }
}

@Composable
private fun PeerAvatar(
    title: String,
    accent: Color,
    size: Dp = 34.dp,
    avatarResId: Int? = null,
    avatarUri: String? = null
) {
    val scheme = LocalAnonGramScheme.current
    val monogram = title.split(" ")
        .filter { it.isNotBlank() }
        .take(2)
        .joinToString("") { it.first().uppercase() }
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(accent.copy(alpha = 0.18f)),
        contentAlignment = Alignment.Center
    ) {
        if (!avatarUri.isNullOrBlank()) {
            com.anongram.app.features.profile.avatar.AnonPeerAvatarContent(
                title = title,
                avatarUri = avatarUri,
                avatarResId = avatarResId,
                monogram = monogram,
                monogramFontSize = if (size > 40.dp) 16.sp else 12.sp,
                emojiFontSize = if (size > 40.dp) 22.sp else 17.sp,
                textColor = scheme.textPrimary,
                modifier = Modifier.size(size)
            )
        } else if (avatarResId != null) {
            androidx.compose.foundation.Image(
                painter = painterResource(id = avatarResId),
                contentDescription = title,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.size(size)
            )
        } else {
            Text(
                text = monogram,
                color = scheme.textPrimary,
                fontSize = if (size > 40.dp) 16.sp else 12.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
