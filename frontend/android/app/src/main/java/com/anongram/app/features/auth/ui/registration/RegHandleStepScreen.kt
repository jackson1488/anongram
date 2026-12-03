package com.anongram.app.features.auth.ui.registration

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.auth.domain.validation.HandleValidationError
import com.anongram.app.features.auth.i18n.AuthI18n
import com.anongram.app.features.auth.registration.HandleCheckUiState
import com.anongram.app.features.auth.ui.components.ChatPillTextField
import com.anongram.app.features.auth.ui.components.CleanCapsuleButton
import com.anongram.app.features.auth.ui.components.CleanOutlinedCapsuleButton

/**
 * Шаг 1 регистрации: Никнейм (заголовок «Придумайте никнейм» находится в единой размытой шапке).
 */
@Composable
fun RegHandleStepScreen(
    handleInput: String,
    handleCheck: HandleCheckUiState,
    onHandleChange: (String) -> Unit,
    onContinue: () -> Unit,
    onSkip: () -> Unit,
    onGoToLogin: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val strings = AuthI18n.current
    val errorColor = MaterialTheme.colorScheme.error

    val canContinueWithHandle = handleCheck is HandleCheckUiState.ValidAvailable
    val hasError = handleCheck is HandleCheckUiState.Invalid || handleCheck is HandleCheckUiState.Taken

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = strings.handleStepCaption,
                color = scheme.textSecondary,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(28.dp))

            ChatPillTextField(
                value = handleInput,
                onValueChange = onHandleChange,
                placeholder = strings.handleStepInputPlaceholder,
                isError = hasError,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onDone = { if (canContinueWithHandle) onContinue() }
                ),
                trailing = if (handleCheck is HandleCheckUiState.Checking) {
                    {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .padding(end = 10.dp)
                                .size(18.dp),
                            strokeWidth = 2.dp,
                            color = scheme.accent
                        )
                    }
                } else {
                    null
                }
            )

            Spacer(modifier = Modifier.height(10.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(24.dp)
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                androidx.compose.animation.AnimatedVisibility(
                    visible = handleCheck !is HandleCheckUiState.Idle,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val (statusText, statusColor) = when (handleCheck) {
                            is HandleCheckUiState.Checking -> strings.handleChecking to scheme.textSecondary
                            is HandleCheckUiState.ValidAvailable -> {
                                val label = if (handleCheck.offlineFallback) {
                                    "${strings.handleAvailableOffline} (@${handleCheck.normalized})"
                                } else {
                                    "${strings.handleAvailable}: @${handleCheck.normalized}"
                                }
                                label to scheme.accent
                            }
                            is HandleCheckUiState.Taken -> strings.handleTaken to errorColor
                            is HandleCheckUiState.Invalid -> {
                                val msg = when (handleCheck.error) {
                                    HandleValidationError.TOO_SHORT -> strings.handleErrTooShort
                                    HandleValidationError.TOO_LONG -> strings.handleErrTooLong
                                    HandleValidationError.CONTAINS_WHITESPACE -> strings.handleErrWhitespace
                                    HandleValidationError.CONTAINS_AT_SIGN -> strings.handleErrAtSign
                                    HandleValidationError.CONTAINS_FORBIDDEN_CHAR -> strings.handleErrForbidden
                                    else -> strings.handleErrInvalidChar
                                }
                                msg to errorColor
                            }
                            HandleCheckUiState.Idle -> "" to scheme.textSecondary
                        }
                        Text(
                            text = statusText,
                            color = statusColor,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            CleanCapsuleButton(
                text = strings.handleContinueButton,
                onClick = onContinue,
                enabled = canContinueWithHandle
            )

            Spacer(modifier = Modifier.height(10.dp))

            CleanOutlinedCapsuleButton(
                text = strings.handleSkipButton,
                onClick = onSkip
            )

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = strings.handleAlreadyHaveAccount,
                color = scheme.accent,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clip(RoundedCornerShape(18.dp))
                    .clickable(onClick = onGoToLogin)
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            )
        }
    }
}
