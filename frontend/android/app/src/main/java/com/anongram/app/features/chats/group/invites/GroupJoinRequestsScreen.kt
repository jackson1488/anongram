package com.anongram.app.features.chats.group.invites

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramGlassHeaderColumn
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.chats.direct.PeerPresenceStore
import com.anongram.app.features.chats.group.data.DbGroupRepository
import com.anongram.app.features.chats.group.data.GroupRemoteApi
import com.anongram.app.features.chats.group.domain.GroupDetailsUi
import com.anongram.app.features.profile.avatar.ProfileAvatar
import com.anongram.app.features.profile.avatar.ProfileAvatarStore
import com.anongram.app.features.profile.avatar.ProfileAvatarView
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import com.anongram.app.features.settings.common.ui.settingsGlassPill
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.launch

/**
 * Экран «Заявки на вступление» — одобрение или отклонение входящих заявок администраторами/владельцем.
 */
@Composable
fun GroupJoinRequestsScreen(
    group: GroupDetailsUi,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val lang by LanguageSettingsStore.language.collectAsState()
    val isRu = lang != AppLanguage.EN
    val animState by AnimationsSettingsStore.state.collectAsState()
    val glassBlurEnabled = animState.glassBlurEnabled
    val hazeState = remember { HazeState() }
    val listState = rememberLazyListState()
    val headerScrollFraction by remember {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 8) 1f else 0f
        }
    }
    val scope = rememberCoroutineScope()
    val peerStates by PeerPresenceStore.peerStates.collectAsState()
    var busyId by remember { mutableStateOf<String?>(null) }

    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    AnonGramScreenSurface(applySystemBarsPadding = false, modifier = modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize()) {
            if (group.pendingJoinRequests.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = if (isRu) "Нет активных заявок на вступление" else "No pending join requests",
                        color = scheme.textSecondary,
                        fontSize = 14.sp
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .hazeSource(hazeState),
                    contentPadding = PaddingValues(
                        top = statusBarTop + 82.dp,
                        bottom = 36.dp,
                        start = 14.dp,
                        end = 14.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(group.pendingJoinRequests, key = { it.publicId }) { req ->
                        val liveSpec = peerStates[req.publicId.lowercase()]?.avatarSpec?.takeIf { it.isNotBlank() }
                            ?: req.avatarSpec.takeIf { it.isNotBlank() }
                        val avatar = remember(liveSpec) {
                            liveSpec?.let { ProfileAvatarStore.parseContactAvatarSpec(it) }
                                ?.takeIf { it !is ProfileAvatar.None }
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.card)
                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(scheme.accent.copy(alpha = 0.2f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (avatar != null) {
                                        ProfileAvatarView(
                                            avatar = avatar,
                                            displayName = req.displayName,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    } else {
                                        Text(
                                            text = req.displayName.take(1).uppercase(),
                                            color = scheme.accent,
                                            fontSize = 17.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = req.displayName,
                                        color = scheme.textPrimary,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = if (isRu) "хочет вступить в группу" else "requested to join",
                                        color = scheme.textSecondary,
                                        fontSize = 12.sp
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(CircleShape)
                                        .background(scheme.surface)
                                        .border(0.6.dp, scheme.cardBorder, CircleShape)
                                        .clickable(enabled = busyId != req.publicId) {
                                            if (busyId != null) return@clickable
                                            busyId = req.publicId
                                            scope.launch {
                                                GroupRemoteApi.decideJoinRequest(context, group.groupId, req.publicId, approve = false)
                                                    .onSuccess { DbGroupRepository.upsertFromServerSnapshot(it) }
                                                    .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_SHORT).show() }
                                                busyId = null
                                            }
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = if (isRu) "Отклонить" else "Decline",
                                        tint = scheme.textSecondary,
                                        modifier = Modifier.size(19.dp)
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(CircleShape)
                                        .background(scheme.accent)
                                        .clickable(enabled = busyId != req.publicId) {
                                            if (busyId != null) return@clickable
                                            busyId = req.publicId
                                            scope.launch {
                                                GroupRemoteApi.decideJoinRequest(context, group.groupId, req.publicId, approve = true)
                                                    .onSuccess { DbGroupRepository.upsertFromServerSnapshot(it) }
                                                    .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_SHORT).show() }
                                                busyId = null
                                            }
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = if (isRu) "Принять" else "Approve",
                                        tint = scheme.onAccent,
                                        modifier = Modifier.size(19.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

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
                            contentDescription = null,
                            tint = scheme.textPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = if (isRu) "Заявки на вступление" else "Join Requests",
                        color = scheme.textPrimary,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
