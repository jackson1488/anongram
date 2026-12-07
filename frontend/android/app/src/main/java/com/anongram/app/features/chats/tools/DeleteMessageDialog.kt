package com.anongram.app.features.chats.tools

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.anongram.app.core.theme.LocalAnonGramScheme

/**
 * Диалог удаления сообщений (Telegram-style):
 * - Заголовок: «Удалить сообщение» / «Удалить N сообщений»
 * - Пояснение: «Вы точно хотите удалить это сообщение?»
 * - Чекбокс: «Также удалить для {Имя собеседника}»
 * - Кнопки: «Отмена» и «Удалить»
 */
@Composable
internal fun DeleteMessageDialog(
    count: Int,
    peerName: String = "",
    onConfirm: (forEveryone: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var forEveryone by remember { mutableStateOf(false) }
    val scheme = LocalAnonGramScheme.current

    val strings = com.anongram.app.features.chats.tools.i18n.ToolsI18n.current

    BackHandler(onBack = onDismiss)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(50f)
            .background(Color.Black.copy(alpha = 0.52f))
            .imePadding()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss
            ),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(scheme.card)
                .border(1.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
                .padding(20.dp)
        ) {
            Text(
                text = if (count > 1) strings.deleteMultipleTitle(count) else strings.deleteSingleTitle,
                color = scheme.textPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = if (count > 1) strings.deleteMultiplePrompt else strings.deleteSinglePrompt,
                color = scheme.textSecondary,
                fontSize = 14.sp
            )

            Spacer(modifier = Modifier.height(14.dp))

            val checkboxLabel = if (peerName.isNotBlank()) strings.alsoDeleteForPeer(peerName) else strings.alsoDeleteForEveryone
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { forEveryone = !forEveryone }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(
                    checked = forEveryone,
                    onCheckedChange = { forEveryone = it },
                    colors = CheckboxDefaults.colors(
                        checkedColor = scheme.accent,
                        checkmarkColor = scheme.onAccent,
                        uncheckedColor = scheme.textSecondary
                    )
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = checkboxLabel,
                    color = scheme.textPrimary,
                    fontSize = 14.sp
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onDismiss) {
                    Text(text = strings.cancel, color = scheme.textSecondary, fontSize = 14.sp)
                }
                Spacer(modifier = Modifier.width(8.dp))
                TextButton(onClick = { onConfirm(forEveryone) }) {
                    Text(
                        text = strings.delete,
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}
