package com.anongram.app.features.chats.group.settings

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
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramGlassHeaderColumn
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.chats.group.domain.GroupDetailsUi
import com.anongram.app.features.chats.group.domain.GroupType
import com.anongram.app.features.chats.group.i18n.GroupI18n
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import com.anongram.app.features.settings.common.ui.settingsGlassPill
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

/**
 * Экран «Тип группы»: Частная / Публичная + защита контента (запрет копирования).
 */
@Composable
fun GroupTypeScreen(
    group: GroupDetailsUi,
    sourceSession: com.anongram.app.features.chats.common.IChatSession? = null,
    activeSessions: List<com.anongram.app.features.chats.common.IChatSession> = emptyList(),
    onOpenTargetSession: (com.anongram.app.features.chats.common.IChatSession) -> Unit = {},
    onSave: (
        type: GroupType,
        publicHandle: String,
        protectContent: Boolean,
        joinApprovalRequired: Boolean,
        applyToExistingLinks: Boolean
    ) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val strings = GroupI18n.current
    val animState by AnimationsSettingsStore.state.collectAsState()
    val glassBlurEnabled = animState.glassBlurEnabled
    val hazeState = remember { HazeState() }

    var type by remember(group.groupId) { mutableStateOf(group.groupType) }
    var publicHandle by remember(group.groupId) { mutableStateOf(group.publicHandle) }
    var protectContent by remember(group.groupId) { mutableStateOf(group.protectContent) }
    var joinApproval by remember(group.groupId) { mutableStateOf(group.joinApprovalRequired) }
    var applyToExistingLinks by remember(group.groupId) { mutableStateOf(false) }
    var showApplyLinksDialog by remember { mutableStateOf(false) }
    val activeLinksCount = remember(group.inviteLinks) { group.inviteLinks.count { !it.isRevoked } }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val statusBarTop = androidx.compose.foundation.layout.WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    AnonGramScreenSurface(applySystemBarsPadding = false, modifier = modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = statusBarTop + 88.dp, bottom = 44.dp, start = 14.dp, end = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item(key = "type_card") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(scheme.card)
                            .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { type = GroupType.PRIVATE }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = type == GroupType.PRIVATE,
                                onClick = { type = GroupType.PRIVATE },
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = scheme.accent,
                                    unselectedColor = scheme.textSecondary
                                )
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = strings.groupTypePrivate,
                                    color = scheme.textPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = strings.groupTypePrivateDesc,
                                    color = scheme.textSecondary,
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp
                                )
                            }
                        }

                        HorizontalDivider(color = scheme.divider, thickness = 0.5.dp, modifier = Modifier.padding(horizontal = 16.dp))

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { type = GroupType.PUBLIC }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = type == GroupType.PUBLIC,
                                onClick = { type = GroupType.PUBLIC },
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = scheme.accent,
                                    unselectedColor = scheme.textSecondary
                                )
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = strings.groupTypePublic,
                                    color = scheme.textPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = strings.groupTypePublicDesc,
                                    color = scheme.textSecondary,
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp
                                )
                            }
                        }
                    }
                }

                if (type == GroupType.PUBLIC) {
                    item(key = "public_link_card") {
                        val ctx = androidx.compose.ui.platform.LocalContext.current
                        var isAvailable by remember { mutableStateOf<Boolean?>(null) }
                        androidx.compose.runtime.LaunchedEffect(publicHandle) {
                            val clean = publicHandle.trim().lowercase()
                            if (clean.length < 5) {
                                isAvailable = null
                            } else {
                                kotlinx.coroutines.delay(300L)
                                isAvailable = com.anongram.app.features.chats.group.data.GroupRemoteApi
                                    .checkGroupUsername(ctx, clean, group.groupId)
                                    .getOrNull()
                            }
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.card)
                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                                .padding(horizontal = 16.dp, vertical = 14.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = strings.publicLinkLabel,
                                    color = scheme.accent,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = if (strings.back == "Back") "From title" else "Из названия",
                                    color = scheme.accent,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.clickable {
                                        publicHandle = transliterateGroupTitle(group.title)
                                    }
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "api.anongram.kairat.engineer/",
                                    color = scheme.textSecondary,
                                    fontSize = 15.sp
                                )
                                Box(modifier = Modifier.weight(1f)) {
                                    if (publicHandle.isEmpty()) {
                                        Text(
                                            text = strings.publicLinkPlaceholder,
                                            color = scheme.textMuted,
                                            fontSize = 15.sp
                                        )
                                    }
                                    BasicTextField(
                                        value = publicHandle,
                                        onValueChange = { publicHandle = it.lowercase().filter { ch -> ch in 'a'..'z' || ch in '0'..'9' || ch == '_' }.take(32) },
                                        singleLine = true,
                                        textStyle = TextStyle(color = scheme.textPrimary, fontSize = 15.sp),
                                        cursorBrush = SolidColor(scheme.accent),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                if (publicHandle.length >= 5) {
                                    var showPublicQr by remember { mutableStateOf(false) }
                                    Spacer(Modifier.width(8.dp))
                                    Icon(
                                        imageVector = Icons.Outlined.QrCode2,
                                        contentDescription = strings.qrCodeTitle,
                                        tint = scheme.accent,
                                        modifier = Modifier
                                            .size(22.dp)
                                            .clickable { showPublicQr = true }
                                    )
                                    if (showPublicQr) {
                                        com.anongram.app.features.chats.group.invites.GroupQrModal(
                                            group = group.copy(groupType = GroupType.PUBLIC, publicHandle = publicHandle),
                                            sourceSession = sourceSession,
                                            activeSessions = activeSessions,
                                            onOpenTargetSession = onOpenTargetSession,
                                            onDismiss = { showPublicQr = false }
                                        )
                                    }
                                }
                            }
                            if (publicHandle.isNotEmpty()) {
                                Spacer(Modifier.height(6.dp))
                                val statusText = when {
                                    publicHandle.length < 5 -> if (strings.back == "Back") "Minimum 5 characters" else "Минимум 5 символов"
                                    isAvailable == true -> if (strings.back == "Back") "Link is available ✓" else "Ссылка свободна ✓"
                                    isAvailable == false -> if (strings.back == "Back") "Link is already taken ✕" else "Ссылка уже занята ✕"
                                    else -> if (strings.back == "Back") "Checking..." else "Проверка на сервере..."
                                }
                                val statusColor = when {
                                    isAvailable == true -> androidx.compose.ui.graphics.Color(0xFF4CAF50)
                                    publicHandle.length < 5 || isAvailable == false -> androidx.compose.material3.MaterialTheme.colorScheme.error
                                    else -> scheme.textSecondary
                                }
                                Text(text = statusText, color = statusColor, fontSize = 12.sp)
                            }
                        }
                    }
                } else {
                    val primaryUrl = group.primaryInviteLink?.url
                    if (!primaryUrl.isNullOrBlank()) {
                        item(key = "private_invite_card") {
                            val ctx = androidx.compose.ui.platform.LocalContext.current
                            var showQrSheet by remember { mutableStateOf(false) }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(scheme.card)
                                    .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Text(
                                    text = strings.inviteLinkCardTitle,
                                    color = scheme.accent,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(scheme.surface)
                                        .padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = primaryUrl,
                                        color = scheme.textPrimary,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Box(
                                        modifier = Modifier
                                            .size(32.dp)
                                            .clip(CircleShape)
                                            .clickable { showQrSheet = true },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.QrCode2,
                                            contentDescription = strings.getQrCode,
                                            tint = scheme.accent,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(20.dp))
                                            .background(scheme.accent)
                                            .clickable {
                                                val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                                val shareable = com.anongram.app.features.chats.group.crypto.GroupTrustedInvite.forSharing(ctx, group, primaryUrl)
                                                cm?.setPrimaryClip(android.content.ClipData.newPlainText("invite", shareable))
                                                android.widget.Toast.makeText(ctx, strings.copiedToast, android.widget.Toast.LENGTH_SHORT).show()
                                            }
                                            .padding(vertical = 11.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(strings.copy, color = scheme.onAccent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(20.dp))
                                            .background(scheme.accent)
                                            .clickable {
                                                val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                                    setType("text/plain")
                                                    val shareable = com.anongram.app.features.chats.group.crypto.GroupTrustedInvite.forSharing(ctx, group, primaryUrl)
                                                    putExtra(android.content.Intent.EXTRA_TEXT, shareable)
                                                }
                                                runCatching { ctx.startActivity(android.content.Intent.createChooser(intent, strings.share)) }
                                            }
                                            .padding(vertical = 11.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(strings.share, color = scheme.onAccent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                                if (showQrSheet) {
                                    com.anongram.app.features.chats.group.invites.GroupQrModal(
                                        group = group,
                                        sourceSession = sourceSession,
                                        activeSessions = activeSessions,
                                        onOpenTargetSession = onOpenTargetSession,
                                        onDismiss = { showQrSheet = false }
                                    )
                                }
                            }
                        }
                    }
                }

                item(key = "join_approval_card") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.card)
                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                                .clickable {
                                    val next = !joinApproval
                                    joinApproval = next
                                    if (next && activeLinksCount > 0) showApplyLinksDialog = true
                                }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = strings.joinRequestsToggle,
                                color = scheme.textPrimary,
                                fontSize = 15.sp,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = joinApproval,
                                onCheckedChange = { next ->
                                    joinApproval = next
                                    if (next && activeLinksCount > 0) showApplyLinksDialog = true
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = scheme.onAccent,
                                    checkedTrackColor = scheme.accent,
                                    uncheckedThumbColor = scheme.textSecondary,
                                    uncheckedTrackColor = scheme.surface
                                )
                            )
                        }
                        Text(
                            text = strings.joinRequestsFooter,
                            color = scheme.textSecondary,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            modifier = Modifier.padding(horizontal = 10.dp)
                        )
                    }
                }

                item(key = "protect_content_card") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.card)
                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                                .clickable { protectContent = !protectContent }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = strings.protectContent,
                                color = scheme.textPrimary,
                                fontSize = 15.sp,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = protectContent,
                                onCheckedChange = { protectContent = it },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = scheme.onAccent,
                                    checkedTrackColor = scheme.accent,
                                    uncheckedThumbColor = scheme.textSecondary,
                                    uncheckedTrackColor = scheme.surface
                                )
                            )
                        }
                        Text(
                            text = strings.protectContentFooter,
                            color = scheme.textSecondary,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            modifier = Modifier.padding(horizontal = 10.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .safeStatusBarPadding()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(scheme.card)
                        .border(0.6.dp, scheme.cardBorder, CircleShape)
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
                Text(
                    text = strings.groupType,
                    color = scheme.textPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 12.dp)
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(22.dp))
                        .background(scheme.accent)
                        .clickable {
                            onSave(type, publicHandle.trim(), protectContent, joinApproval, applyToExistingLinks)
                            onBack()
                        }
                        .padding(horizontal = 18.dp, vertical = 9.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = strings.save,
                        color = scheme.onAccent,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }

    if (showApplyLinksDialog) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showApplyLinksDialog = false },
            containerColor = scheme.card,
            shape = RoundedCornerShape(22.dp),
            title = {
                Text(
                    text = strings.applyToExistingLinksTitle,
                    color = scheme.textPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = String.format(strings.applyToExistingLinksMsg, activeLinksCount),
                    color = scheme.textSecondary,
                    fontSize = 14.sp
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        applyToExistingLinks = true
                        showApplyLinksDialog = false
                    }
                ) {
                    Text(strings.applyBtn, color = scheme.accent, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        applyToExistingLinks = false
                        showApplyLinksDialog = false
                    }
                ) {
                    Text(strings.doNotApplyBtn, color = scheme.textSecondary)
                }
            }
        )
    }
}

private fun transliterateGroupTitle(title: String): String {
    val map = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ё' to "e",
        'ж' to "zh", 'з' to "z", 'и' to "i", 'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m",
        'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u",
        'ф' to "f", 'х' to "h", 'ц' to "ts", 'ч' to "ch", 'ш' to "sh", 'щ' to "sch",
        'ъ' to "", 'ы' to "y", 'ь' to "", 'э' to "e", 'ю' to "yu", 'я' to "ya", ' ' to "_"
    )
    val sb = StringBuilder()
    for (ch in title.trim().lowercase()) {
        val mapped = map[ch]
        when {
            mapped != null -> sb.append(mapped)
            ch in 'a'..'z' || ch in '0'..'9' || ch == '_' -> sb.append(ch)
        }
    }
    var res = sb.toString().replace(Regex("_+"), "_").trim('_')
    while (res.length in 1..4) res += "_grp"
    return res.take(32)
}
