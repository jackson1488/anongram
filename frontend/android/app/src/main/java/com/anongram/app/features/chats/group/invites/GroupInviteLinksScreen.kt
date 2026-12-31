package com.anongram.app.features.chats.group.invites

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramGlassHeaderColumn
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.chats.group.domain.GroupDetailsUi
import com.anongram.app.features.chats.group.domain.GroupInviteLinkUi
import com.anongram.app.features.chats.group.i18n.GroupI18n
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import com.anongram.app.features.settings.common.ui.settingsGlassPill
import com.anongram.app.features.settings.qr.ui.components.QrCodeCard
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

/**
 * Экран «Пригласительные ссылки» (по референсу):
 * - Иллюстрация + пояснение;
 * - Карточка основной ссылки с меню `⋮` (`Получить QR-код`, `Сбросить ссылку`) и кнопками `Скопировать` / `Поделиться`;
 * - Кнопка `+ Создать ссылку` + список дополнительных ссылок;
 * - Bottom sheet с QR-кодом (переиспользование [QrCodeCard]).
 */
@Composable
fun GroupInviteLinksScreen(
    group: GroupDetailsUi,
    onResetPrimaryLink: (() -> Unit)?,
    onOpenCreateLink: () -> Unit,
    onRevokeLink: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = GroupI18n.current
    val animState by AnimationsSettingsStore.state.collectAsState()
    val glassBlurEnabled = animState.glassBlurEnabled
    val hazeState = remember { HazeState() }
    val listState = rememberLazyListState()
    val headerScrollFraction by remember {
        androidx.compose.runtime.derivedStateOf {
            if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 8) 1f else 0f
        }
    }

    val primaryLink = group.inviteLinks.firstOrNull { it.isPrimary } ?: group.inviteLinks.firstOrNull()
    val additionalLinks = remember(group.inviteLinks) {
        group.inviteLinks.filter { !it.isPrimary }
    }

    var primaryMenuExpanded by remember { mutableStateOf(false) }
    var qrForLink by remember { mutableStateOf<GroupInviteLinkUi?>(null) }
    var detailsForLink by remember { mutableStateOf<GroupInviteLinkUi?>(null) }

    fun copyUrl(url: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("invite_link",
            com.anongram.app.features.chats.group.crypto.GroupTrustedInvite.forSharing(context, group, url)))
        Toast.makeText(context, strings.copiedToast, Toast.LENGTH_SHORT).show()
    }

    fun shareUrl(url: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, com.anongram.app.features.chats.group.crypto.GroupTrustedInvite.forSharing(context, group, url))
        }
        runCatching { context.startActivity(Intent.createChooser(intent, strings.share)) }
    }

    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    AnonGramScreenSurface(applySystemBarsPadding = false, modifier = modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = statusBarTop + 88.dp, bottom = 44.dp, start = 14.dp, end = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Верхняя анимированная Telegram-style сцена + подпись
                item(key = "hero_caption") {
                    val inf = rememberInfiniteTransition(label = "invite_hero")
                    val bobOffset by inf.animateFloat(
                        initialValue = -5f,
                        targetValue = 5f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(1800),
                            repeatMode = RepeatMode.Reverse
                        ),
                        label = "bob"
                    )
                    val ringAngle by inf.animateFloat(
                        initialValue = 0f,
                        targetValue = 360f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(5400, easing = LinearEasing),
                            repeatMode = RepeatMode.Restart
                        ),
                        label = "ring"
                    )
                    val pulse by inf.animateFloat(
                        initialValue = 0.88f,
                        targetValue = 1.08f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(1400),
                            repeatMode = RepeatMode.Reverse
                        ),
                        label = "pulse"
                    )

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .size(96.dp)
                                .graphicsLayer { translationY = bobOffset },
                            contentAlignment = Alignment.Center
                        ) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val c = Offset(size.width / 2f, size.height / 2f)
                                drawCircle(
                                    color = scheme.accent.copy(alpha = 0.14f),
                                    radius = (size.minDimension / 2f) * pulse
                                )
                                drawArc(
                                    brush = Brush.sweepGradient(
                                        colors = listOf(
                                            scheme.accent,
                                            scheme.accent.copy(alpha = 0.15f),
                                            scheme.accent
                                        )
                                    ),
                                    startAngle = ringAngle,
                                    sweepAngle = 240f,
                                    useCenter = false,
                                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                                )
                                // Орбитальные искорки
                                val rad = Math.toRadians(ringAngle.toDouble())
                                val orbitR = size.minDimension * 0.44f
                                drawCircle(
                                    color = scheme.accent,
                                    radius = 3.5.dp.toPx(),
                                    center = Offset(
                                        x = c.x + (orbitR * kotlin.math.cos(rad)).toFloat(),
                                        y = c.y + (orbitR * kotlin.math.sin(rad)).toFloat()
                                    )
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(70.dp)
                                    .clip(CircleShape)
                                    .background(scheme.accent.copy(alpha = 0.20f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Link,
                                    contentDescription = null,
                                    tint = scheme.accent,
                                    modifier = Modifier
                                        .size(34.dp)
                                        .graphicsLayer {
                                            rotationZ = -20f + bobOffset * 1.4f
                                        }
                                )
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = strings.inviteLinksCaption,
                            color = scheme.textSecondary,
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 20.dp)
                        )
                    }
                }

                // Карточка основной ссылки
                if (primaryLink != null) {
                    item(key = "primary_link_card") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.card)
                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                                .padding(16.dp)
                        ) {
                            Text(
                                text = strings.inviteLinkCardTitle,
                                color = scheme.accent,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.height(12.dp))

                            Box(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(scheme.surface)
                                        .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(16.dp))
                                        .clickable { detailsForLink = primaryLink }
                                        .padding(start = 14.dp, end = 6.dp, top = 11.dp, bottom = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = primaryLink.url,
                                        color = scheme.textPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Box(
                                        modifier = Modifier
                                            .size(32.dp)
                                            .clip(CircleShape)
                                            .clickable { qrForLink = primaryLink },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.QrCode2,
                                            contentDescription = strings.getQrCode,
                                            tint = scheme.accent,
                                            modifier = Modifier.size(19.dp)
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .size(32.dp)
                                            .clip(CircleShape)
                                            .clickable { primaryMenuExpanded = true },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.MoreVert,
                                            contentDescription = null,
                                            tint = scheme.textSecondary,
                                            modifier = Modifier.size(19.dp)
                                        )
                                    }
                                }

                                DropdownMenu(
                                    expanded = primaryMenuExpanded,
                                    onDismissRequest = { primaryMenuExpanded = false },
                                    containerColor = scheme.card,
                                    shape = RoundedCornerShape(16.dp)
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(strings.getQrCode, color = scheme.textPrimary) },
                                        leadingIcon = {
                                            Icon(Icons.Outlined.QrCode2, null, tint = scheme.textPrimary, modifier = Modifier.size(20.dp))
                                        },
                                        onClick = {
                                            primaryMenuExpanded = false
                                            qrForLink = primaryLink
                                        }
                                    )
                                    if (onResetPrimaryLink != null) {
                                        DropdownMenuItem(
                                            text = { Text(strings.resetLink, color = MaterialTheme.colorScheme.error) },
                                            leadingIcon = {
                                                Icon(Icons.Outlined.DeleteOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
                                            },
                                            onClick = {
                                                primaryMenuExpanded = false
                                                onResetPrimaryLink()
                                            }
                                        )
                                    }
                                }
                            }

                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = "${strings.inviteJoinedCount(primaryLink.usesCount)} • ${strings.invitePermanentLabel}",
                                color = scheme.textSecondary,
                                fontSize = 12.sp,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { detailsForLink = primaryLink }
                                    .padding(vertical = 2.dp)
                            )
                            Spacer(Modifier.height(10.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(44.dp)
                                        .clip(RoundedCornerShape(22.dp))
                                        .background(scheme.accent)
                                        .clickable { copyUrl(primaryLink.url) },
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.ContentCopy,
                                        contentDescription = null,
                                        tint = scheme.onAccent,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = strings.copy,
                                        color = scheme.onAccent,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }

                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(44.dp)
                                        .clip(RoundedCornerShape(22.dp))
                                        .background(scheme.accent)
                                        .clickable { shareUrl(primaryLink.url) },
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Share,
                                        contentDescription = null,
                                        tint = scheme.onAccent,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = strings.share,
                                        color = scheme.onAccent,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }

                // Кнопка «+ Создать ссылку»
                item(key = "create_link_card") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.card)
                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                                .clickable(onClick = onOpenCreateLink)
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(26.dp)
                                    .clip(CircleShape)
                                    .background(scheme.accent),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = null,
                                    tint = scheme.onAccent,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Spacer(Modifier.width(14.dp))
                            Text(
                                text = strings.createLink,
                                color = scheme.accent,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        Text(
                            text = strings.createLinkFooter,
                            color = scheme.textSecondary,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            modifier = Modifier.padding(horizontal = 10.dp)
                        )
                    }
                }

                // Дополнительные ссылки
                if (additionalLinks.isNotEmpty()) {
                    item(key = "additional_links") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.card)
                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                        ) {
                            Text(
                                text = strings.additionalLinksHeader,
                                color = scheme.accent,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 6.dp)
                            )
                            additionalLinks.forEachIndexed { idx, link ->
                                val nowSec = System.currentTimeMillis() / 1000L
                                val isExpired = link.expireSeconds != null && link.expireSeconds > 0L && nowSec > link.expireSeconds
                                val isLimitReached = link.usageLimit != null && link.usageLimit > 0 && link.usesCount >= link.usageLimit
                                val statusMeta = buildString {
                                    append(strings.inviteJoinedCount(link.usesCount))
                                    when {
                                        link.isRevoked -> append(" • ${strings.linkRevokedLabel}")
                                        isExpired -> append(" • ${strings.inviteExpiredStatus}")
                                        isLimitReached -> append(" • ${strings.inviteLimitReachedStatus}")
                                        link.expireSeconds != null && link.expireSeconds > 0L -> {
                                            val remSec = (link.expireSeconds - nowSec).coerceAtLeast(0L)
                                            val remLabel = when {
                                                remSec >= 86400L -> "${remSec / 86400L}d"
                                                remSec >= 3600L -> "${remSec / 3600L}h"
                                                else -> "${(remSec / 60L).coerceAtLeast(1L)}m"
                                            }
                                            append(" • ${strings.inviteRemainingPrefix} $remLabel")
                                        }
                                    }
                                    if (link.usageLimit != null && link.usageLimit > 0 && !isLimitReached) {
                                        val left = (link.usageLimit - link.usesCount).coerceAtLeast(0)
                                        append(" • $left ${strings.inviteUsesLeftSuffix}")
                                    }
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { detailsForLink = link }
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = link.label.ifBlank { link.url },
                                            color = if (link.isRevoked || isExpired || isLimitReached) scheme.textMuted else scheme.textPrimary,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = statusMeta,
                                            color = if (isExpired || isLimitReached) MaterialTheme.colorScheme.error else scheme.textSecondary,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (!link.isRevoked) {
                                        Icon(
                                            imageVector = Icons.Outlined.QrCode2,
                                            contentDescription = strings.getQrCode,
                                            tint = scheme.textSecondary,
                                            modifier = Modifier
                                                .size(22.dp)
                                                .clickable { qrForLink = link }
                                        )
                                        Spacer(Modifier.width(12.dp))
                                        Icon(
                                            imageVector = Icons.Outlined.DeleteOutline,
                                            contentDescription = strings.revokeLink,
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier
                                                .size(22.dp)
                                                .clickable { onRevokeLink(link.id) }
                                        )
                                    }
                                }
                                if (idx < additionalLinks.lastIndex) {
                                    HorizontalDivider(color = scheme.divider, thickness = 0.5.dp, modifier = Modifier.padding(horizontal = 16.dp))
                                }
                            }
                        }
                    }
                }
            }

            // Чистая шапка без бесшовного блюра
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .safeStatusBarPadding()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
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
                Spacer(Modifier.width(12.dp))
                Text(
                    text = strings.inviteLinksTitle,
                    color = scheme.textPrimary,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            // Bottom sheet с QR-кодом ссылки-приглашения (наследование QrCodeCard)
            qrForLink?.let { link ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(30f)
                        .background(Color.Black.copy(alpha = 0.55f))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { qrForLink = null }
                        ),
                    contentAlignment = Alignment.BottomCenter
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
                            .background(scheme.surface)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {}
                            )
                            .safeNavigationBarPadding()
                            .padding(horizontal = 20.dp, vertical = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = strings.qrCodeTitle,
                            color = scheme.textPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.align(Alignment.Start)
                        )
                        Spacer(Modifier.height(16.dp))
                        QrCodeCard(
                            handleText = group.title,
                            qrPayload = remember(group, link.url) {
                                com.anongram.app.features.chats.group.crypto.GroupTrustedInvite.forSharing(context, group, link.url)
                            },
                            qrColor = scheme.accent
                        )
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = strings.qrCodeCaption,
                            color = scheme.textSecondary,
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center,
                            lineHeight = 18.sp
                        )
                        Spacer(Modifier.height(16.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .clip(RoundedCornerShape(24.dp))
                                .background(scheme.accent)
                                .clickable { shareUrl(link.url) },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = strings.share,
                                color = scheme.onAccent,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }

            detailsForLink?.let { link ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(29f)
                        .background(Color.Black.copy(alpha = 0.55f))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { detailsForLink = null }
                        ),
                    contentAlignment = Alignment.BottomCenter
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
                            .background(scheme.surface)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {}
                            )
                            .safeNavigationBarPadding()
                            .padding(horizontal = 20.dp, vertical = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = link.label.ifBlank { strings.inviteLinkInfoTitle },
                            color = scheme.textPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = link.url,
                            color = scheme.accent,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable { copyUrl(link.url) }
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(42.dp)
                                    .clip(RoundedCornerShape(21.dp))
                                    .background(scheme.accent)
                                    .clickable { copyUrl(link.url) },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(strings.copy, color = scheme.onAccent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(42.dp)
                                    .clip(RoundedCornerShape(21.dp))
                                    .background(scheme.card)
                                    .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(21.dp))
                                    .clickable {
                                        detailsForLink = null
                                        qrForLink = link
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(strings.getQrCode, color = scheme.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        Text(
                            text = "${strings.inviteJoinedUsersHeader} (${link.usesCount})",
                            color = scheme.accent,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (link.joinedUsers.isEmpty()) {
                            Text(
                                text = strings.inviteNoJoinedYet,
                                color = scheme.textSecondary,
                                fontSize = 13.sp
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                link.joinedUsers.take(15).forEach { ju ->
                                    val av = remember(ju.avatarSpec) {
                                        ju.avatarSpec.takeIf { it.isNotBlank() }
                                            ?.let { com.anongram.app.features.profile.avatar.ProfileAvatarStore.parseContactAvatarSpec(it) }
                                            ?.takeIf { it !is com.anongram.app.features.profile.avatar.ProfileAvatar.None }
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(34.dp)
                                                .clip(CircleShape)
                                                .background(scheme.accent.copy(alpha = 0.22f)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (av != null) {
                                                com.anongram.app.features.profile.avatar.ProfileAvatarView(
                                                    avatar = av,
                                                    displayName = ju.displayName,
                                                    modifier = Modifier.fillMaxSize()
                                                )
                                            } else {
                                                Text(
                                                    text = ju.displayName.take(1).uppercase().ifBlank { "?" },
                                                    color = scheme.accent,
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                        }
                                        Spacer(Modifier.width(10.dp))
                                        Text(
                                            text = ju.displayName,
                                            color = scheme.textPrimary,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
