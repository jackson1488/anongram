package com.anongram.app.features.chats.group.profile

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.features.chats.group.domain.GroupMemberUi
import com.anongram.app.features.chats.group.i18n.GroupI18n
import com.anongram.app.features.chats.group.profile.components.GroupMemberRow

@Composable
internal fun GroupMemberProfileScreen(
    member: GroupMemberUi,
    onBack: () -> Unit,
    onOpenChat: (() -> Unit)?
) {
    val scheme = LocalAnonGramScheme.current
    val strings = GroupI18n.current
    AnonGramScreenSurface {
        Column(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = strings.back, tint = scheme.textPrimary)
                }
            }
            GroupMemberRow(member = member, canManage = false)
            if (onOpenChat != null) {
                Button(
                    onClick = onOpenChat,
                    shape = RoundedCornerShape(24.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = scheme.accent, contentColor = scheme.onAccent)
                ) {
                    Text(strings.actionChat)
                }
            }
        }
    }
}
