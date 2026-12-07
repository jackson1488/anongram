package com.anongram.app.features.settings.privacy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonToastController
import com.anongram.app.features.chats.user_profile.data.BlockedUsersStore
import com.anongram.app.features.contacts.data.InMemoryContactRepository
import com.anongram.app.features.settings.common.ui.SettingsGlassScaffold
import com.anongram.app.features.settings.privacy.i18n.PrivacyStrings

private data class BlacklistDisplayEntry(
    val peerId: String,
    val title: String,
    val subtitle: String
)

/**
 * Экран «Чёрный список» внутри «Конфиденциальности»:
 * - Показывает всех заблокированных пользователей из локальной SQLCipher БД (`BlockedUsersStore`).
 * - Позволяет добавить пользователя из контактов/чатов или разблокировать в один тап.
 * - Каждое изменение автоматически синкается на сервер (`peer_acl_sync`) и между устройствами по E2EE (`blacklist_sync`).
 */
@Composable
internal fun BlockedUsersScreen(
    strings: PrivacyStrings,
    canEditPrivacy: Boolean,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current

    LaunchedEffect(Unit) {
        BlockedUsersStore.ensureInitialized(context)
    }

    val blockedIds by BlockedUsersStore.blockedIds.collectAsState()
    val contacts by InMemoryContactRepository.contactsFlow.collectAsState()
    val chatMetaMap = remember(blockedIds, contacts) {
        runCatching { ChatsDbDao.loadAllChatMeta() }.getOrDefault(emptyMap())
    }

    var showBlockPicker by remember { mutableStateOf(false) }

    val blockedEntries = remember(blockedIds, contacts, chatMetaMap) {
        blockedIds.sorted().map { pid ->
            val contact = contacts.firstOrNull {
                BlockedUsersStore.normalizePeerId(it.publicIdHex) == pid ||
                    BlockedUsersStore.normalizePeerId(it.id) == pid ||
                    BlockedUsersStore.normalizePeerId(it.fingerprint) == pid
            }
            val chat = chatMetaMap["dm_$pid"] ?: chatMetaMap.values.firstOrNull {
                BlockedUsersStore.normalizePeerId(it.chatId) == pid ||
                    BlockedUsersStore.normalizePeerId(it.fingerprint) == pid
            }
            val name = contact?.name?.takeIf { it.isNotBlank() }
                ?: chat?.title?.takeIf { it.isNotBlank() }
                ?: "Anon ${pid.take(6).uppercase()}"
            val sub = contact?.handle?.takeIf { it.isNotBlank() }?.let { "@${it.removePrefix("@")}" }
                ?: "ID: ${pid.take(8)}…${pid.takeLast(6)}"
            BlacklistDisplayEntry(peerId = pid, title = name, subtitle = sub)
        }
    }

    SettingsGlassScaffold(
        title = strings.blockedUsersTitle,
        backContentDescription = strings.back,
        onBack = onBack
    ) {
        if (canEditPrivacy) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(scheme.accent)
                    .clickable { showBlockPicker = true }
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.PersonAdd,
                    contentDescription = null,
                    tint = scheme.onAccent,
                    modifier = Modifier.size(19.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = strings.blockUserAction,
                    color = scheme.onAccent,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Spacer(modifier = Modifier.height(14.dp))
        }

        if (blockedEntries.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(scheme.card)
                    .border(0.8.dp, scheme.cardBorder, RoundedCornerShape(22.dp))
                    .padding(horizontal = 20.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(scheme.surface),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Block,
                        contentDescription = null,
                        tint = scheme.textSecondary,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = strings.blockedUsersEmptyTitle,
                    color = scheme.textPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = strings.blockedUsersEmptySubtitle,
                    color = scheme.textSecondary,
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(scheme.card)
                    .border(0.8.dp, scheme.cardBorder, RoundedCornerShape(22.dp))
            ) {
                blockedEntries.forEachIndexed { index, entry ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(scheme.surface),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = entry.title.take(1).uppercase(),
                                color = scheme.accent,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = entry.title,
                                color = scheme.textPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = entry.subtitle,
                                color = scheme.textSecondary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (canEditPrivacy) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(scheme.surface)
                                    .border(0.8.dp, scheme.divider, RoundedCornerShape(20.dp))
                                    .clickable {
                                        BlockedUsersStore.unblock(context, entry.peerId)
                                        AnonToastController.show(strings.userUnblockedToast)
                                    }
                                    .padding(horizontal = 12.dp, vertical = 7.dp)
                            ) {
                                Text(
                                    text = strings.unblockAction,
                                    color = scheme.accent,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                    if (index < blockedEntries.lastIndex) {
                        HorizontalDivider(
                            color = scheme.divider,
                            thickness = 0.5.dp,
                            modifier = Modifier.padding(start = 68.dp)
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = strings.blockedUsersFooter,
            color = scheme.textSecondary,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            modifier = Modifier.padding(horizontal = 8.dp)
        )
    }

    if (showBlockPicker) {
        BlockUserPickerDialog(
            strings = strings,
            blockedIds = blockedIds,
            onDismiss = { showBlockPicker = false },
            onSelect = { peerId ->
                BlockedUsersStore.block(context, peerId)
                AnonToastController.show(strings.userBlockedToast)
                showBlockPicker = false
            }
        )
    }
}

@Composable
private fun BlockUserPickerDialog(
    strings: PrivacyStrings,
    blockedIds: Set<String>,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val contacts by InMemoryContactRepository.contactsFlow.collectAsState()
    var query by remember { mutableStateOf("") }

    val candidates = remember(contacts, blockedIds) {
        val map = linkedMapOf<String, BlacklistDisplayEntry>()
        contacts.forEach { c ->
            val pid = BlockedUsersStore.normalizePeerId(
                c.publicIdHex.ifBlank { c.fingerprint.ifBlank { c.id } }
            )
            if (pid.length >= 16 && pid != "0" && pid !in blockedIds) {
                map[pid] = BlacklistDisplayEntry(
                    peerId = pid,
                    title = c.name.ifBlank { "Anon ${pid.take(6).uppercase()}" },
                    subtitle = c.handle?.takeIf { it.isNotBlank() }?.let { "@${it.removePrefix("@")}" }
                        ?: "ID: ${pid.take(8)}…${pid.takeLast(6)}"
                )
            }
        }
        runCatching { ChatsDbDao.loadAllChatMeta() }.getOrDefault(emptyMap()).values.forEach { meta ->
            if (meta.chatId == "0" || meta.isDeleted || meta.chatType != "direct") return@forEach
            val pid = BlockedUsersStore.normalizePeerId(
                meta.fingerprint.ifBlank { meta.chatId }
            )
            if (pid.length >= 16 && pid != "0" && pid !in blockedIds && pid !in map) {
                map[pid] = BlacklistDisplayEntry(
                    peerId = pid,
                    title = meta.title.ifBlank { "Anon ${pid.take(6).uppercase()}" },
                    subtitle = "ID: ${pid.take(8)}…${pid.takeLast(6)}"
                )
            }
        }
        map.values.sortedBy { it.title.lowercase() }
    }

    val filtered = remember(candidates, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) candidates
        else candidates.filter {
            it.title.lowercase().contains(q) ||
                it.subtitle.lowercase().contains(q) ||
                it.peerId.contains(q)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = scheme.surface,
        title = {
            Text(
                text = strings.pickUserToBlockTitle,
                color = scheme.textPrimary,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = {
                        Text(
                            text = strings.searchUsersPlaceholder,
                            color = scheme.textMuted,
                            fontSize = 14.sp
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.Search,
                            contentDescription = null,
                            tint = scheme.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    shape = RoundedCornerShape(22.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = scheme.accent,
                        unfocusedBorderColor = scheme.divider,
                        focusedTextColor = scheme.textPrimary,
                        unfocusedTextColor = scheme.textPrimary,
                        cursorColor = scheme.accent
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(10.dp))
                if (filtered.isEmpty()) {
                    Text(
                        text = strings.noUsersToBlockHint,
                        color = scheme.textSecondary,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 300.dp)
                    ) {
                        items(filtered, key = { it.peerId }) { item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable { onSelect(item.peerId) }
                                    .padding(horizontal = 8.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(scheme.card),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = item.title.take(1).uppercase(),
                                        color = scheme.accent,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp
                                    )
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.title,
                                        color = scheme.textPrimary,
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = item.subtitle,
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
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(strings.done, color = scheme.accent, fontWeight = FontWeight.SemiBold)
            }
        }
    )
}
