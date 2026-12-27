package com.anongram.app.core.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.Window
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

private data class SecureWindowRequest(val initiallySecure: Boolean, var count: Int = 1)
private val secureWindows = mutableMapOf<Window, SecureWindowRequest>()

@Composable
internal fun SecureWindowCapture(enabled: Boolean) {
    val context = LocalContext.current
    val window = remember(context) { context.findWindow() }
    DisposableEffect(window, enabled) {
        if (!enabled || window == null) return@DisposableEffect onDispose {}
        val existing = secureWindows[window]
        if (existing == null) {
            secureWindows[window] = SecureWindowRequest((window.attributes.flags and FLAG_SECURE) != 0)
            window.addFlags(FLAG_SECURE)
        } else {
            existing.count++
        }

        onDispose {
            val request = secureWindows.getValue(window)
            request.count--
            if (request.count == 0) {
                secureWindows.remove(window)
                if (!request.initiallySecure) window.clearFlags(FLAG_SECURE)
            }
        }
    }
}

private tailrec fun Context.findWindow(): Window? = when (this) {
    is Activity -> window
    is ContextWrapper -> if (baseContext === this) null else baseContext.findWindow()
    else -> null
}
