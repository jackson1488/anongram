package com.anongram.app.features.settings.devices.remote.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PersonRemove
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.DevicesOther
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.auth.data.transfer.DeviceLinkCoordinator
import com.anongram.app.features.qr.ui.platformIcon
import com.anongram.app.features.settings.common.ui.SettingsGlassScaffold
import com.anongram.app.features.settings.devices.remote.domain.DeviceRemotePolicy
import com.anongram.app.features.settings.devices.remote.i18n.RemoteControlI18n
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * Полноэкранный модуль удалённого управления правами конкретного связанного устройства
 * (`features/settings/devices/remote/`).
 *
 * Открывается с плавным переходом [com.anongram.app.core.navigation.AnonGramSubScreenTransitionHost]
 * по нажатию на «Управление устройством →» в карточке устройства.
 */
@Composable
fun DeviceRemoteControlScreen(
    device: DeviceLinkCoordinator.RemoteDeviceItem,
    policy: DeviceRemotePolicy,
    canEdit: Boolean,
    hasPendingOfflineSync: Boolean,
    onPolicyChange: (DeviceRemotePolicy) -> Unit,
    onBack: () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val strings = RemoteControlI18n.current
    val lang by LanguageSettingsStore.language.collectAsState()
    var showTimerSheet by remember { mutableStateOf(false) }
    var nowSec by remember { mutableLongStateOf(System.currentTimeMillis() / 1000L) }
    LaunchedEffect(policy.sessionExpiresAtSec) {
        while (policy.sessionExpiresAtSec > 0L) {
            nowSec = System.currentTimeMillis() / 1000L
            kotlinx.coroutines.delay(1_000L)
        }
    }
    val remainingTimerSec = if (policy.sessionExpiresAtSec > nowSec) {
        (policy.sessionExpiresAtSec - nowSec).coerceAtLeast(0L)
    } else 0L

    val switchColors = SwitchDefaults.colors(
        checkedThumbColor = scheme.onAccent,
        checkedTrackColor = scheme.accent,
        uncheckedThumbColor = scheme.textSecondary,
        uncheckedTrackColor = scheme.surface
    )

    Box(modifier = Modifier.fillMaxSize()) {
    SettingsGlassScaffold(
        title = strings.screenTitle,
        backContentDescription = strings.back,
        onBack = onBack
    ) {
        // Шапка выбранного устройства
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(scheme.card)
                .border(1.dp, scheme.cardBorder, RoundedCornerShape(22.dp))
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(scheme.accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = platformIcon(device.platform),
                    contentDescription = null,
                    tint = scheme.accent,
                    modifier = Modifier.size(23.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = device.deviceName,
                    color = scheme.textPrimary,
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = device.appVersion.ifBlank {
                        "AnonGram ${device.platform.replaceFirstChar { it.uppercase() }}"
                    },
                    color = scheme.textMuted,
                    fontSize = 12.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (hasPendingOfflineSync) {
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(scheme.accent.copy(alpha = 0.14f))
                    .border(1.dp, scheme.accent.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.CloudOff,
                    contentDescription = null,
                    tint = scheme.accent,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = strings.offlineQueuedBanner,
                    color = scheme.textPrimary,
                    fontSize = 12.5.sp,
                    lineHeight = 16.sp
                )
            }
        }

        if (!canEdit) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = strings.masterOnlyNotice,
                color = scheme.textMuted,
                fontSize = 12.5.sp,
                modifier = Modifier.padding(horizontal = 8.dp)
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        // 1. Основные права
        PolicySectionCard(title = strings.sectionBase) {
            PolicySwitchRow(
                icon = Icons.Rounded.DevicesOther,
                title = strings.permCanManageDevicesTitle,
                subtitle = strings.permCanManageDevicesDesc,
                checked = policy.canManageDevices,
                enabled = canEdit,
                switchColors = switchColors,
                onCheckedChange = { onPolicyChange(policy.copy(canManageDevices = it)) }
            )
            HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)
            PolicySwitchRow(
                icon = Icons.Rounded.Call,
                title = strings.permAcceptCallsTitle,
                subtitle = strings.permAcceptCallsDesc,
                checked = policy.acceptCalls,
                enabled = canEdit,
                switchColors = switchColors,
                onCheckedChange = { onPolicyChange(policy.copy(acceptCalls = it)) }
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        // 2. Чаты и сообщения
        PolicySectionCard(title = strings.sectionChats) {
            PolicySwitchRow(
                icon = Icons.AutoMirrored.Rounded.Send,
                title = strings.permCanSendTitle,
                subtitle = strings.permCanSendDesc,
                checked = policy.canSend,
                enabled = canEdit,
                switchColors = switchColors,
                onCheckedChange = { onPolicyChange(policy.copy(canSend = it)) }
            )
            HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)
            PolicySwitchRow(
                icon = Icons.Outlined.DeleteOutline,
                title = strings.permCanDeleteMessagesTitle,
                subtitle = strings.permCanDeleteMessagesDesc,
                checked = policy.canDeleteMessages,
                enabled = canEdit,
                switchColors = switchColors,
                onCheckedChange = { onPolicyChange(policy.copy(canDeleteMessages = it)) }
            )
            HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)
            PolicySwitchRow(
                icon = Icons.Outlined.CleaningServices,
                title = strings.permCanClearHistoryTitle,
                subtitle = strings.permCanClearHistoryDesc,
                checked = policy.canClearHistory,
                enabled = canEdit,
                switchColors = switchColors,
                onCheckedChange = { onPolicyChange(policy.copy(canClearHistory = it)) }
            )
            HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)
            PolicySwitchRow(
                icon = Icons.AutoMirrored.Outlined.Reply,
                title = strings.permCanForwardMessagesTitle,
                subtitle = strings.permCanForwardMessagesDesc,
                checked = policy.canForwardMessages,
                enabled = canEdit,
                switchColors = switchColors,
                onCheckedChange = { onPolicyChange(policy.copy(canForwardMessages = it)) }
            )
            HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)
            PolicySwitchRow(
                icon = Icons.Outlined.Edit,
                title = strings.permCanSyncDraftsTitle,
                subtitle = strings.permCanSyncDraftsDesc,
                checked = policy.canSyncDrafts,
                enabled = canEdit,
                switchColors = switchColors,
                onCheckedChange = { onPolicyChange(policy.copy(canSyncDrafts = it)) }
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        // 3. Контакты
        PolicySectionCard(title = strings.sectionContacts) {
            PolicySwitchRow(
                icon = Icons.Outlined.Edit,
                title = strings.permCanEditContactsTitle,
                subtitle = strings.permCanEditContactsDesc,
                checked = policy.canEditContacts,
                enabled = canEdit,
                switchColors = switchColors,
                onCheckedChange = { onPolicyChange(policy.copy(canEditContacts = it)) }
            )
            HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)
            PolicySwitchRow(
                icon = Icons.Outlined.PersonRemove,
                title = strings.permCanDeleteContactsTitle,
                subtitle = strings.permCanDeleteContactsDesc,
                checked = policy.canDeleteContacts,
                enabled = canEdit,
                switchColors = switchColors,
                onCheckedChange = { onPolicyChange(policy.copy(canDeleteContacts = it)) }
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        // 4. Профиль и конфиденциальность
        PolicySectionCard(title = strings.sectionProfileAndPrivacy) {
            PolicySwitchRow(
                icon = Icons.Outlined.Lock,
                title = strings.permCanEditPrivacyTitle,
                subtitle = strings.permCanEditPrivacyDesc,
                checked = policy.canEditPrivacy,
                enabled = canEdit,
                switchColors = switchColors,
                onCheckedChange = { onPolicyChange(policy.copy(canEditPrivacy = it)) }
            )
            HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)
            PolicySwitchRow(
                icon = Icons.Outlined.Edit,
                title = strings.permCanEditProfileTitle,
                subtitle = strings.permCanEditProfileDesc,
                checked = policy.canEditProfile,
                enabled = canEdit,
                switchColors = switchColors,
                onCheckedChange = { onPolicyChange(policy.copy(canEditProfile = it)) }
            )
            HorizontalDivider(color = scheme.divider, thickness = 0.5.dp)
            PolicySwitchRow(
                icon = Icons.Outlined.AccountCircle,
                title = strings.permCanEditAvatarsTitle,
                subtitle = strings.permCanEditAvatarsDesc,
                checked = policy.canEditAvatars,
                enabled = canEdit,
                switchColors = switchColors,
                onCheckedChange = { onPolicyChange(policy.copy(canEditAvatars = it)) }
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        // 5. Самый нижний блок: Индивидуальный кастомный таймер отключения этого устройства (до 60 дней)
        PolicySectionCard(title = strings.sectionDisconnectTimer) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(scheme.accent.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Timer,
                        contentDescription = null,
                        tint = scheme.accent,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    if (remainingTimerSec > 0L) {
                        Text(
                            text = "${strings.timerRemainingPrefix}${formatCountdownShort(remainingTimerSec, lang)}",
                            color = scheme.accent,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        val exactDate = DateFormat.getDateTimeInstance(
                            DateFormat.MEDIUM,
                            DateFormat.SHORT,
                            Locale.getDefault()
                        ).format(Date(policy.sessionExpiresAtSec * 1000L))
                        Text(
                            text = exactDate,
                            color = scheme.textMuted,
                            fontSize = 12.sp
                        )
                    } else {
                        Text(
                            text = strings.timerNotSet,
                            color = scheme.textSecondary,
                            fontSize = 13.sp,
                            lineHeight = 17.sp
                        )
                    }
                }
            }

            if (canEdit) {
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = { showTimerSheet = true },
                        shape = RoundedCornerShape(22.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = scheme.accent,
                            contentColor = scheme.onAccent
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                    ) {
                        Text(
                            text = if (remainingTimerSec > 0L) strings.timerChangeButton else strings.timerSetButton,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.5.sp
                        )
                    }
                    if (remainingTimerSec > 0L) {
                        OutlinedButton(
                            onClick = { onPolicyChange(policy.copy(sessionExpiresAtSec = 0L)) },
                            shape = RoundedCornerShape(22.dp),
                            border = BorderStroke(1.dp, scheme.islandBorder),
                            modifier = Modifier.height(44.dp)
                        ) {
                            Text(
                                text = strings.timerResetButton,
                                color = scheme.textPrimary,
                                fontWeight = FontWeight.Medium,
                                fontSize = 13.5.sp
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(18.dp))
    }

        AnimatedVisibility(
            visible = showTimerSheet,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.zIndex(45f)
        ) {
            if (showTimerSheet) {
                DeviceDisconnectTimerDrumSheet(
                    initialRemainingSec = if (remainingTimerSec > 0L) remainingTimerSec else 3_600L,
                    onConfirmDurationSec = { durationSec ->
                        showTimerSheet = false
                        val expiresAt = (System.currentTimeMillis() / 1000L) + durationSec
                        onPolicyChange(policy.copy(sessionExpiresAtSec = expiresAt))
                    },
                    onDismiss = { showTimerSheet = false }
                )
            }
        }
    }
}

@Composable
private fun PolicySectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(scheme.card)
            .border(1.dp, scheme.cardBorder, RoundedCornerShape(22.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = title,
            color = scheme.accent,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold
        )
        content()
    }
}

@Composable
private fun PolicySwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    switchColors: androidx.compose.material3.SwitchColors,
    onCheckedChange: (Boolean) -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (checked) scheme.accent else scheme.textSecondary,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = scheme.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = subtitle,
                color = scheme.textMuted,
                fontSize = 11.5.sp,
                lineHeight = 15.sp
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            colors = switchColors
        )
    }
}
