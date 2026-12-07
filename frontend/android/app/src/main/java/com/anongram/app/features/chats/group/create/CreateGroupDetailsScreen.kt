package com.anongram.app.features.chats.group.create

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.AddAPhoto
import androidx.compose.material.icons.outlined.Mood
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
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
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.chats.group.domain.GroupType
import com.anongram.app.features.chats.group.i18n.GroupI18n
import com.anongram.app.features.chats.messages.state.SelfDestruct
import com.anongram.app.features.chats.user_profile.i18n.UserProfileI18n
import com.anongram.app.features.chats.user_profile.ui.AutoDeleteCustomSheet
import com.anongram.app.features.profile.avatar.ProfileAvatar
import com.anongram.app.features.profile.avatar.ProfileAvatarEditorScreen
import com.anongram.app.features.profile.avatar.ProfileAvatarPickerScreen
import com.anongram.app.features.profile.avatar.ProfileAvatarView
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import com.anongram.app.features.settings.common.ui.settingsGlassPill
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

/**
 * Экран создания группы:
 * - Фото/аватар группы (кастомный picker + editor);
 * - Подчёркнутое поле «Название группы» + эмодзи;
 * - Тип группы: Частная / Публичная (с полем публичной ссылки);
 * - Автоудаление сообщений (Выкл / 1 день / 7 дней / Выбрать другой срок);
 * - Круглая кнопка FAB «✓».
 */
