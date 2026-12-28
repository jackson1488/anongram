package com.anongram.app.features.chats.group.profile.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import com.anongram.app.core.theme.GroupProfilePalette
import com.anongram.app.core.theme.LocalAnonGramScheme

@Composable
internal fun GroupProfileBackdrop(colorIndex: Int, modifier: Modifier = Modifier) {
    val colors = GroupProfilePalette.headerColors(colorIndex, LocalAnonGramScheme.current)
    Box(modifier.background(Brush.verticalGradient(listOf(colors.first,colors.second))))
}
