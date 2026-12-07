package com.anongram.app.features.chats.group.settings

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramGlassHeaderColumn
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.chats.group.domain.GroupDetailsUi
import com.anongram.app.features.chats.group.domain.GroupPermissionsUi
import com.anongram.app.features.chats.group.domain.SlowModeOption
import com.anongram.app.features.chats.group.i18n.GroupI18n
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import com.anongram.app.features.settings.common.ui.settingsGlassPill
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlin.math.roundToInt

/**
 * Экран «Разрешения» (по референсу):
 * - 6 основных переключателей с раскрываемым блоком «Отправка медиа 10/10 v»;
 * - Карточка «Медленный режим» со слайдером (Нет / 5 сек / 10 сек / 30 сек / 1 мин / 5 мин / 15 мин / 1 ч).
 */
@Composable
fun GroupPermissionsScreen(
    group: GroupDetailsUi,
    onSave: (GroupPermissionsUi, SlowModeOption) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val strings = GroupI18n.current
    val animState by AnimationsSettingsStore.state.collectAsState()
    val glassBlurEnabled = animState.glassBlurEnabled
    val hazeState = remember { HazeState() }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val headerScrollFraction by remember {
        androidx.compose.runtime.derivedStateOf {
            if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 8) 1f else 0f
        }
    }

    var perms by remember(group.groupId) { mutableStateOf(group.permissions) }
    var slowMode by remember(group.groupId) { mutableStateOf(SlowModeOption.fromSeconds(group.slowModeSeconds)) }
    var mediaExpanded by remember { mutableStateOf(false) }

    val slowOptions = SlowModeOption.entries
    val slowIdx = slowOptions.indexOf(slowMode).coerceAtLeast(0)

    AnonGramScreenSurface(applySystemBarsPadding = false, modifier = modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(hazeState),
                contentPadding = PaddingValues(top = 74.dp, bottom = 44.dp, start = 14.dp, end = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Карточка 1: Возможности участников
                item(key = "perms_card") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(scheme.card)
                            .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                    ) {
                        Text(
                            text = strings.memberCapabilitiesHeader,
                            color = scheme.accent,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 4.dp)
                        )

                        PermissionSwitchRow(
                            label = strings.permSendText,
                            checked = perms.sendText,
                            onCheckedChange = { perms = perms.copy(sendText = it) }
                        )
                        HorizontalDivider(color = scheme.divider, thickness = 0.5.dp, modifier = Modifier.padding(horizontal = 16.dp))

                        // Раскрываемая строка «Отправка медиа 10/10 v»
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { mediaExpanded = !mediaExpanded }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = strings.permSendMedia,
                                color = scheme.textPrimary,
                                fontSize = 15.sp
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "${perms.mediaEnabledCount}/10",
                                color = scheme.textSecondary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Icon(
                                imageVector = if (mediaExpanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                                contentDescription = null,
                                tint = scheme.textSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.weight(1f))
                            Switch(
                                checked = perms.mediaEnabledCount > 0,
                                onCheckedChange = { enabled -> perms = perms.withAllMedia(enabled) },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = scheme.onAccent,
                                    checkedTrackColor = scheme.accent,
                                    uncheckedThumbColor = scheme.textSecondary,
                                    uncheckedTrackColor = scheme.surface
                                )
                            )
                        }

                        AnimatedVisibility(visible = mediaExpanded) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(scheme.surface.copy(alpha = 0.45f))
                                    .padding(start = 16.dp)
                            ) {
                                PermissionSwitchRow(strings.permPhotos, perms.sendPhotos) { perms = perms.copy(sendPhotos = it) }
                                PermissionSwitchRow(strings.permVideos, perms.sendVideos) { perms = perms.copy(sendVideos = it) }
                                PermissionSwitchRow(strings.permStickersGifs, perms.sendStickersAndGifs) { perms = perms.copy(sendStickersAndGifs = it) }
                                PermissionSwitchRow(strings.permMusic, perms.sendMusic) { perms = perms.copy(sendMusic = it) }
                                PermissionSwitchRow(strings.permFiles, perms.sendFiles) { perms = perms.copy(sendFiles = it) }
                                PermissionSwitchRow(strings.permVoice, perms.sendVoiceMessages) { perms = perms.copy(sendVoiceMessages = it) }
                                PermissionSwitchRow(strings.permVideoMessages, perms.sendVideoMessages) { perms = perms.copy(sendVideoMessages = it) }
                                PermissionSwitchRow(strings.permEmbedLinks, perms.embedLinks) { perms = perms.copy(embedLinks = it) }
                                PermissionSwitchRow(strings.permPolls, perms.sendPolls) { perms = perms.copy(sendPolls = it) }
                                PermissionSwitchRow(strings.permContactsGeo, perms.sendContactsAndGeo) { perms = perms.copy(sendContactsAndGeo = it) }
                            }
                        }

                        HorizontalDivider(color = scheme.divider, thickness = 0.5.dp, modifier = Modifier.padding(horizontal = 16.dp))
                        PermissionSwitchRow(strings.permAddMembers, perms.addMembers) { perms = perms.copy(addMembers = it) }
                        HorizontalDivider(color = scheme.divider, thickness = 0.5.dp, modifier = Modifier.padding(horizontal = 16.dp))
                        PermissionSwitchRow(strings.permPinMessages, perms.pinMessages) { perms = perms.copy(pinMessages = it) }
                        HorizontalDivider(color = scheme.divider, thickness = 0.5.dp, modifier = Modifier.padding(horizontal = 16.dp))
                        PermissionSwitchRow(strings.permChangeOwnTag, perms.changeOwnTag) { perms = perms.copy(changeOwnTag = it) }
                        HorizontalDivider(color = scheme.divider, thickness = 0.5.dp, modifier = Modifier.padding(horizontal = 16.dp))
                        PermissionSwitchRow(strings.permChangeGroupInfo, perms.changeGroupInfo) { perms = perms.copy(changeGroupInfo = it) }
                    }
                }

                // Карточка 2: Медленный режим
                item(key = "slow_mode_card") {
                    val appLang by com.anongram.app.core.i18n.LanguageSettingsStore.language.collectAsState()
                    val isRu = appLang == com.anongram.app.core.i18n.AppLanguage.RU
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.card)
                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                                .padding(horizontal = 16.dp, vertical = 14.dp)
                        ) {
                            Text(
                                text = strings.slowModeTitle,
                                color = scheme.accent,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                slowOptions.forEachIndexed { idx, opt ->
                                    val label = if (isRu) opt.labelRu else opt.labelEn
                                    Text(
                                        text = label,
                                        color = if (idx == slowIdx) scheme.accent else scheme.textSecondary,
                                        fontSize = 11.sp,
                                        fontWeight = if (idx == slowIdx) FontWeight.Bold else FontWeight.Normal,
                                        modifier = Modifier.clickable { slowMode = opt }
                                    )
                                }
                            }
                            Slider(
                                value = slowIdx.toFloat(),
                                onValueChange = { v ->
                                    val nextIdx = v.roundToInt().coerceIn(0, slowOptions.lastIndex)
                                    slowMode = slowOptions[nextIdx]
                                },
                                valueRange = 0f..slowOptions.lastIndex.toFloat(),
                                steps = slowOptions.size - 2,
                                colors = SliderDefaults.colors(
                                    thumbColor = scheme.accent,
                                    activeTrackColor = scheme.accent,
                                    inactiveTrackColor = scheme.divider
                                )
                            )
                        }
                        Text(
                            text = strings.slowModeFooter,
                            color = scheme.textSecondary,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            modifier = Modifier.padding(horizontal = 10.dp)
                        )
                    }
                }
            }

            // Топбар: ← | Разрешения | Сохранить
            AnonGramGlassHeaderColumn(
                hazeState = hazeState,
                glassBlurEnabled = glassBlurEnabled,
                scrollFraction = headerScrollFraction,
                modifier = Modifier.align(Alignment.TopCenter)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .safeStatusBarPadding()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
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
                    Text(
                        text = strings.permissionsTitle,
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
                                onSave(perms, slowMode)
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
    }
}

@Composable
private fun PermissionSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = scheme.textPrimary,
            fontSize = 15.sp,
            modifier = Modifier.weight(1f)
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = scheme.onAccent,
                checkedTrackColor = scheme.accent,
                uncheckedThumbColor = scheme.textSecondary,
                uncheckedTrackColor = scheme.surface
            )
        )
    }
}
