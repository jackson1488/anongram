package com.anongram.app.features.chats.group.profile.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.GroupProfilePalette
import com.anongram.app.core.theme.LocalAnonGramScheme

/** The same surface and subtle decorative emoji are used by the editor and the real profile. */
@Composable
internal fun GroupProfileBackdrop(colorIndex: Int, emoji: String, modifier: Modifier = Modifier) {
    val colors = GroupProfilePalette.headerColors(colorIndex, LocalAnonGramScheme.current)
    BoxWithConstraints(modifier.clipToBounds().background(Brush.verticalGradient(listOf(colors.first, colors.second)))) {
        if (emoji.isNotBlank()) {
            val positions = listOf(.07f to .10f, .78f to .10f, .15f to .44f, .85f to .46f,
                .03f to .72f, .69f to .72f, .37f to .02f, .52f to .80f)
            positions.forEachIndexed { index, (x, y) ->
                Text(emoji, fontSize = if (index % 2 == 0) 31.sp else 24.sp,
                    modifier = Modifier.offset(x = maxWidth * x, y = maxHeight * y)
                        .graphicsLayer { alpha = .14f; rotationZ = if (index % 2 == 0) -18f else 18f }
                        .clearAndSetSemantics {})
            }
        }
    }
}
