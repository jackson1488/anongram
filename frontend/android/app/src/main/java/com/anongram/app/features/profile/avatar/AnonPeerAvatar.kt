package com.anongram.app.features.profile.avatar

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme

/**
 * Универсальный рендерер аватарки собеседника (по `avatarUri`/`avatarSpec`,
 * локальному ресурсу `avatarResId` или монограмме-заглушке).
 */
@Composable
fun AnonPeerAvatarContent(
    title: String,
    avatarUri: String? = null,
    avatarResId: Int? = null,
    monogram: String? = null,
    monogramFontSize: TextUnit = 15.sp,
    emojiFontSize: TextUnit = 20.sp,
    textColor: Color = LocalAnonGramScheme.current.textPrimary,
    fallbackIcon: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val cleanUri = avatarUri?.trim()?.takeIf { it.isNotBlank() && !it.equals("null", true) }
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        when {
            cleanUri != null -> {
                val parsed = ProfileAvatarStore.parseContactAvatarSpec(cleanUri)
                ProfileAvatarView(
                    avatar = parsed,
                    displayName = title,
                    monogramFontSize = monogramFontSize,
                    emojiFontSize = emojiFontSize,
                    playVideo = false,
                    modifier = Modifier.fillMaxSize()
                )
            }
            avatarResId != null -> {
                Image(
                    painter = painterResource(id = avatarResId),
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
            fallbackIcon != null -> {
                fallbackIcon()
            }
            else -> {
                val initials = monogram?.takeIf { it.isNotBlank() }
                    ?: title.split(" ")
                        .map { word -> word.filter { it.isLetterOrDigit() } }
                        .filter { it.isNotBlank() }
                        .take(2)
                        .joinToString("") { it.first().uppercase() }
                        .ifBlank { "··" }
                Text(
                    text = initials,
                    color = textColor,
                    fontSize = monogramFontSize,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
