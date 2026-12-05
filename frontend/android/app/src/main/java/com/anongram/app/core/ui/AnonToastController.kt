package com.anongram.app.core.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

enum class AnonToastKind {
    INFO,
    SUCCESS,
    ERROR
}

data class AnonToastMessage(
    val id: Long,
    val text: String,
    val kind: AnonToastKind,
    val durationMs: Long
)

/**
 * Единый кастомный плавающий Toast AnonGram (в цветах активной темы),
 * заменяющий системный android.widget.Toast на всех экранах и шитах.
 */
object AnonToastController {
    private val seq = AtomicLong(0L)
    private val _current = MutableStateFlow<AnonToastMessage?>(null)
    val current: StateFlow<AnonToastMessage?> = _current.asStateFlow()

    fun show(
        message: String,
        isLong: Boolean = false,
        kind: AnonToastKind? = null
    ) {
        val clean = message.trim()
        if (clean.isEmpty()) return
        val resolvedKind = kind ?: inferKind(clean)
        val duration = if (isLong) 3_600L else 2_300L
        _current.value = AnonToastMessage(
            id = seq.incrementAndGet(),
            text = clean,
            kind = resolvedKind,
            durationMs = duration
        )
    }

    fun dismiss(id: Long? = null) {
        val cur = _current.value ?: return
        if (id == null || cur.id == id) {
            _current.value = null
        }
    }

    private fun inferKind(msg: String): AnonToastKind {
        val lower = msg.lowercase()
        return when {
            lower.contains("ошиб") ||
                lower.contains("не удал") ||
                lower.contains("неверн") ||
                lower.contains("запрещ") ||
                lower.contains("таймаут") ||
                lower.contains("отклон") ||
                lower.contains("error") ||
                lower.contains("failed") ||
                lower.contains("invalid") ||
                lower.contains("rejected") ||
                lower.contains("timeout") ||
                lower.contains("unavailable") -> AnonToastKind.ERROR

            lower.contains("успеш") ||
                lower.contains("сохран") ||
                lower.contains("скопир") ||
                lower.contains("добавлен") ||
                lower.contains("готов") ||
                lower.contains("заверш") ||
                lower.contains("примен") ||
                lower.contains("удален") ||
                lower.contains("удалён") ||
                lower.contains("saved") ||
                lower.contains("copied") ||
                lower.contains("added") ||
                lower.contains("done") ||
                lower.contains("applied") ||
                lower.contains("success") -> AnonToastKind.SUCCESS

            else -> AnonToastKind.INFO
        }
    }
}

@Composable
fun AnonToastHost(
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val currentToast by AnonToastController.current.collectAsState()

    LaunchedEffect(currentToast?.id) {
        val toast = currentToast ?: return@LaunchedEffect
        delay(toast.durationMs)
        AnonToastController.dismiss(toast.id)
    }

    Box(modifier = modifier.fillMaxWidth()) {
        AnimatedVisibility(
            visible = currentToast != null,
            enter = slideInVertically(
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.85f),
                initialOffsetY = { -it }
            ) + fadeIn(),
            exit = slideOutVertically(
                targetOffsetY = { -it }
            ) + fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .safeStatusBarPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
        currentToast?.let { toast ->
            val iconColor = when (toast.kind) {
                AnonToastKind.ERROR -> MaterialTheme.colorScheme.error
                AnonToastKind.SUCCESS -> scheme.accent
                AnonToastKind.INFO -> scheme.accent
            }
            val icon = when (toast.kind) {
                AnonToastKind.ERROR -> Icons.Rounded.ErrorOutline
                AnonToastKind.SUCCESS -> Icons.Rounded.Check
                AnonToastKind.INFO -> Icons.Rounded.Info
            }

            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Row(
                    modifier = Modifier
                        .widthIn(min = 160.dp, max = 380.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(scheme.islandBg)
                        .border(0.9.dp, scheme.islandBorder, RoundedCornerShape(24.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            AnonToastController.dismiss(toast.id)
                        }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(iconColor.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = iconColor,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Text(
                        text = toast.text,
                        color = scheme.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
            }
        }
    }
    }
}
