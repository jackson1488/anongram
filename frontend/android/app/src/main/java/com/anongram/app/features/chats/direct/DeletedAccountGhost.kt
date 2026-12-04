package com.anongram.app.features.chats.direct

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.dp
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.theme.LocalAnonGramScheme

object DeletedAccountI18n {
    val deletedAccountLabel: String
        @Composable
        get() {
            val lang by LanguageSettingsStore.language.collectAsState()
            return if (lang == AppLanguage.EN) "Deleted Account" else "Удалённый аккаунт"
        }
}

/**
 * Аккуратная минималистичная иконка призрака вместо аватара для удалённого аккаунта
 * (строго в токенах `LocalAnonGramScheme.current`, без захардкоженных цветов).
 */
@Composable
fun DeletedAccountGhostAvatar(modifier: Modifier = Modifier) {
    val scheme = LocalAnonGramScheme.current
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(scheme.card)
            .border(0.8.dp, scheme.islandBorder, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize(0.58f)) {
            val w = size.width
            val h = size.height
            val bodyColor = scheme.textSecondary.copy(alpha = 0.85f)
            val eyeColor = scheme.card

            val path = Path().apply {
                moveTo(w * 0.16f, h * 0.88f)
                lineTo(w * 0.16f, h * 0.44f)
                cubicTo(w * 0.16f, h * 0.12f, w * 0.84f, h * 0.12f, w * 0.84f, h * 0.44f)
                lineTo(w * 0.84f, h * 0.88f)
                lineTo(w * 0.68f, h * 0.76f)
                lineTo(w * 0.50f, h * 0.88f)
                lineTo(w * 0.32f, h * 0.76f)
                close()
            }
            drawPath(path = path, color = bodyColor)

            // Глаза призрака
            val eyeR = w * 0.068f
            drawCircle(color = eyeColor, radius = eyeR, center = Offset(w * 0.38f, h * 0.44f))
            drawCircle(color = eyeColor, radius = eyeR, center = Offset(w * 0.62f, h * 0.44f))
        }
    }
}
