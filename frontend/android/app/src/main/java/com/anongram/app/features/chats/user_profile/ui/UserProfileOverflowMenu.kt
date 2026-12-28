package com.anongram.app.features.chats.user_profile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AddToHomeScreen
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Report
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WifiTethering
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.chats.messages.state.SelfDestruct
import com.anongram.app.features.chats.user_profile.i18n.UserProfileStrings

@Composable
internal fun UserProfileOverflowMenu(
    expanded: Boolean,
    selfDestruct: SelfDestruct,
    isContact: Boolean,
    isBlocked: Boolean = false,
    showGridZoomOptions: Boolean = false,
    canZoomIn: Boolean = false,
    canZoomOut: Boolean = false,
    strings: UserProfileStrings,
    onDismiss: () -> Unit,
    onZoomIn: () -> Unit = {},
    onZoomOut: () -> Unit = {},
    onSetSelfDestruct: (SelfDestruct) -> Unit,
    onOpenCustomAutoDelete: () -> Unit,
    onShareContact: () -> Unit,
    onBlockUser: () -> Unit,
    onEditContact: () -> Unit,
    onDeleteContact: () -> Unit,
    onRestrictCopying: () -> Unit,
    onOpenEncryptionVerification: () -> Unit = {},
    onStartDirectP2p: () -> Unit = {},
    onReport: () -> Unit,
    onCreateShortcut: (() -> Unit)? = null,
    hasChatActions: Boolean = true
) {
    val scheme = LocalAnonGramScheme.current
    var inAutoDeleteSubmenu by remember(expanded) { mutableStateOf(false) }

    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        offset = DpOffset(x = (-8).dp, y = 6.dp),
        modifier = Modifier
            .width(if (showGridZoomOptions && !inAutoDeleteSubmenu) 164.dp else 224.dp)
            .background(scheme.card, RoundedCornerShape(18.dp))
            .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(18.dp))
    ) {
        if (!inAutoDeleteSubmenu) {
            if (showGridZoomOptions) {
                if (canZoomIn) {
                    MenuRowItem(
                        icon = Icons.Outlined.ZoomIn,
                        label = strings.menuZoomIn,
                        onClick = {
                            onDismiss()
                            onZoomIn()
                        }
                    )
                }
                if (canZoomOut) {
                    MenuRowItem(
                        icon = Icons.Outlined.ZoomOut,
                        label = strings.menuZoomOut,
                        onClick = {
                            onDismiss()
                            onZoomOut()
                        }
                    )
                }
            } else {
                MenuRowItem(
                    icon = Icons.Outlined.Lock,
                    label = com.anongram.app.features.chats.direct.verification.i18n.VerificationI18n.current.menuVerifyEncryption,
                    onClick = {
                        onDismiss()
                        onOpenEncryptionVerification()
                    }
                )
                if (hasChatActions) MenuRowItem(
                    icon = Icons.Outlined.WifiTethering,
                    label = com.anongram.app.features.chats.direct.p2p.i18n.DirectP2pI18n.current.menuStartP2p,
                    onClick = {
                        onDismiss()
                        onStartDirectP2p()
                    }
                )
                if (hasChatActions) MenuRowItem(
                    icon = Icons.Outlined.Timer,
                    label = strings.menuAutoDelete,
                    trailingIcon = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                    onClick = { inAutoDeleteSubmenu = true }
                )
                if (onCreateShortcut != null) {
                    MenuRowItem(
                        icon = Icons.Outlined.AddToHomeScreen,
                        label = com.anongram.app.features.chats.shortcuts.i18n.ShortcutI18n.current.create,
                        onClick = { onDismiss(); onCreateShortcut() }
                    )
                }
                MenuRowItem(
                    icon = Icons.Outlined.Share,
                    label = strings.menuShareContact,
                    onClick = {
                        onDismiss()
                        onShareContact()
                    }
                )
                MenuRowItem(
                    icon = if (isBlocked) Icons.Outlined.LockOpen else Icons.Outlined.Block,
                    label = if (isBlocked) strings.menuUnblock else strings.menuBlock,
                    tint = if (isBlocked) Color(0xFFEF4444) else scheme.textPrimary,
                    onClick = {
                        onDismiss()
                        onBlockUser()
                    }
                )
            if (isContact) {
                val devicePerms = com.anongram.app.features.settings.devices.remote.data.LocalDevicePermissionsStore.state.collectAsState().value
                if (devicePerms.canEditContacts) {
                    MenuRowItem(
                        icon = Icons.Outlined.Edit,
                        label = strings.menuEditContact,
                        onClick = {
                            onDismiss()
                            onEditContact()
                        }
                    )
                }
                if (devicePerms.canDeleteContacts) {
                    MenuRowItem(
                        icon = Icons.Outlined.DeleteOutline,
                        label = strings.menuDeleteContact,
                        onClick = {
                            onDismiss()
                            onDeleteContact()
                        }
                    )
                }
            }
            if (hasChatActions) MenuRowItem(
                icon = Icons.Outlined.ContentCopy,
                label = strings.menuRestrictCopy,
                onClick = {
                    onDismiss()
                    onRestrictCopying()
                }
            )
                MenuRowItem(
                    icon = Icons.Outlined.Report,
                    label = strings.menuReport,
                    tint = Color(0xFFEF5350),
                    onClick = {
                        onDismiss()
                        onReport()
                    }
                )
            }
        } else {
            MenuRowItem(
                icon = Icons.AutoMirrored.Outlined.ArrowBack,
                label = strings.autoDeleteBack,
                onClick = { inAutoDeleteSubmenu = false }
            )
            MenuRowItem(
                icon = Icons.Outlined.Timer,
                label = strings.autoDelete1Day,
                tint = if (selfDestruct == SelfDestruct.D1) scheme.accent else scheme.textPrimary,
                onClick = {
                    onSetSelfDestruct(SelfDestruct.D1)
                    onDismiss()
                }
            )
            MenuRowItem(
                icon = Icons.Outlined.Timer,
                label = strings.autoDelete7Days,
                tint = if (selfDestruct == SelfDestruct.W1) scheme.accent else scheme.textPrimary,
                onClick = {
                    onSetSelfDestruct(SelfDestruct.W1)
                    onDismiss()
                }
            )
            MenuRowItem(
                icon = Icons.Outlined.Timer,
                label = strings.autoDelete1Month,
                tint = scheme.textPrimary,
                onClick = {
                    onSetSelfDestruct(SelfDestruct.W1)
                    onDismiss()
                }
            )
            MenuRowItem(
                icon = Icons.Outlined.Tune,
                label = strings.autoDeleteCustom,
                onClick = {
                    onDismiss()
                    onOpenCustomAutoDelete()
                }
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = strings.autoDeleteFooter1,
                    color = scheme.textSecondary,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp
                )
                Text(
                    text = strings.autoDeleteFooter2,
                    color = scheme.textMuted,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp
                )
            }
        }
    }
}

@Composable
private fun MenuRowItem(
    icon: ImageVector,
    label: String,
    tint: Color? = null,
    trailingIcon: ImageVector? = null,
    onClick: () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val resolvedTint = tint ?: scheme.textPrimary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = resolvedTint,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = label,
            color = resolvedTint,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f)
        )
        if (trailingIcon != null) {
            Icon(
                imageVector = trailingIcon,
                contentDescription = null,
                tint = scheme.textMuted,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
