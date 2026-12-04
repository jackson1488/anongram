package com.anongram.app.features.chats.direct.verification.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.features.chats.direct.verification.i18n.VerificationI18n
import com.anongram.app.features.profile.avatar.AnonPeerAvatarContent
import kotlinx.coroutines.delay

/**
 * Единая нижняя карточка (~50% экрана) результата сканирования QR проверки шифрования:
 * - Показывает реальную аватарку собеседника (или монограмму) + его имя;
 * - Проигрывает короткую локальную анимацию проверки -> «Сквозное шифрование подтверждено» / «Код не совпадает»;
 * - Переиспользуется из любого QR-сканера в приложении.
 */
@Composable
fun QrVerificationResultSheet(
    peerPublicId: String = "",
    peerName: String,
    peerAvatarUri: String?,
    safetyNumber60: String,
    isMatched: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = VerificationI18n.current
    var checking by remember(peerName, safetyNumber60) { mutableStateOf(true) }
    var liveAvatarUri by remember(peerPublicId, peerAvatarUri) { mutableStateOf(peerAvatarUri) }

    LaunchedEffect(peerPublicId, peerName, safetyNumber60) {
        checking = true
        if (peerPublicId.isNotBlank()) {
            // 1. Локальный кэш из БД чатов/контактов
            val clean = peerPublicId.trim().lowercase().removePrefix("dm_").removePrefix("p2p_")
            val chatMetaAv = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.anongram.app.core.db.schema.chats.ChatsDbDao.loadAllChatMeta().values
                    .firstOrNull {
                        it.chatId.equals("dm_$clean", ignoreCase = true) ||
                            it.fingerprint.removePrefix("0x").equals(clean, ignoreCase = true)
                    }?.avatarUri
            }
            if (!chatMetaAv.isNullOrBlank()) liveAvatarUri = chatMetaAv
            // 2. Свежая актуальная аватарка с сервера (если есть сеть)
            val remoteMeta = com.anongram.app.features.auth.data.remote.AuthRemoteApi
                .fetchAccountProfileMeta(context, clean).getOrNull()
            if (remoteMeta != null) {
                liveAvatarUri = remoteMeta.avatarSpec.takeIf { it.isNotBlank() && !it.equals("null", true) }
            }
        }
        delay(450L)
        checking = false
    }

    val monogram = remember(peerName) {
        peerName.trim().split(" ").filter { it.isNotBlank() }.take(2)
            .joinToString("") { it.first().uppercase() }.ifBlank { "AG" }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(scheme.background.copy(alpha = 0.54f))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.50f)
                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .background(scheme.card)
                .border(0.8.dp, scheme.islandBorder, RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .clickable(enabled = false) {}
                .safeNavigationBarPadding()
                .padding(horizontal = 24.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Box(
                modifier = Modifier
                    .width(40.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(scheme.divider)
            )

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth()
            ) {
                // Аватарка собеседника + бейдж проверки
                Box(modifier = Modifier.size(84.dp), contentAlignment = Alignment.Center) {
                    Box(
                        modifier = Modifier
                            .size(76.dp)
                            .clip(CircleShape)
                            .background(scheme.surface)
                            .border(1.5.dp, scheme.accent.copy(alpha = 0.6f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        AnonPeerAvatarContent(
                            title = peerName,
                            avatarUri = liveAvatarUri,
                            avatarResId = null,
                            monogram = monogram,
                            monogramFontSize = 24.sp,
                            emojiFontSize = 32.sp,
                            textColor = scheme.textPrimary,
                            modifier = Modifier.size(76.dp)
                        )
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(scheme.accent)
                            .border(2.dp, scheme.card, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        if (checking) {
                            CircularProgressIndicator(
                                color = scheme.onAccent,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(14.dp)
                            )
                        } else {
                            Icon(
                                imageVector = if (isMatched) Icons.Outlined.Lock else Icons.Outlined.WarningAmber,
                                contentDescription = null,
                                tint = scheme.onAccent,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = peerName,
                    color = scheme.textPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(8.dp))

                AnimatedContent(
                    targetState = checking,
                    transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(150)) },
                    label = "qrVerifySheetAnim"
                ) { isChecking ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = when {
                                isChecking -> strings.statusVerifying
                                isMatched -> strings.qrMatchToast
                                else -> strings.qrMismatchToast
                            },
                            color = if (!isChecking && isMatched) scheme.accent else scheme.textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center
                        )
                        if (!isChecking && safetyNumber60.length >= 20) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = safetyNumber60.take(20).chunked(5).joinToString("  ") + " …",
                                color = scheme.textSecondary,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(scheme.accent)
                    .clickable(onClick = onDismiss)
                    .padding(vertical = 13.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = strings.close,
                    color = scheme.onAccent,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}
