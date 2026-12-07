package com.anongram.app.core.navigation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Шина входящих системных Deep Links (`anongram://...`), полученных из штатной камеры телефона
 * или внешнего браузера через `Intent.ACTION_VIEW`.
 */
object PendingDeepLinkBus {
    private val _pendingUri = MutableStateFlow<String?>(null)
    val pendingUri: StateFlow<String?> = _pendingUri.asStateFlow()

    fun emit(rawUri: String) {
        val normalized = com.anongram.app.features.qr.domain.UniversalQrRouter
            .normalizeAppLinkToScheme(rawUri)
        if (normalized.isNotBlank() && normalized.startsWith("anongram://", ignoreCase = true)) {
            _pendingUri.value = normalized
        }
    }

    fun consume(): String? {
        val current = _pendingUri.value
        _pendingUri.value = null
        return current
    }
}
