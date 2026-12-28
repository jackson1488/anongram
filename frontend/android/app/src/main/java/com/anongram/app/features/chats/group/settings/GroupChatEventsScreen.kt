package com.anongram.app.features.chats.group.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.features.chats.group.domain.GroupChatEventCategory
import com.anongram.app.features.chats.group.i18n.GroupI18n
import kotlinx.coroutines.launch

@Composable
internal fun GroupChatEventsScreen(
    hiddenEvents: Set<GroupChatEventCategory>,
    onSave: suspend (Set<GroupChatEventCategory>) -> Result<Unit>,
    onBack: () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val strings = GroupI18n.current
    val scope = rememberCoroutineScope()
    var draft by remember(hiddenEvents) { mutableStateOf(hiddenEvents) }
    val categories = GroupChatEventCategory.entries.toSet()
    var lastCategories by remember(hiddenEvents) { mutableStateOf(hiddenEvents.takeUnless { it == categories }.orEmpty()) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val labels = listOf(
        GroupChatEventCategory.JOINS to strings.groupChatEventJoins,
        GroupChatEventCategory.ADDITIONS to strings.groupChatEventAdditions,
        GroupChatEventCategory.PROFILE to strings.groupChatEventProfile,
        GroupChatEventCategory.OTHER to strings.groupChatEventOther
    )
    AnonGramScreenSurface {
        Column(Modifier.padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, strings.back, tint = scheme.textPrimary)
                }
                Text(strings.groupChatEventSettings, color = scheme.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
            }
            Text(strings.groupChatEventsAllHint, color = scheme.textSecondary)
            Column(Modifier.fillMaxWidth().background(scheme.card, RoundedCornerShape(20.dp))) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(strings.groupChatEventsAll, Modifier.weight(1f), color = scheme.textPrimary, fontWeight = FontWeight.SemiBold)
                    Switch(
                        checked = draft != categories,
                        enabled = !saving,
                        onCheckedChange = { visible ->
                            if (visible) draft = lastCategories
                            else {
                                lastCategories = draft
                                draft = categories
                            }
                        },
                        colors = SwitchDefaults.colors(checkedThumbColor = scheme.onAccent, checkedTrackColor = scheme.accent)
                    )
                }
                for ((category, label) in labels) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(label, Modifier.weight(1f), color = scheme.textPrimary)
                        Switch(
                            checked = category !in draft,
                            enabled = !saving && draft != categories,
                            onCheckedChange = { visible -> draft = if (visible) draft - category else draft + category },
                            colors = SwitchDefaults.colors(checkedThumbColor = scheme.onAccent, checkedTrackColor = scheme.accent)
                        )
                    }
                }
            }
            if (failed) Text(strings.groupChatEventSaveFailed, color = scheme.textPrimary)
            Button(
                onClick = {
                    scope.launch {
                        saving = true
                        val result = onSave(draft)
                        saving = false
                        failed = result.isFailure
                        if (result.isSuccess) onBack()
                    }
                },
                enabled = !saving && draft != hiddenEvents,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(containerColor = scheme.accent, contentColor = scheme.onAccent)
            ) { Text(strings.save) }
        }
    }
}
