package com.anongram.app.features.auth.ui.registration

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.auth.i18n.AuthI18n
import com.anongram.app.features.auth.ui.components.ChatPillTextField
import com.anongram.app.features.auth.ui.components.CleanCapsuleButton

/**
 * Шаг 2: Обязательный пароль аккаунта (любые символы и любой язык без пробелов, минимум 6 символов).
 * Кнопка «Пропустить» удалена — пароль обязателен для надёжного входа; заголовок находится в шапке.
 */
@Composable
fun RegPasswordStepScreen(
    initialPassword: String,
    onContinue: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val strings = AuthI18n.current
    val errorColor = MaterialTheme.colorScheme.error

    var password by rememberSaveable { mutableStateOf(initialPassword) }
    var confirm by rememberSaveable { mutableStateOf(initialPassword) }
    var showPassword by rememberSaveable { mutableStateOf(false) }

    val hasWhitespace = password.any { it.isWhitespace() || it == '\n' || it == '\r' } ||
        confirm.any { it.isWhitespace() || it == '\n' || it == '\r' }
    val tooShort = password.isNotEmpty() && password.length < 6
    val mismatch = confirm.isNotEmpty() && password != confirm
    val isValid = password.length >= 6 && !hasWhitespace && password == confirm

    val errorHint = when {
        hasWhitespace -> strings.passwordWhitespaceError
        tooShort -> strings.passwordTooShortError
        mismatch -> strings.passwordMismatchError
        else -> null
    }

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
                text = strings.passwordStepDesc,
                color = scheme.textSecondary,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(28.dp))

            ChatPillTextField(
                value = password,
                onValueChange = { raw -> password = raw },
                placeholder = strings.passwordInputPlaceholder,
                isError = hasWhitespace || tooShort,
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Next,
                    autoCorrectEnabled = false
                ),
                trailing = {
                    IconButton(
                        onClick = { showPassword = !showPassword },
                        modifier = Modifier.size(38.dp)
                    ) {
                        Icon(
                            imageVector = if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = if (showPassword) strings.passwordHideDesc else strings.passwordShowDesc,
                            tint = scheme.textSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            )

            Spacer(modifier = Modifier.height(14.dp))

            ChatPillTextField(
                value = confirm,
                onValueChange = { raw -> confirm = raw },
                placeholder = strings.passwordConfirmPlaceholder,
                isError = hasWhitespace || mismatch,
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Done,
                    autoCorrectEnabled = false
                ),
                keyboardActions = KeyboardActions(
                    onDone = { if (isValid) onContinue(password) }
                )
            )

            if (errorHint != null) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = errorHint,
                    color = errorColor,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp)
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            CleanCapsuleButton(
                text = strings.passwordContinueButton,
                onClick = { onContinue(password) },
                enabled = isValid
            )
        }
    }
}