@Composable
fun CreateGroupDetailsScreen(
    title: String,
    groupType: GroupType,
    publicHandle: String,
    selfDestruct: SelfDestruct,
    selectedAvatar: ProfileAvatar?,
    onTitleChange: (String) -> Unit,
    onGroupTypeChange: (GroupType) -> Unit,
    onPublicHandleChange: (String) -> Unit,
    onSelfDestructChange: (SelfDestruct) -> Unit,
    onAvatarSelected: (ProfileAvatar) -> Unit,
    onConfirmCreate: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val strings = GroupI18n.current
    val appLang by LanguageSettingsStore.language.collectAsState()
    val isRu = appLang == AppLanguage.RU
    val userProfileStrings = UserProfileI18n.forLanguage(appLang)
    val animState by AnimationsSettingsStore.state.collectAsState()
    val glassBlurEnabled = animState.glassBlurEnabled
    val hazeState = remember { HazeState() }

    var showAutoDeleteMenu by remember { mutableStateOf(false) }
    var showCustomAutoDeleteSheet by remember { mutableStateOf(false) }
    var showAvatarPicker by remember { mutableStateOf(false) }
    var pendingMedia by remember { mutableStateOf<Triple<Uri, Boolean, Long>?>(null) }

    val canCreate = title.trim().isNotEmpty()
    val autoDeleteLabel = remember(selfDestruct, strings) {
        when (selfDestruct) {
            SelfDestruct.OFF -> strings.autoDeleteOff
            SelfDestruct.D1 -> strings.autoDelete1Day
            SelfDestruct.W1 -> strings.autoDelete7Days
            else -> selfDestruct.label
        }
    }

    AnonGramScreenSurface(
        applySystemBarsPadding = false,
        modifier = modifier.fillMaxSize()
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(hazeState)
                    .verticalScroll(rememberScrollState())
                    .safeStatusBarPadding()
                    .padding(horizontal = 16.dp)
            ) {
                // Топбар
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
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
                        text = strings.createGroupTitle,
                        color = scheme.textPrimary,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(Modifier.height(12.dp))

                // Карточка 1: Аватар + Название группы
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(scheme.card)
                        .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                        .padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(62.dp)
                            .clip(CircleShape)
                            .background(scheme.accent)
                            .clickable { showAvatarPicker = true },
                        contentAlignment = Alignment.Center
                    ) {
                        if (selectedAvatar != null && selectedAvatar !is ProfileAvatar.None) {
                            ProfileAvatarView(
                                avatar = selectedAvatar,
                                displayName = title.ifBlank { "G" },
                                modifier = Modifier.size(62.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Outlined.AddAPhoto,
                                contentDescription = strings.selectPhoto,
                                tint = scheme.onAccent,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                    }

                    Spacer(Modifier.width(16.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(modifier = Modifier.weight(1f)) {
                                if (title.isEmpty()) {
                                    Text(
                                        text = strings.groupNamePlaceholder,
                                        color = scheme.textMuted,
                                        fontSize = 16.sp
                                    )
                                }
                                BasicTextField(
                                    value = title,
                                    onValueChange = { onTitleChange(it.take(128)) },
                                    singleLine = true,
                                    textStyle = TextStyle(
                                        color = scheme.textPrimary,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Medium
                                    ),
                                    cursorBrush = SolidColor(scheme.accent),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Icon(
                                imageVector = Icons.Outlined.Mood,
                                contentDescription = null,
                                tint = scheme.textSecondary,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        HorizontalDivider(color = scheme.accent, thickness = 1.4.dp)
                    }
                }

                Spacer(Modifier.height(14.dp))

                // Карточка 2: Тип группы (Частная / Публичная)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(scheme.card)
                        .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                ) {
                    Text(
                        text = strings.groupType,
                        color = scheme.accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 4.dp)
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onGroupTypeChange(GroupType.PRIVATE) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = groupType == GroupType.PRIVATE,
                            onClick = { onGroupTypeChange(GroupType.PRIVATE) },
                            colors = RadioButtonDefaults.colors(
                                selectedColor = scheme.accent,
                                unselectedColor = scheme.textSecondary
                            )
                        )
                        Spacer(Modifier.width(6.dp))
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

                    HorizontalDivider(
                        color = scheme.divider,
                        thickness = 0.5.dp,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onGroupTypeChange(GroupType.PUBLIC) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = groupType == GroupType.PUBLIC,
                            onClick = { onGroupTypeChange(GroupType.PUBLIC) },
                            colors = RadioButtonDefaults.colors(
                                selectedColor = scheme.accent,
                                unselectedColor = scheme.textSecondary
                            )
                        )
                        Spacer(Modifier.width(6.dp))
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

                    if (groupType == GroupType.PUBLIC) {
                        HorizontalDivider(
                            color = scheme.divider,
                            thickness = 0.5.dp,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "anongram.me/",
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
                                    onValueChange = { raw ->
                                        onPublicHandleChange(raw.filter { it.isLetterOrDigit() || it == '_' }.take(32))
                                    },
                                    singleLine = true,
                                    textStyle = TextStyle(color = scheme.textPrimary, fontSize = 15.sp),
                                    cursorBrush = SolidColor(scheme.accent),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))

                // Карточка 3: «Автоудаление сообщений»
                Box(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(scheme.card)
                            .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                            .clickable { showAutoDeleteMenu = true }
                            .padding(horizontal = 16.dp, vertical = 15.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Timer,
                            contentDescription = null,
                            tint = scheme.textSecondary,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(Modifier.width(14.dp))
                        Text(
                            text = strings.autoDeleteMessages,
                            color = scheme.textPrimary,
                            fontSize = 15.sp,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = autoDeleteLabel,
                            color = scheme.accent,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    DropdownMenu(
                        expanded = showAutoDeleteMenu,
                        onDismissRequest = { showAutoDeleteMenu = false },
                        containerColor = scheme.card,
                        shape = RoundedCornerShape(18.dp)
                    ) {
                        listOf(
                            strings.autoDeleteOff to SelfDestruct.OFF,
                            strings.autoDelete1Day to SelfDestruct.D1,
                            strings.autoDelete7Days to SelfDestruct.W1
                        ).forEach { (label, sd) ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = label,
                                        color = if (selfDestruct == sd) scheme.accent else scheme.textPrimary,
                                        fontWeight = if (selfDestruct == sd) FontWeight.SemiBold else FontWeight.Normal
                                    )
                                },
                                onClick = {
                                    showAutoDeleteMenu = false
                                    onSelfDestructChange(sd)
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = strings.autoDeleteCustom,
                                    color = scheme.textPrimary
                                )
                            },
                            onClick = {
                                showAutoDeleteMenu = false
                                showCustomAutoDeleteSheet = true
                            }
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))

                Text(
                    text = strings.autoDeleteFooter,
                    color = scheme.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.padding(horizontal = 8.dp)
                )

                Spacer(Modifier.height(120.dp))
            }

            // FAB «✓ Создать»
            FloatingActionButton(
                onClick = { if (canCreate) onConfirmCreate() },
                shape = CircleShape,
                containerColor = if (canCreate) scheme.accent else scheme.card,
                contentColor = if (canCreate) scheme.onAccent else scheme.textMuted,
                elevation = FloatingActionButtonDefaults.elevation(defaultElevation = if (canCreate) 6.dp else 0.dp),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .safeNavigationBarPadding()
                    .padding(end = 18.dp, bottom = 20.dp)
                    .size(56.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = strings.create,
                    modifier = Modifier.size(26.dp)
                )
            }

            if (showCustomAutoDeleteSheet) {
                AutoDeleteCustomSheet(
                    current = selfDestruct,
                    isRu = isRu,
                    strings = userProfileStrings,
                    onDismiss = { showCustomAutoDeleteSheet = false },
                    onApply = { chosen ->
                        showCustomAutoDeleteSheet = false
                        onSelfDestructChange(chosen)
                    }
                )
            }

            if (showAvatarPicker) {
                Box(modifier = Modifier.fillMaxSize().zIndex(40f)) {
                    ProfileAvatarPickerScreen(
                        displayName = title.ifBlank { strings.createGroupTitle },
                        subtitleText = strings.selectPhoto,
                        onPickMedia = { uri, isVideo, durationMs ->
                            showAvatarPicker = false
                            pendingMedia = Triple(uri, isVideo, durationMs)
                        },
                        onBack = { showAvatarPicker = false }
                    )
                }
            }

            pendingMedia?.let { (uri, isVideo, durationMs) ->
                Box(modifier = Modifier.fillMaxSize().zIndex(50f)) {
                    ProfileAvatarEditorScreen(
                        uri = uri,
                        isVideo = isVideo,
                        initialDurationMs = durationMs,
                        onSaved = { pendingMedia = null },
                        onBack = { pendingMedia = null },
                        onSaveAvatar = { avatar ->
                            onAvatarSelected(avatar)
                        }
                    )
                }
            }
        }
    }
}
