package com.anongram.app.features.navigation.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.GroupAdd
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.PersonAdd
import com.anongram.app.core.ui.icons.FluentIcons
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.features.auth.data.StoredAccountSummary
import com.anongram.app.features.chats.mainmenu.i18n.ChatsMenuI18n
import com.anongram.app.features.contacts.common.Contact
import com.anongram.app.features.profile.avatar.ProfileAvatar
import com.anongram.app.features.profile.avatar.ProfileAvatarView
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect

enum class IslandLongPressMenu {
    NONE,
    PROFILE,
    CHATS,
    CONTACTS
}

/**
 * Telegram-style всплывающее меню по долгому зажатию вкладок нижнего острова
 * или кнопки контактов поверх матового блюра по текущей теме.
 */
@Composable
fun IslandLongPressOverlay(
    activeMenu: IslandLongPressMenu,
    hazeState: HazeState,
    accounts: List<StoredAccountSummary>,
    activeAccountId: String?,
    currentProfileAvatar: ProfileAvatar,
    archivedCount: Int,
    contacts: List<Contact>,
    onDismiss: () -> Unit,
    onAddAccount: () -> Unit,
    onSelectAccount: (String) -> Unit,
    onOpenArchive: () -> Unit,
    onOpenSaved: () -> Unit = {},
    onAddContact: () -> Unit,
    onCreateGroup: () -> Unit = {},
    onOpenContact: (Contact) -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val strings = ChatsMenuI18n.current
    val isVisible = activeMenu != IslandLongPressMenu.NONE

    BackHandler(enabled = isVisible) {
        onDismiss()
    }

    AnimatedVisibility(
        visible = isVisible,
        enter = fadeIn(tween(180)),
        exit = fadeOut(tween(150)),
        modifier = modifier.fillMaxSize()
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .hazeEffect(
                    state = hazeState,
                    style = HazeStyle(
                        backgroundColor = scheme.background.copy(alpha = 0.42f),
                        tint = HazeTint(
                            color = scheme.background.copy(alpha = if (scheme.isDark) 0.56f else 0.46f)
                        ),
                        blurRadius = 26.dp,
                        noiseFactor = 0.03f
                    )
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                )
        ) {
            val cardAlignment = when (activeMenu) {
                IslandLongPressMenu.CHATS -> Alignment.BottomStart
                IslandLongPressMenu.PROFILE,
                IslandLongPressMenu.CONTACTS,
                IslandLongPressMenu.NONE -> Alignment.BottomEnd
            }
            val bottomPadding = when (activeMenu) {
                IslandLongPressMenu.CONTACTS -> 182.dp
                else -> 92.dp
            }
            val origin = when (activeMenu) {
                IslandLongPressMenu.CHATS -> TransformOrigin(0.15f, 1f)
                else -> TransformOrigin(0.85f, 1f)
            }

            AnimatedVisibility(
                visible = isVisible,
                enter = scaleIn(initialScale = 0.86f, transformOrigin = origin, animationSpec = tween(180)) + fadeIn(tween(150)),
                exit = scaleOut(targetScale = 0.88f, transformOrigin = origin, animationSpec = tween(130)) + fadeOut(tween(120)),
                modifier = Modifier
                    .align(cardAlignment)
                    .safeNavigationBarPadding()
                    .padding(
                        start = if (activeMenu == IslandLongPressMenu.CHATS) 16.dp else 0.dp,
                        end = if (activeMenu != IslandLongPressMenu.CHATS) 16.dp else 0.dp,
                        bottom = bottomPadding
                    )
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(min = 210.dp, max = 276.dp)
                        .shadow(
                            elevation = 20.dp,
                            shape = RoundedCornerShape(20.dp)
                        )
                        .clip(RoundedCornerShape(20.dp))
                        .background(scheme.card)
                        .border(0.8.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {}
                        )
                ) {
                    when (activeMenu) {
                        IslandLongPressMenu.PROFILE -> {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onDismiss()
                                        onAddAccount()
                                    }
                                    .padding(horizontal = 16.dp, vertical = 13.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.AddCircleOutline,
                                    contentDescription = strings.addAccount,
                                    tint = scheme.textPrimary,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(modifier = Modifier.width(14.dp))
                                Text(
                                    text = strings.addAccount,
                                    color = scheme.textPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            if (accounts.isNotEmpty()) {
                                HorizontalDivider(color = scheme.divider, thickness = 0.6.dp)
                                accounts.forEach { acc ->
                                    val isCurrent = acc.id == activeAccountId
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                onDismiss()
                                                onSelectAccount(acc.id)
                                            }
                                            .padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(36.dp)
                                                .clip(CircleShape)
                                                .background(scheme.accentSoft)
                                                .then(
                                                    if (isCurrent) Modifier.border(2.dp, scheme.accent, CircleShape)
                                                    else Modifier
                                                ),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            val resolvedAvatar = if (isCurrent && currentProfileAvatar !is ProfileAvatar.None) {
                                                currentProfileAvatar
                                            } else {
                                                acc.avatarSpec?.takeIf { it.isNotBlank() }?.let {
                                                    com.anongram.app.features.profile.avatar.ProfileAvatarStore.parseContactAvatarSpec(it)
                                                } ?: ProfileAvatar.None
                                            }
                                            if (resolvedAvatar !is ProfileAvatar.None) {
                                                ProfileAvatarView(
                                                    avatar = resolvedAvatar,
                                                    displayName = acc.displayName,
                                                    monogramFontSize = 13.sp,
                                                    emojiFontSize = 16.sp,
                                                    playVideo = false,
                                                    modifier = Modifier.fillMaxSize()
                                                )
                                            } else {
                                                Text(
                                                    text = acc.displayName.take(1).uppercase(),
                                                    color = scheme.accent,
                                                    fontSize = 14.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            val primaryName = acc.displayName
                                                .takeIf { it.isNotBlank() && !it.equals("Anon", true) }
                                                ?: acc.handle?.removePrefix("@")?.takeIf { it.isNotBlank() }
                                                ?: acc.nickname.takeIf { it.isNotBlank() }
                                                ?: "Anon"
                                            Text(
                                                text = primaryName,
                                                color = scheme.textPrimary,
                                                fontSize = 15.sp,
                                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            val subLabel = acc.handle?.takeIf { it.isNotBlank() }
                                                ?: acc.id.take(12).let { if (acc.id.length > 12) "$it…" else it }
                                            if (subLabel.isNotBlank()) {
                                                Text(
                                                    text = subLabel,
                                                    color = scheme.textSecondary,
                                                    fontSize = 12.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        IslandLongPressMenu.CHATS -> {
                            Row(Modifier.fillMaxWidth().clickable { onDismiss(); onOpenSaved() }.padding(horizontal=16.dp,vertical=14.dp),
                                verticalAlignment=Alignment.CenterVertically) {
                                com.anongram.app.features.chats.saved.ui.SavedAvatar(modifier=Modifier.size(26.dp))
                                Spacer(Modifier.width(14.dp))
                                Text(com.anongram.app.features.chats.saved.i18n.SavedI18n.current.title,
                                    color=scheme.textPrimary,fontSize=15.sp,fontWeight=FontWeight.Medium)
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onDismiss()
                                        onOpenArchive()
                                    }
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Outlined.Inventory2,
                                        contentDescription = strings.archiveTitle,
                                        tint = scheme.accent,
                                        modifier = Modifier.size(22.dp)
                                    )
                                    Spacer(modifier = Modifier.width(14.dp))
                                    Text(
                                        text = strings.archiveTitle,
                                        color = scheme.textPrimary,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                                if (archivedCount > 0) {
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(scheme.accentSoft)
                                            .padding(horizontal = 8.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = archivedCount.toString(),
                                            color = scheme.accent,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }
                        }

                        IslandLongPressMenu.CONTACTS -> {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onDismiss()
                                        onAddContact()
                                    }
                                    .padding(horizontal = 16.dp, vertical = 13.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.PersonAdd,
                                    contentDescription = strings.addContact,
                                    tint = scheme.accent,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(modifier = Modifier.width(14.dp))
                                Text(
                                    text = strings.addContact,
                                    color = scheme.textPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }

                            HorizontalDivider(color = scheme.divider, thickness = 0.6.dp)
                            val groupStrings = com.anongram.app.features.chats.group.i18n.GroupI18n.current
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onDismiss()
                                        onCreateGroup()
                                    }
                                    .padding(horizontal = 16.dp, vertical = 13.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.GroupAdd,
                                    contentDescription = groupStrings.createGroupTitle,
                                    tint = scheme.accent,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(modifier = Modifier.width(14.dp))
                                Text(
                                    text = groupStrings.createGroupTitle,
                                    color = scheme.textPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }

                            val quickContacts = contacts.take(4)
                            if (quickContacts.isNotEmpty()) {
                                HorizontalDivider(color = scheme.divider, thickness = 0.6.dp)
                                quickContacts.forEach { contact ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                onDismiss()
                                                onOpenContact(contact)
                                            }
                                            .padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(32.dp)
                                                .clip(CircleShape)
                                                .background(scheme.accentSoft),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (contact.avatarResId != null) {
                                                Image(
                                                    painter = painterResource(id = contact.avatarResId),
                                                    contentDescription = contact.name,
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier.fillMaxSize()
                                                )
                                            } else {
                                                Text(
                                                    text = contact.name.take(1).uppercase(),
                                                    color = scheme.accent,
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Text(
                                            text = contact.name,
                                            color = scheme.textPrimary,
                                            fontSize = 14.5.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }

                        IslandLongPressMenu.NONE -> Unit
                    }
                }
            }

            // Подсвеченная копия зажатой вкладки/кнопки поверх блюра (остальной остров заблюрен)
            when (activeMenu) {
                IslandLongPressMenu.PROFILE -> {
                    val activeAcc = accounts.firstOrNull { it.id == activeAccountId }
                    val displayName = activeAcc?.displayName ?: "Anon"
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .safeNavigationBarPadding()
                            .padding(end = 22.dp, bottom = 18.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .background(scheme.card)
                            .border(1.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .size(27.dp)
                                .clip(CircleShape)
                                .border(1.5.dp, scheme.accent, CircleShape)
                                .background(scheme.accentSoft),
                            contentAlignment = Alignment.Center
                        ) {
                            if (currentProfileAvatar !is ProfileAvatar.None) {
                                ProfileAvatarView(
                                    avatar = currentProfileAvatar,
                                    displayName = displayName,
                                    monogramFontSize = 11.sp,
                                    emojiFontSize = 14.sp,
                                    playVideo = false,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Text(
                                    text = displayName.take(1).uppercase(),
                                    color = scheme.accent,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        Spacer(modifier = Modifier.size(2.dp))
                        Text(
                            text = "Профиль",
                            color = scheme.accent,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                IslandLongPressMenu.CHATS -> {
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .safeNavigationBarPadding()
                            .padding(start = 22.dp, bottom = 18.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .background(scheme.card)
                            .border(1.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = FluentIcons.ChatMultiple,
                            contentDescription = null,
                            tint = scheme.accent,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.size(3.dp))
                        Text(
                            text = "Чаты",
                            color = scheme.accent,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                IslandLongPressMenu.CONTACTS -> {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 20.dp, bottom = 116.dp)
                            .size(56.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(scheme.card)
                            .border(1.5.dp, scheme.accent, RoundedCornerShape(18.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Edit,
                            contentDescription = null,
                            tint = scheme.textPrimary,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }

                IslandLongPressMenu.NONE -> Unit
            }
        }
    }
}
