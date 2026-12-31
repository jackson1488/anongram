package com.anongram.app.features.chats.group.members

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramGlassHeaderColumn
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.chats.direct.PeerPresenceStore
import com.anongram.app.features.chats.group.domain.GroupDetailsUi
import com.anongram.app.features.chats.group.domain.GroupMemberRole
import com.anongram.app.features.chats.group.domain.GroupMemberUi
import com.anongram.app.features.chats.group.i18n.GroupI18n
import com.anongram.app.features.contacts.common.Contact
import com.anongram.app.features.profile.avatar.ProfileAvatar
import com.anongram.app.features.profile.avatar.ProfileAvatarStore
import com.anongram.app.features.profile.avatar.ProfileAvatarView
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import com.anongram.app.features.settings.common.ui.settingsGlassPill
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

/**
 * Экран «Добавить участников»:
 * - Стеклянная шапка с динамической высотой (без наложения на список);
 * - Мультивыбор контактов с галочкой поверх аватара (без кнопки `+`);
 * - Проверка настройки приватности «Кто может приглашать меня» с шторкой «Пригласить по ссылке».
 */
@Composable
fun GroupAddMembersScreen(
    group: GroupDetailsUi,
    contacts: List<Contact>,
    onAddMember: suspend (GroupMemberUi) -> Result<Unit>,
    onOpenInviteLinks: (() -> Unit)?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var adding by remember { mutableStateOf(false) }
    val scheme = LocalAnonGramScheme.current
    val strings = GroupI18n.current
    val density = LocalDensity.current
    val animState by AnimationsSettingsStore.state.collectAsState()
    val glassBlurEnabled = animState.glassBlurEnabled
    val hazeState = remember { HazeState() }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val headerScrollFraction by remember {
        androidx.compose.runtime.derivedStateOf {
            if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 8) 1f else 0f
        }
    }
    var query by remember { mutableStateOf("") }
    var headerHeightPx by remember { mutableIntStateOf(0) }
    var selectedIds by remember(group.groupId) { mutableStateOf(setOf<String>()) }
    var restrictedToInvite by remember { mutableStateOf<List<Contact>>(emptyList()) }
    val peerStates by PeerPresenceStore.peerStates.collectAsState()

    val memberIds = remember(group.members) {
        group.members.map { it.id.trim().lowercase().removePrefix("dm_") }.toSet()
    }
    val filteredContacts = remember(contacts, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) contacts
        else contacts.filter {
            it.name.lowercase().contains(q) || (it.handle?.lowercase()?.contains(q) == true)
        }
    }
    val inGroup = remember(filteredContacts, memberIds) {
        filteredContacts.filter {
            it.publicIdHex.ifBlank { it.id }.trim().lowercase().removePrefix("dm_") in memberIds
        }
    }
    val notInGroup = remember(filteredContacts, memberIds) {
        filteredContacts.filter {
            it.publicIdHex.ifBlank { it.id }.trim().lowercase().removePrefix("dm_") !in memberIds
        }
    }

    val topPaddingDp = with(density) { headerHeightPx.toDp() }.coerceAtLeast(136.dp) + 12.dp
    val rosterRevision by com.anongram.app.features.chats.group.crypto.GroupRosterTrust.revision.collectAsState()
    val inviteUrl = remember(group, rosterRevision) {
        group.primaryInviteLink?.url?.let {
            com.anongram.app.features.chats.group.crypto.GroupTrustedInvite.forSharing(context, group, it)
        } ?: group.publicHandle.takeIf { it.isNotBlank() }?.let { "https://api.anongram.kairat.engineer/$it" }
            ?: ""
    }

    AnonGramScreenSurface(applySystemBarsPadding = false, modifier = modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(hazeState),
                contentPadding = PaddingValues(
                    top = topPaddingDp,
                    bottom = if (selectedIds.isNotEmpty()) 96.dp else 36.dp,
                    start = 14.dp,
                    end = 14.dp
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (onOpenInviteLinks != null) {
                    item(key = "actions_card") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.card)
                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                                .clickable(onClick = onOpenInviteLinks)
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(scheme.accent.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Link,
                                    contentDescription = strings.inviteViaLink,
                                    tint = scheme.accent,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Spacer(Modifier.width(14.dp))
                            Text(
                                text = strings.inviteViaLink,
                                color = scheme.textPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                if (notInGroup.isNotEmpty()) {
                    item(key = "other_contacts_card") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.card)
                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                        ) {
                            Text(
                                text = strings.otherContacts,
                                color = scheme.accent,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 6.dp)
                            )
                            notInGroup.forEachIndexed { idx, contact ->
                                val isSelected = contact.id in selectedIds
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
                                        .clickable {
                                            selectedIds = if (isSelected) selectedIds - contact.id else selectedIds + contact.id
                                        }
                                        .padding(horizontal = 16.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(modifier = Modifier.size(44.dp)) {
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
                                                    fontSize = 17.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                        }
                                        if (isSelected) {
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.BottomEnd)
                                                    .size(18.dp)
                                                    .clip(CircleShape)
                                                    .background(Color(0xFF34C759))
                                                    .border(1.5.dp, scheme.card, CircleShape),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Check,
                                                    contentDescription = null,
                                                    tint = Color.White,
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
                                            fontWeight = FontWeight.Medium,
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
                                if (idx < notInGroup.lastIndex) {
                                    HorizontalDivider(
                                        color = scheme.divider,
                                        thickness = 0.5.dp,
                                        modifier = Modifier.padding(start = 72.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                if (inGroup.isNotEmpty()) {
                    item(key = "in_group_card") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.card)
                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                        ) {
                            Text(
                                text = strings.contactsInGroup,
                                color = scheme.accent,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 6.dp)
                            )
                            inGroup.forEachIndexed { idx, contact ->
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
                                        .padding(horizontal = 16.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(44.dp)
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
                                                fontSize = 17.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = contact.name,
                                            color = scheme.textPrimary,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = if (contact.isOnline) strings.online else strings.lastSeenRecently,
                                            color = if (contact.isOnline) scheme.accent else scheme.textSecondary,
                                            fontSize = 12.sp
                                        )
                                    }
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = scheme.accent,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                if (idx < inGroup.lastIndex) {
                                    HorizontalDivider(
                                        color = scheme.divider,
                                        thickness = 0.5.dp,
                                        modifier = Modifier.padding(start = 72.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Нижняя кнопка подтверждения выбора
            AnimatedVisibility(
                visible = selectedIds.isNotEmpty(),
                enter = fadeIn() + slideInVertically { it / 2 },
                exit = fadeOut() + slideOutVertically { it / 2 },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .safeNavigationBarPadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                Button(
                    onClick = {
                        if (!adding) scope.launch {
                            adding = true
                            try {
                                val chosen = notInGroup.filter { it.id in selectedIds }
                                val (restrictedContacts, allowed) = chosen.partition {
                                    isContactInviteRestricted(it, checkContactsOnServer = true)
                                }
                                val restricted = restrictedContacts.toMutableList()
                                val failed = mutableListOf<Contact>()
                                val added = mutableListOf<Contact>()
                                allowed.forEach { contact ->
                                    val result = onAddMember(GroupMemberUi(
                                        id = contact.publicIdHex.ifBlank { contact.id },
                                        name = contact.name, handle = contact.handle,
                                        avatarUri = contact.avatarUri, isOnline = contact.isOnline,
                                        role = GroupMemberRole.MEMBER
                                    ))
                                    if (result.isSuccess) added.add(contact)
                                    else if (result.exceptionOrNull()?.message.orEmpty().contains("group_invite_restricted")) restricted.add(contact)
                                    else failed.add(contact)
                                }
                                if (added.isNotEmpty()) Toast.makeText(context,
                                    "${added.joinToString { it.name }} — ${strings.addedToGroupToast}", Toast.LENGTH_SHORT).show()
                                if (failed.isNotEmpty()) Toast.makeText(context,
                                    strings.addMembersFailed, Toast.LENGTH_LONG).show()
                                selectedIds = failed.map { it.id }.toSet()
                                if (restricted.isNotEmpty()) restrictedToInvite = restricted
                                else if (failed.isEmpty()) onBack()
                            } finally { adding = false }
                        }
                    },
                    enabled = !adding,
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
                        text = String.format(strings.addSelectedMembersBtn, selectedIds.size),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            // Верхний стеклянный хедер: ← + «Добавить участников» + капсульный поиск ниже
            AnonGramGlassHeaderColumn(
                hazeState = hazeState,
                glassBlurEnabled = glassBlurEnabled,
                scrollFraction = headerScrollFraction,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .onSizeChanged { headerHeightPx = it.height }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .safeStatusBarPadding()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .settingsGlassPill(hazeState, CircleShape, glassBlurEnabled)
                            .clickable(onClick = onBack),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = strings.back,
                            tint = scheme.textPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = strings.addMembers,
                        color = scheme.textPrimary,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, bottom = 10.dp)
                        .height(42.dp)
                        .clip(RoundedCornerShape(21.dp))
                        .background(scheme.surface.copy(alpha = 0.85f))
                        .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(21.dp))
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = scheme.textMuted,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Box(modifier = Modifier.weight(1f)) {
                        if (query.isEmpty()) {
                            Text(
                                text = strings.search,
                                color = scheme.textMuted,
                                fontSize = 14.sp
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = TextStyle(color = scheme.textPrimary, fontSize = 14.sp),
                            cursorBrush = SolidColor(scheme.accent),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (query.isNotEmpty()) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = null,
                            tint = scheme.textMuted,
                            modifier = Modifier
                                .size(18.dp)
                                .clickable { query = "" }
                        )
                    }
                }
            }
        }
    }

    if (restrictedToInvite.isNotEmpty()) {
        GroupInviteRestrictedSheet(
            restrictedContacts = restrictedToInvite,
            inviteUrl = inviteUrl,
            onDismiss = {
                restrictedToInvite = emptyList()
                onBack()
            }
        )
    }
}
