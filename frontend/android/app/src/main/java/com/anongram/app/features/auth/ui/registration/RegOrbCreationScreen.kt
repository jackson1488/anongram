package com.anongram.app.features.auth.ui.registration

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.LaunchedEffect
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
 * Финальный шаг регистрации:
 * - Максимально крупный живой OpenGL шейдерный [ShieldOrbView] сверху на весь доступный экран;
 * - Под орбом — статус этапа («Хэшируем...» и т.д.);
 * - В самом низу — крупный процент (`0%..100%`);
 * - При оффлайне/ошибке ниже орба компактно помещается карточка «Продолжить локально» без наслоения на орб.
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
    val hasBottomCard = showOfflineSheet || serverError != null

    // Запрещаем системный «Назад» пока идёт генерация и регистрация
    BackHandler(enabled = isRunning || !hasBottomCard) {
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
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeStatusBarPadding()
                .safeNavigationBarPadding()
                .padding(vertical = 8.dp)
                .animateContentSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // 1. Орб сверху — растягивается максимально на всю ширину и высоту экрана
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                val orbSize = minOf(maxWidth, maxHeight)
                    .coerceAtLeast(if (hasBottomCard) 210.dp else 300.dp)
                ShieldOrbView(
                    size = orbSize,
                    pulseCount = (percent / 8),
                    shaderScale = 0.88f
                )
            }

            // 2. Под орбом — этап генерации («Хэшируем...» и др.) и в самом низу процент
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                KineticAnimatedText(
                    text = phaseLabel,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    color = scheme.textSecondary,
                    textAlign = TextAlign.Center,
                    wordStaggerMs = 40L
                )

                if (!hasBottomCard) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "$percent%",
                        color = scheme.textPrimary,
                        fontSize = 42.sp,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.headlineLarge.copy(
                            fontFeatureSettings = "tnum"
                        )
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                }
            }

            // 3. Компактная адаптивная карточка «Продолжить локально» / ошибка ниже орба — идеально влезает
            AnimatedVisibility(
                visible = hasBottomCard,
                enter = expandVertically(expandFrom = Alignment.Bottom) + fadeIn(),
                exit = shrinkVertically(shrinkTowards = Alignment.Bottom) + fadeOut()
            ) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = scheme.surface,
                    border = BorderStroke(1.dp, scheme.islandBorder),
                    shadowElevation = 14.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 18.dp, vertical = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        if (showOfflineSheet) {
                            Text(
                                text = strings.orbOfflineSheetTitle,
                                color = scheme.textPrimary,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = strings.orbOfflineSheetDesc,
                                color = scheme.textSecondary,
                                fontSize = 12.5.sp,
                                lineHeight = 17.sp,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                            CleanCapsuleButton(
                                text = strings.orbContinueOfflineButton,
                                onClick = onContinueOffline
                            )
                        } else if (serverError != null) {
                            Text(
                                text = strings.orbServerErrorTitle,
                                color = errorColor,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = serverError,
                                color = scheme.textSecondary,
                                fontSize = 12.5.sp,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            CleanCapsuleButton(
                                text = strings.orbEditHandleButton,
                                onClick = onBackToEditHandle
                            )
                            Spacer(modifier = Modifier.height(8.dp))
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
