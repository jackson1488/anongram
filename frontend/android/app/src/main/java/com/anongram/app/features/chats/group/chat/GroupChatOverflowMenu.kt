package com.anongram.app.features.chats.group.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ExitToApp
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.chats.group.i18n.GroupI18n

/**
 * Меню «⋮» в шапке группового чата:
 * Уведомления >, Поиск, Очистить историю (только для владельца/администратора с подтверждением и галочкой «у всех»),
 * Удалить и покинуть группу.
 */
@Composable
fun GroupChatOverflowMenu(
    expanded: Boolean,
    canClearHistory: Boolean,
    onDismiss: () -> Unit,
    onNotifications: () -> Unit,
    onSearch: () -> Unit,
    onClearHistory: (forEveryone: Boolean) -> Unit,
    onDeleteAndLeave: () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val strings = GroupI18n.current
    var showClearConfirmDialog by remember { mutableStateOf(false) }
    var deleteForEveryone by remember { mutableStateOf(true) }

    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        offset = DpOffset(x = 0.dp, y = 6.dp),
        containerColor = scheme.card,
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .width(248.dp)
            .background(scheme.card, RoundedCornerShape(18.dp))
            .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(18.dp))
    ) {
        DropdownMenuItem(
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = strings.menuNotifications,
                        color = scheme.textPrimary,
                        fontSize = 15.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                        contentDescription = null,
                        tint = scheme.textSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Outlined.Notifications,
                    contentDescription = null,
                    tint = scheme.textPrimary,
                    modifier = Modifier.size(20.dp)
                )
            },
            onClick = {
                onDismiss()
                onNotifications()
            }
        )

        DropdownMenuItem(
            text = {
                Text(
                    text = strings.menuSearch,
                    color = scheme.textPrimary,
                    fontSize = 15.sp
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Outlined.Search,
                    contentDescription = null,
                    tint = scheme.textPrimary,
                    modifier = Modifier.size(20.dp)
                )
            },
            onClick = {
                onDismiss()
                onSearch()
            }
        )

        if (canClearHistory) {
            DropdownMenuItem(
                text = {
                    Text(
                        text = strings.menuClearHistory,
                        color = scheme.textPrimary,
                        fontSize = 15.sp
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.CleaningServices,
                        contentDescription = null,
                        tint = scheme.textPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                },
                onClick = {
                    onDismiss()
                    deleteForEveryone = true
                    showClearConfirmDialog = true
                }
            )
        }

        DropdownMenuItem(
            text = {
                Text(
                    text = strings.menuDeleteAndLeave,
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 15.sp
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ExitToApp,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(20.dp)
                )
            },
            onClick = {
                onDismiss()
                onDeleteAndLeave()
            }
        )
    }

    if (showClearConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showClearConfirmDialog = false },
            containerColor = scheme.card,
            shape = RoundedCornerShape(22.dp),
            title = {
                Text(
                    text = strings.clearHistoryConfirmTitle,
                    color = scheme.textPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = strings.clearHistoryConfirmMsg,
                        color = scheme.textSecondary,
                        fontSize = 14.sp
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { deleteForEveryone = !deleteForEveryone }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = deleteForEveryone,
                            onCheckedChange = { deleteForEveryone = it },
                            colors = CheckboxDefaults.colors(
                                checkedColor = scheme.accent,
                                checkmarkColor = scheme.onAccent,
                                uncheckedColor = scheme.textSecondary
                            )
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = strings.clearHistoryForEveryone,
                            color = scheme.textPrimary,
                            fontSize = 14.sp
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirmDialog = false
                        onClearHistory(deleteForEveryone)
                    }
                ) {
                    Text(
                        text = strings.menuClearHistory,
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirmDialog = false }) {
                    Text(text = strings.cancel, color = scheme.textSecondary)
                }
            }
        )
    }
}
