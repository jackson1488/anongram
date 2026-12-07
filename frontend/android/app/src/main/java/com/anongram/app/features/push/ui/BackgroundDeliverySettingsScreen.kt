package com.anongram.app.features.push.ui

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.R
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonToastController
import com.anongram.app.features.push.data.NotifLargeIconMode
import com.anongram.app.features.push.data.NotifSmallIconPreset
import com.anongram.app.features.push.data.PushSettingsStore
import com.anongram.app.features.push.i18n.PushI18n
import com.anongram.app.features.push.service.AnonChatSyncService
import com.anongram.app.features.settings.common.ui.SettingsGlassScaffold

private val NOTIF_COLOR_PRESETS: List<Long> = listOf(
    0L,           // Theme accent
    0xFF7C3AEDL,  // Violet
    0xFF2563EBL,  // Blue
    0xFF0EA5E9L,  // Cyan
    0xFF10B981L,  // Emerald
    0xFFF59E0BL,  // Amber
    0xFFEF4444L,  // Rose
    0xFF64748BL   // Slate
)

/**
 * Подэкран «Фоновая служба доставки» внутри Настройки → Уведомления.
 * Позволяет включать/выключать Foreground Push и настраивать вид постоянного уведомления:
 * заголовок, текст, цвет акцента, векторную иконку статус-бара, картинку/аватарку и кнопку остановки.
 */
