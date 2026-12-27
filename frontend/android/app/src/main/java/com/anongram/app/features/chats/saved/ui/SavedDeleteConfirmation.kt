package com.anongram.app.features.chats.saved.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.chats.saved.i18n.SavedI18n
import com.anongram.app.features.chats.tools.i18n.ToolsI18n

enum class SavedDeleteKind { MESSAGE, CLEAR_HISTORY, DELETE_CHAT }

/** Deleting Saved items is always an own-device operation, never a peer-wide deletion. */
@Composable
fun SavedDeleteConfirmation(
    kind: SavedDeleteKind,
    count: Int = 1,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val saved = SavedI18n.current
    val tools = ToolsI18n.current
    val title = when (kind) {
        SavedDeleteKind.MESSAGE -> if (count > 1) tools.deleteMultipleTitle(count) else tools.deleteSingleTitle
        SavedDeleteKind.CLEAR_HISTORY -> saved.clear
        SavedDeleteKind.DELETE_CHAT -> saved.delete
    }
    val warning = if (kind == SavedDeleteKind.MESSAGE) {
        if (count > 1) saved.deleteMessagesWarning else saved.deleteMessageWarning
    } else saved.deleteAllWarning
    val confirm = if (kind == SavedDeleteKind.CLEAR_HISTORY) tools.clear else tools.delete
    val danger = MaterialTheme.colorScheme.error
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            color = scheme.card,
            border = BorderStroke(1.dp, scheme.cardBorder)
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(
                        Modifier.size(38.dp).clip(CircleShape).background(danger.copy(alpha = .12f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (kind == SavedDeleteKind.CLEAR_HISTORY) Icons.Outlined.DeleteSweep else Icons.Outlined.DeleteOutline,
                            contentDescription = null, tint = danger, modifier = Modifier.size(21.dp)
                        )
                    }
                    Text(title, color = scheme.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f))
                }
                Text(warning, color = scheme.textSecondary, fontSize = 14.sp, lineHeight = 20.sp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text(saved.cancel, color = scheme.textSecondary) }
                    TextButton(onClick = onConfirm) { Text(confirm, color = danger, fontWeight = FontWeight.SemiBold) }
                }
            }
        }
    }
}
