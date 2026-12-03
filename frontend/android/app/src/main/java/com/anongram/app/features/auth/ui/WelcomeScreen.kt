package com.anongram.app.features.auth.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.anongram.app.features.auth.ui.welcome.WelcomeScreen as WelcomeScreenImpl

@Composable
fun WelcomeScreen(
    onStartRegistration: () -> Unit,
    onOpenLogin: () -> Unit,
    modifier: Modifier = Modifier
) {
    WelcomeScreenImpl(
        onStartRegistration = onStartRegistration,
        onOpenLogin = onOpenLogin,
        modifier = modifier
    )
}