@Composable
fun BackgroundDeliverySettingsScreen(
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = PushI18n.current

    LaunchedEffect(Unit) {
        PushSettingsStore.ensureLoaded(context)
    }

    val pushState by PushSettingsStore.state.collectAsState()
    var draftTitle by remember(pushState.customTitle) { mutableStateOf(pushState.customTitle) }
    var draftText by remember(pushState.customText) { mutableStateOf(pushState.customText) }

    val previewBitmap: Bitmap? = remember(pushState.largeIconMode, pushState.customLargeIconPath, pushState.iconRevision) {
        PushSettingsStore.loadLargeIconBitmap(context)
    }

    val galleryPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            val ok = PushSettingsStore.saveCustomLargeIconFromUri(context, uri)
            AnonToastController.show(if (ok) strings.largeIconPickedToast else strings.largeIconPickErrorToast)
        }
    }

    val resolvedAccentColor = remember(pushState.accentColorArgb, scheme.accent) {
        if (pushState.accentColorArgb == 0L) scheme.accent else Color(pushState.accentColorArgb.toInt())
    }

    val previewTitle = draftTitle.trim().ifBlank { strings.foregroundServiceTitle }
    val previewBody = draftText.trim().ifBlank { strings.foregroundServiceConnected }

    SettingsGlassScaffold(
        title = strings.foregroundSectionTitle,
        onBack = onBack
    ) {
        // 1. Современная шапка + живое превью уведомления в шторке
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(scheme.card)
                .border(0.8.dp, scheme.islandBorder, RoundedCornerShape(24.dp))
                .padding(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(resolvedAccentColor.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.NotificationsActive,
                        contentDescription = null,
                        tint = resolvedAccentColor,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = strings.foregroundSectionTitle,
                        color = scheme.textPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = strings.foregroundHeroSubtitle,
                        color = scheme.textSecondary,
                        fontSize = 12.sp,
                        lineHeight = 16.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = strings.previewSectionLabel,
                color = scheme.textMuted,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium
            )
            Spacer(modifier = Modifier.height(6.dp))

            // Карточка живого превью кастомного уведомления (1-в-1 как в шторке MIUI и Android)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(scheme.surface)
                    .border(0.8.dp, scheme.islandBorder, RoundedCornerShape(20.dp))
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (previewBitmap != null) {
                    Image(
                        bitmap = previewBitmap.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .border(0.8.dp, scheme.islandBorder, CircleShape)
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(resolvedAccentColor),
                        contentAlignment = Alignment.Center
                    ) {
                        val iconRes = smallIconDrawableForPreset(pushState.smallIconPreset)
                        if (iconRes != null) {
                            Icon(
                                painter = painterResource(id = iconRes),
                                contentDescription = null,
                                tint = scheme.onAccent,
                                modifier = Modifier.size(22.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Outlined.NotificationsActive,
                                contentDescription = null,
                                tint = scheme.onAccent,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = previewTitle,
                        color = scheme.textPrimary,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = previewBody,
                        color = scheme.textSecondary,
                        fontSize = 12.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (pushState.showStopAction) {
                    Text(
                        text = strings.foregroundServiceStopAction,
                        color = resolvedAccentColor,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            HorizontalDivider(color = scheme.divider, thickness = 0.6.dp)
            Spacer(modifier = Modifier.height(12.dp))

            // Главный тумблер «Фоновая служба доставки»
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = strings.foregroundToggleTitle,
                        color = scheme.textPrimary,
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = strings.foregroundToggleSubtitle,
                        color = scheme.textSecondary,
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp
                    )
                }
                Switch(
                    checked = pushState.foregroundServiceEnabled,
                    onCheckedChange = { enabled ->
                        PushSettingsStore.setForegroundServiceEnabled(context, enabled)
                        if (enabled) {
                            AnonChatSyncService.start(context)
                        } else {
                            AnonChatSyncService.stop(context)
                        }
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = scheme.onAccent,
                        checkedTrackColor = scheme.accent,
                        uncheckedThumbColor = scheme.textSecondary,
                        uncheckedTrackColor = scheme.surface
                    )
                )
            }
        }

        AnimatedVisibility(visible = pushState.foregroundServiceEnabled) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Spacer(modifier = Modifier.height(14.dp))

                // 2. Текст уведомления + кнопка «Отключить фон»
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(scheme.card)
                        .border(0.8.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
                        .padding(16.dp)
                ) {
                    Text(
                        text = strings.customNotifCardTitle,
                        color = scheme.accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = strings.customNotifHint,
                        color = scheme.textSecondary,
                        fontSize = 12.sp,
                        lineHeight = 16.sp
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    val fieldColors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = scheme.textPrimary,
                        unfocusedTextColor = scheme.textPrimary,
                        focusedBorderColor = scheme.accent,
                        unfocusedBorderColor = scheme.islandBorder,
                        focusedLabelColor = scheme.accent,
                        unfocusedLabelColor = scheme.textSecondary,
                        cursorColor = scheme.accent,
                        focusedContainerColor = scheme.surface,
                        unfocusedContainerColor = scheme.surface
                    )

                    OutlinedTextField(
                        value = draftTitle,
                        onValueChange = { draftTitle = it.take(80) },
                        label = { Text(strings.customNotifTitleLabel) },
                        placeholder = {
                            Text(strings.foregroundServiceTitle, color = scheme.textMuted)
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(20.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedTextField(
                        value = draftText,
                        onValueChange = { draftText = it.take(160) },
                        label = { Text(strings.customNotifBodyLabel) },
                        placeholder = {
                            Text(strings.foregroundServiceConnected, color = scheme.textMuted)
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(20.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(12.dp))
                    HorizontalDivider(color = scheme.divider, thickness = 0.6.dp)
                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = strings.showStopActionTitle,
                                color = scheme.textPrimary,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = strings.showStopActionSubtitle,
                                color = scheme.textSecondary,
                                fontSize = 12.sp
                            )
                        }
                        Switch(
                            checked = pushState.showStopAction,
                            onCheckedChange = { show ->
                                PushSettingsStore.updateCustomization(context, showStopAction = show)
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = scheme.onAccent,
                                checkedTrackColor = scheme.accent,
                                uncheckedThumbColor = scheme.textSecondary,
                                uncheckedTrackColor = scheme.surface
                            )
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    HorizontalDivider(color = scheme.divider, thickness = 0.6.dp)
                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = strings.hideStatusBarIconTitle,
                                color = scheme.textPrimary,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = strings.hideStatusBarIconSubtitle,
                                color = scheme.textSecondary,
                                fontSize = 12.sp,
                                lineHeight = 16.sp
                            )
                        }
                        Switch(
                            checked = pushState.hideStatusBarIcon,
                            onCheckedChange = { hide ->
                                PushSettingsStore.updateCustomization(context, hideStatusBarIcon = hide)
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = scheme.onAccent,
                                checkedTrackColor = scheme.accent,
                                uncheckedThumbColor = scheme.textSecondary,
                                uncheckedTrackColor = scheme.surface
                            )
                        )
                    }

                    if (pushState.hideStatusBarIcon) {
                        var channelHiddenInOs by remember {
                            mutableStateOf(AnonChatSyncService.isSilentChannelHiddenInSystem(context))
                        }
                        val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
                        androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
                            val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                                if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                                    channelHiddenInOs = AnonChatSyncService.isSilentChannelHiddenInSystem(context)
                                }
                            }
                            lifecycleOwner.lifecycle.addObserver(observer)
                            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        if (channelHiddenInOs) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(scheme.accent.copy(alpha = 0.14f))
                                    .border(0.8.dp, scheme.accent.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Check,
                                    contentDescription = null,
                                    tint = scheme.accent,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = strings.hideStatusBarHiddenBadge,
                                    color = scheme.accent,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        } else {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(scheme.surface)
                                    .border(0.8.dp, scheme.islandBorder, RoundedCornerShape(18.dp))
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = strings.hideStatusBarSystemHint,
                                    color = scheme.textSecondary,
                                    fontSize = 12.sp,
                                    lineHeight = 16.5.sp
                                )
                                Button(
                                    onClick = { AnonChatSyncService.openSilentChannelSettings(context) },
                                    shape = RoundedCornerShape(20.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = scheme.accent,
                                        contentColor = scheme.onAccent
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(42.dp)
                                ) {
                                    Text(
                                        text = strings.hideStatusBarSystemButton,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // 3. Цвет акцента уведомления
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(scheme.card)
                        .border(0.8.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
                        .padding(16.dp)
                ) {
                    Text(
                        text = strings.accentColorSectionTitle,
                        color = scheme.accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        NOTIF_COLOR_PRESETS.forEach { argb ->
                            val isSelected = pushState.accentColorArgb == argb
                            val swatchColor = if (argb == 0L) scheme.accent else Color(argb.toInt())
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(swatchColor)
                                    .border(
                                        width = if (isSelected) 2.5.dp else 1.dp,
                                        color = if (isSelected) scheme.textPrimary else scheme.islandBorder,
                                        shape = CircleShape
                                    )
                                    .clickable {
                                        PushSettingsStore.updateCustomization(context, accentColorArgb = argb)
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Outlined.Check,
                                        contentDescription = null,
                                        tint = scheme.onAccent,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // 4. Иконка в статус-баре (SmallIcon — векторные пресеты маскировки)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(scheme.card)
                        .border(0.8.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
                        .padding(16.dp)
                ) {
                    Text(
                        text = strings.smallIconSectionTitle,
                        color = scheme.accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = strings.smallIconHint,
                        color = scheme.textSecondary,
                        fontSize = 12.sp
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        NotifSmallIconPreset.entries.forEach { preset ->
                            val selected = pushState.smallIconPreset == preset
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(22.dp))
                                    .background(if (selected) scheme.accent else scheme.surface)
                                    .border(
                                        width = 0.8.dp,
                                        color = if (selected) scheme.accent else scheme.islandBorder,
                                        shape = RoundedCornerShape(22.dp)
                                    )
                                    .clickable {
                                        PushSettingsStore.updateCustomization(context, smallIconPreset = preset)
                                    }
                                    .padding(horizontal = 13.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                val resId = smallIconDrawableForPreset(preset)
                                if (resId != null) {
                                    Icon(
                                        painter = painterResource(id = resId),
                                        contentDescription = null,
                                        tint = if (selected) scheme.onAccent else scheme.textPrimary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Outlined.NotificationsActive,
                                        contentDescription = null,
                                        tint = if (selected) scheme.onAccent else scheme.textPrimary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                Text(
                                    text = presetLabel(preset, strings),
                                    color = if (selected) scheme.onAccent else scheme.textPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // 5. Аватарка / картинка справа (LargeIcon)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(scheme.card)
                        .border(0.8.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
                        .padding(16.dp)
                ) {
                    Text(
                        text = strings.largeIconSectionTitle,
                        color = scheme.accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val modes = listOf(
                            NotifLargeIconMode.NONE to strings.largeIconNone,
                            NotifLargeIconMode.PROFILE to strings.largeIconProfile,
                            NotifLargeIconMode.CUSTOM to strings.largeIconGallery
                        )
                        modes.forEach { (mode, label) ->
                            val selected = pushState.largeIconMode == mode
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(if (selected) scheme.accent else scheme.surface)
                                    .border(
                                        width = 0.8.dp,
                                        color = if (selected) scheme.accent else scheme.islandBorder,
                                        shape = RoundedCornerShape(20.dp)
                                    )
                                    .clickable {
                                        if (mode == NotifLargeIconMode.CUSTOM && pushState.customLargeIconPath.isBlank()) {
                                            galleryPicker.launch("image/*")
                                        } else {
                                            PushSettingsStore.updateCustomization(context, largeIconMode = mode)
                                        }
                                    }
                                    .padding(vertical = 10.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = label,
                                    color = if (selected) scheme.onAccent else scheme.textPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    if (pushState.largeIconMode == NotifLargeIconMode.CUSTOM) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.surface)
                                .border(0.8.dp, scheme.islandBorder, RoundedCornerShape(20.dp))
                                .clickable { galleryPicker.launch("image/*") }
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Image,
                                contentDescription = null,
                                tint = scheme.accent,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = strings.largeIconPickButton,
                                color = scheme.accent,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // 6. Кнопки «Применить» и «Сбросить»
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(22.dp))
                            .background(scheme.accent)
                            .clickable {
                                PushSettingsStore.updateCustomization(
                                    context = context,
                                    title = draftTitle,
                                    text = draftText
                                )
                                AnonToastController.show(strings.customNotifSavedToast)
                            }
                            .padding(vertical = 13.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = strings.customNotifSaveButton,
                            color = scheme.onAccent,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(22.dp))
                            .background(scheme.card)
                            .border(0.8.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
                            .clickable {
                                draftTitle = ""
                                draftText = ""
                                PushSettingsStore.resetAppearanceToDefaults(context)
                                AnonToastController.show(strings.customNotifResetToast)
                            }
                            .padding(horizontal = 20.dp, vertical = 13.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = strings.customNotifResetButton,
                            color = scheme.textSecondary,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }
    }
}

private fun smallIconDrawableForPreset(preset: NotifSmallIconPreset): Int? = when (preset) {
    NotifSmallIconPreset.LOCK -> R.drawable.ic_notif_lock
    NotifSmallIconPreset.SHIELD -> R.drawable.ic_notif_shield
    NotifSmallIconPreset.CLOUD -> R.drawable.ic_notif_cloud
    NotifSmallIconPreset.SETTINGS -> R.drawable.ic_notif_settings
    NotifSmallIconPreset.WEATHER -> R.drawable.ic_notif_weather
    NotifSmallIconPreset.NOTE -> R.drawable.ic_notif_note
    NotifSmallIconPreset.DEFAULT -> null
}

private fun presetLabel(preset: NotifSmallIconPreset, s: com.anongram.app.features.push.i18n.PushStrings): String =
    when (preset) {
        NotifSmallIconPreset.DEFAULT -> s.iconPresetDefault
        NotifSmallIconPreset.LOCK -> s.iconPresetLock
        NotifSmallIconPreset.SHIELD -> s.iconPresetShield
        NotifSmallIconPreset.CLOUD -> s.iconPresetCloud
        NotifSmallIconPreset.SETTINGS -> s.iconPresetSettings
        NotifSmallIconPreset.WEATHER -> s.iconPresetWeather
        NotifSmallIconPreset.NOTE -> s.iconPresetNote
    }
