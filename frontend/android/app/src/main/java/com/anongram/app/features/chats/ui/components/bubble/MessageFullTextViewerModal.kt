package com.anongram.app.features.chats.ui.components.bubble

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.anongram.app.features.chats.input.banner.ChatActionBannerBus
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.timeLabel

/**
 * Модальное окно для чтения длинных сообщений (>4000 символов) и объемных листингов кода.
 */
@Composable
fun MessageFullTextViewerModal(
    message: ChatMessage,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val protectContent = com.anongram.app.features.chats.ui.components.LocalChatProtectContent.current
    val isCode = message.text.startsWith("```") || message.text.contains("ABNF")

    BackHandler { onClose() }

    val topPad = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(scheme.background)
            .padding(top = topPad, bottom = navBottom)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Верхняя шапка модального окна
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose, modifier = Modifier.size(36.dp)) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "Закрыть",
                            tint = scheme.textPrimary,
                            modifier = Modifier.size(22.dp)
                        )
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    Column {
                        Text(
                            text = if (isCode) "Исходный код" else "Полный текст сообщения",
                            color = scheme.textPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "${message.text.length} символов • ${message.timeLabel()}",
                            color = scheme.textMuted,
                            fontSize = 12.sp
                        )
                    }
                }

                // Кнопка копирования полного текста (скрыта при Запретить копирование)
                if (!protectContent) {
                    IconButton(
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("message", message.text))
                            ChatActionBannerBus.show(Icons.Outlined.ContentCopy) { it.bannerFullTextCopied }
                        },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ContentCopy,
                            contentDescription = "Скопировать всё",
                            tint = scheme.accent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            // Текстовая область со скроллом (без выделения, если контент защищён)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(scheme.surface)
                    .padding(14.dp)
            ) {
                val scrollState = rememberScrollState()
                val bodyText: @Composable () -> Unit = {
                    Text(
                        text = message.text,
                        color = scheme.textPrimary,
                        fontFamily = if (isCode) FontFamily.Monospace else FontFamily.Default,
                        fontSize = 15.sp,
                        lineHeight = 22.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(scrollState)
                    )
                }
                if (protectContent) {
                    bodyText()
                } else {
                    SelectionContainer {
                        bodyText()
                    }
                }
            }
        }
    }
}
