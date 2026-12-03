package com.anongram.app.features.auth.ui.registration

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.auth.i18n.AuthI18n
import com.anongram.app.features.auth.registration.OrbCeremonyStatus
import com.anongram.app.features.auth.ui.components.CleanCapsuleButton
import com.anongram.app.features.auth.ui.components.CleanOutlinedCapsuleButton
import com.anongram.app.features.auth.ui.components.KineticAnimatedText
import com.anongram.app.features.settings.security.ui.components.ShieldOrbView
import kotlin.math.roundToInt

/**
 * Финальный шаг регистрации: максимально крупный живой OpenGL шейдерный [ShieldOrbView].
 * - Шапка пустая (без заголовка и кнопок);
 * - Сверху над Орбом — процент выполнения (`0%..100%`) и этап генерации;
 * - Во время выполнения церемонии выйти/отменить нельзя;
 * - При отсутствии сети выезжает компактная НЕпрозрачная шторка (до 50%) с кнопкой «Продолжить локально».
 */
@Composable
fun RegOrbCreationScreen(
    progress: Float,
    status: OrbCeremonyStatus,
    onStartOrRetry: () -> Unit,
    onContinueOffline: () -> Unit,
    onBackToEditHandle: () -> Unit,
    onBack: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val strings = AuthI18n.current
    val errorColor = MaterialTheme.colorScheme.error

    val isRunning = status is OrbCeremonyStatus.Running

    val showOfflineSheet = status is OrbCeremonyStatus.OfflineSheet
    val serverError = (status as? OrbCeremonyStatus.ServerRejected)?.message

    // Запрещаем системный «Назад» пока идёт генерация и регистрация
    BackHandler(enabled = isRunning || (!showOfflineSheet && serverError == null)) {
        // Отмена во время генерации ключей заблокирована
    }

    LaunchedEffect(Unit) {
        if (status is OrbCeremonyStatus.Idle) {
            onStartOrRetry()
        }
    }

    val clamped = progress.coerceIn(0f, 1f)
    val percent = (clamped * 100f).roundToInt().coerceIn(0, 100)
    val phaseLabel = when {
        status is OrbCeremonyStatus.Completed -> strings.orbPhaseComplete
        percent < 20 -> strings.orbPhaseEntropy
        percent < 42 -> strings.orbPhaseWords
        percent < 66 -> strings.orbPhaseKeys
        percent < 84 -> strings.orbPhasePublicId
        else -> strings.orbPhaseRegister
    }

    AnonGramScreenSurface(
        applySystemBarsPadding = false,
        modifier = modifier
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val maxSheetHeight = maxHeight * 0.5f

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .safeStatusBarPadding()
                    .safeNavigationBarPadding()
                    .padding(top = 24.dp, bottom = 20.dp, start = 16.dp, end = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                // Сверху (под статус-баром, но БЕЗ шапки): процент + сменяющаяся фраза этапа
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp, bottom = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "$percent%",
                        color = scheme.textPrimary,
                        fontSize = 40.sp,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.headlineLarge.copy(
                            fontFeatureSettings = "tnum"
                        )
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    KineticAnimatedText(
                        text = phaseLabel,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        color = scheme.textSecondary,
                        wordStaggerMs = 40L
                    )
                }

                // По центру: максимально крупный живой OpenGL шейдерный щит AnonGram
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    val orbSize = minOf(maxWidth * 0.96f, maxHeight * 0.92f).coerceAtLeast(240.dp)
                    ShieldOrbView(
                        size = orbSize,
                        pulseCount = (percent / 8)
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))
            }

            // Плавающая НЕпрозрачная шторка снизу (до 50% экрана)
            AnimatedVisibility(
                visible = showOfflineSheet || serverError != null,
                enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
                exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                Surface(
                    shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                    color = scheme.surface,
                    border = BorderStroke(1.dp, scheme.islandBorder),
                    shadowElevation = 18.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = maxSheetHeight)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .safeNavigationBarPadding()
                            .padding(horizontal = 24.dp, vertical = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.14f)
                                .height(4.dp)
                                .clip(CircleShape)
                                .background(scheme.divider)
                        )

                        Spacer(modifier = Modifier.height(16.dp))

                        if (showOfflineSheet) {
                            Text(
                                text = strings.orbOfflineSheetTitle,
                                color = scheme.textPrimary,
                                fontSize = 19.sp,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = strings.orbOfflineSheetDesc,
                                color = scheme.textSecondary,
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(18.dp))
                            CleanCapsuleButton(
                                text = strings.orbContinueOfflineButton,
                                onClick = onContinueOffline
                            )
                        } else if (serverError != null) {
                            Text(
                                text = strings.orbServerErrorTitle,
                                color = errorColor,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = serverError,
                                color = scheme.textSecondary,
                                fontSize = 13.sp,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            CleanCapsuleButton(
                                text = strings.orbEditHandleButton,
                                onClick = onBackToEditHandle
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            CleanOutlinedCapsuleButton(
                                text = strings.orbRetryButton,
                                onClick = onStartOrRetry
                            )
                        }
                    }
                }
            }
        }
    }
}
