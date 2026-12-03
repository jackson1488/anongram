package com.anongram.app.features.auth.ui.login

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.auth.i18n.AuthI18n
import com.anongram.app.features.auth.login.AccountLookupUiState
import com.anongram.app.features.auth.login.LoginViewModel
import com.anongram.app.features.auth.ui.components.AuthGlassHeader
import com.anongram.app.features.auth.ui.components.ChatPillTextField
import com.anongram.app.features.auth.ui.components.CleanCapsuleButton
import com.anongram.app.features.auth.ui.components.QrCornerActionButton
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Основной экран входа с единой размытой шапкой [AuthGlassHeader] (без двойных отступов)
 * и угловой кнопкой QR справа сверху.
 */
@Composable
fun LoginScreen(
    loginViewModel: LoginViewModel,
    onOpenQrLogin: () -> Unit,
    onQrAnchorPositioned: (Offset) -> Unit,
    onOpenSeedRecovery: () -> Unit,
    onSuccess: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = AuthI18n.current
    val errorColor = MaterialTheme.colorScheme.error
    val scope = rememberCoroutineScope()
    val state by loginViewModel.state.collectAsState()
    val hazeState = remember { HazeState() }
    val scrollState = rememberScrollState()

    var showPassword by remember { mutableStateOf(false) }

    val keyFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val raw = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    }.getOrNull()
                }
                if (raw.isNullOrBlank() || !loginViewModel.importKeyFileContent(raw)) {
                    Toast.makeText(context, strings.loginLiteInvalidError, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val pwValid = state.passwordInput.length >= 6 &&
        !state.passwordInput.any { it.isWhitespace() || it == '\n' || it == '\r' }
    val canSubmit = state.identifierInput.trim().length >= 2 && pwValid && !state.isSubmittingLite

    AnonGramScreenSurface(
        applySystemBarsPadding = false,
        modifier = modifier
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(state = hazeState)
                    .verticalScroll(scrollState)
                    .safeStatusBarPadding()
                    .safeNavigationBarPadding()
                    .imePadding()
                    .padding(start = 24.dp, end = 24.dp, top = 66.dp, bottom = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Spacer(modifier = Modifier.height(12.dp))

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    ChatPillTextField(
                        value = state.identifierInput,
                        onValueChange = loginViewModel::updateIdentifier,
                        placeholder = strings.loginIdentifierPlaceholder,
                        isError = state.lookupState is AccountLookupUiState.NotFound ||
                            state.lookupState is AccountLookupUiState.Burned,
                        keyboardOptions = KeyboardOptions(
                            imeAction = ImeAction.Next,
                            autoCorrectEnabled = false
                        ),
                        trailing = {
                            Surface(
                                shape = RoundedCornerShape(18.dp),
                                color = scheme.card,
                                border = BorderStroke(1.dp, scheme.islandBorder),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(18.dp))
                                    .clickable {
                                        keyFilePicker.launch(arrayOf("text/plain", "application/octet-stream", "*/*"))
                                    }
                            ) {
                                Text(
                                    text = strings.loginLoadKeyButton,
                                    color = scheme.accent,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                                )
                            }
                        }
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(22.dp)
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        androidx.compose.animation.AnimatedVisibility(
                            visible = state.lookupState !is AccountLookupUiState.Idle,
                            enter = fadeIn(),
                            exit = fadeOut()
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                when (val lk = state.lookupState) {
                                    is AccountLookupUiState.Checking -> {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(13.dp),
                                            strokeWidth = 1.8.dp,
                                            color = scheme.accent
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = strings.loginLookupChecking,
                                            color = scheme.textSecondary,
                                            fontSize = 12.sp
                                        )
                                    }
                                    is AccountLookupUiState.Found -> {
                                        val suffix = lk.handle?.let { " (@$it)" }.orEmpty()
                                        Text(
                                            text = "${strings.loginLookupFound}$suffix",
                                            color = scheme.accent,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                    }
                                    is AccountLookupUiState.NotFound -> {
                                        Text(
                                            text = strings.loginLookupNotFound,
                                            color = errorColor,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                    }
                                    is AccountLookupUiState.Burned -> {
                                        Text(
                                            text = strings.loginLookupBurned,
                                            color = errorColor,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                    }
                                    is AccountLookupUiState.Offline -> {
                                        Text(
                                            text = strings.loginLookupOffline,
                                            color = scheme.textMuted,
                                            fontSize = 12.sp
                                        )
                                    }
                                    AccountLookupUiState.Idle -> Unit
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    ChatPillTextField(
                        value = state.passwordInput,
                        onValueChange = loginViewModel::updatePassword,
                        placeholder = strings.loginPasswordPlaceholder,
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Text,
                            imeAction = ImeAction.Done,
                            autoCorrectEnabled = false
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                if (canSubmit) loginViewModel.submitLiteLogin(onSuccess)
                            }
                        ),
                        trailing = {
                            IconButton(
                                onClick = { showPassword = !showPassword },
                                modifier = Modifier.size(38.dp)
                            ) {
                                Icon(
                                    imageVector = if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = null,
                                    tint = scheme.textSecondary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    )

                    if (state.liteErrorCode != null) {
                        Spacer(modifier = Modifier.height(10.dp))
                        val errMsg = when (state.liteErrorCode) {
                            "lite_recovery_not_configured" -> strings.loginLiteNotConfiguredError
                            "account_burned" -> strings.loginLookupBurned
                            "offline" -> strings.loginLookupOffline
                            else -> strings.loginLiteInvalidError
                        }
                        Text(
                            text = errMsg,
                            color = errorColor,
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center
                        )
                    }

                    Spacer(modifier = Modifier.height(22.dp))

                    if (state.isSubmittingLite) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(32.dp),
                            color = scheme.accent
                        )
                    } else {
                        CleanCapsuleButton(
                            text = strings.loginEnterButton,
                            enabled = canSubmit,
                            onClick = { loginViewModel.submitLiteLogin(onSuccess) }
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Text(
                        text = strings.loginLiteNotice,
                        color = scheme.textMuted,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 20.dp, bottom = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = strings.loginForgotCredentialsPrompt,
                        color = scheme.textMuted,
                        fontSize = 12.sp
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = strings.loginRecoverViaSeedAction,
                        color = scheme.accent,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .clickable(onClick = onOpenSeedRecovery)
                            .padding(horizontal = 14.dp, vertical = 6.dp)
                    )
                }
            }

            AuthGlassHeader(
                title = strings.loginTitle,
                hazeState = hazeState,
                scrollFraction = (scrollState.value / 120f).coerceIn(0f, 1f),
                onBack = onBack,
                trailing = {
                    QrCornerActionButton(
                        onOpenQrLogin = onOpenQrLogin,
                        onAnchorPositioned = onQrAnchorPositioned
                    )
                },
                modifier = Modifier.align(Alignment.TopCenter)
            )
        }
    }
}
