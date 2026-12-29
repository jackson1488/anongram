package com.anongram.app.core.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.view.Window
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.platform.LocalContext

private data class SecureWindowRequest(
    val initiallySecure: Boolean,
    val count: Int,
    val blurCount: Int
)

private val secureWindows = mutableStateMapOf<Window, SecureWindowRequest>()

internal fun isSecureContentVisible(window: Window): Boolean = window in secureWindows

internal fun shouldBlurSecureContent(window: Window): Boolean =
    secureWindows[window]?.let { it.blurCount == it.count } == true

@Composable
internal fun SecureWindowCapture(enabled: Boolean, blurOnBackground: Boolean = false) {
    val context = LocalContext.current
    val window = remember(context) { context.findWindow() }
    DisposableEffect(window, enabled, blurOnBackground) {
        if (!enabled || window == null) return@DisposableEffect onDispose {}
        val blurCount = if (blurOnBackground) 1 else 0
        val existing = secureWindows[window]
        if (existing == null) {
            secureWindows[window] = SecureWindowRequest(
                initiallySecure = (window.attributes.flags and FLAG_SECURE) != 0,
                count = 1,
                blurCount = blurCount
            )
            window.addFlags(FLAG_SECURE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.findActivity()?.setRecentsScreenshotEnabled(false)
            }
        } else {
            secureWindows[window] = existing.copy(count = existing.count + 1, blurCount = existing.blurCount + blurCount)
        }

        onDispose {
            val request = secureWindows.getValue(window)
            if (request.count == 1) {
                secureWindows.remove(window)
                if (!request.initiallySecure) window.clearFlags(FLAG_SECURE)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.findActivity()?.setRecentsScreenshotEnabled(true)
                }
            } else {
                secureWindows[window] = request.copy(count = request.count - 1, blurCount = request.blurCount - blurCount)
            }
        }
    }
}

private fun Context.findWindow(): Window? = findActivity()?.window

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> if (baseContext === this) null else baseContext.findActivity()
    else -> null
}
