package com.anongram.app.features.auth.ui.registration

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.anongram.app.features.auth.i18n.AuthI18n
import com.anongram.app.features.settings.security.data.PasscodeStore
import com.anongram.app.features.settings.security.ui.components.PasscodeLockOverlay
import com.anongram.app.features.settings.security.ui.components.PasscodeScreenMode

/**
 * Шаг 5 (перед финальным Орбом): буквально наследует [PasscodeLockOverlay]
 * (`PasscodeScreenMode.CREATE`) из модуля безопасности с шейдерным фоном, выбором типа
 * код-пароля и опциональной кнопкой «Пропустить».
 */
@Composable
fun RegAppLockPinStepScreen(
    onPinCreated: () -> Unit,
    onSkip: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val strings = AuthI18n.current

    PasscodeLockOverlay(
        mode = PasscodeScreenMode.CREATE,
        subtitleOverride = strings.appPinStepDesc,
        allowBack = true,
        hasWindowFocus = true,
        onSuccess = onPinCreated,
        onBack = onBack,
        skipActionText = strings.appPinSkipButton,
        onSkip = {
            PasscodeStore.clearPasscode(context)
            onSkip()
        },
        modifier = modifier
    )
}
