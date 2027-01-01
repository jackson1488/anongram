package com.anongram.app.features.push.testing

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonToastController
import com.anongram.app.features.contacts.data.InMemoryContactRepository
import com.anongram.app.features.settings.notifications.ui.components.NotificationChoice
import com.anongram.app.features.settings.notifications.ui.components.NotificationDivider
import com.anongram.app.features.settings.notifications.ui.components.NotificationRow
import com.anongram.app.features.settings.notifications.ui.components.NotificationSection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun NotificationTestControls() {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val language by LanguageSettingsStore.language.collectAsState()
    val strings = remember(context, language) { NotificationTestStrings.forContext(context) }
    val coroutineScope = rememberCoroutineScope()
    val contacts by InMemoryContactRepository.contactsFlow.collectAsState()
    val own = remember(context) { NotificationTestProfiles.own(context) }
    val peers = remember(contacts) { contacts.mapNotNull(NotificationTestProfiles::contact).distinctBy { it.id } }
    val profiles = peers + listOfNotNull(own).filter { ownProfile -> peers.none { it.id == ownProfile.id } }
    var profileId by remember { mutableStateOf<String?>(null) }
    val profile = profiles.firstOrNull { it.id == profileId } ?: profiles.firstOrNull()
    var scenario by remember { mutableStateOf(NotificationTestScenario.SINGLE) }
    var busy by remember { mutableStateOf(false) }
    var foreground by remember { mutableStateOf(false) }
    Column {
        NotificationSection(strings.title) {
            if (profile != null) {
                NotificationChoice(strings.profile, profile.title, profiles.associate { it.id to it.title }) { profileId = it }
                NotificationDivider()
            }
            val scenarios = NotificationTestScenario.entries.zip(strings.templates).toMap()
            NotificationChoice(strings.scenario, scenarios.getValue(scenario), scenarios) { scenario = it }
            NotificationDivider()
            NotificationRow(strings.post, null) {
                if (busy || profile == null) return@NotificationRow
                val ordered = listOf(profile) + profiles.filter { it.id != profile.id }
                val selectedScenario = scenario
                busy = true
                coroutineScope.launch {
                    try {
                        val posted = withContext(Dispatchers.IO) { NotificationTestRunner.show(context, selectedScenario, ordered) }
                        AnonToastController.show(if (posted) strings.shown else strings.unavailable)
                    } finally {
                        busy = false
                    }
                }
            }
            NotificationDivider()
            NotificationRow(strings.clear, null) { NotificationTestRunner.clear(context) }
            NotificationDivider()
            val channels = mapOf(false to strings.fcmChannel, true to strings.foregroundChannel)
            NotificationChoice(strings.testChannel, channels.getValue(foreground), channels) { foreground = it }
            NotificationRow(strings.transportTest, null) {
                if (busy) return@NotificationRow
                val selectedForeground = foreground
                if (selectedForeground &&
                    !com.anongram.app.features.push.service.AnonChatSyncService.isRunning) {
                    AnonToastController.show(strings.foregroundFailed)
                    return@NotificationRow
                }
                busy = true
                coroutineScope.launch {
                    try {
                        val accepted = com.anongram.app.features.chats.group.data.GroupRemoteApi
                            .sendNotificationTest(context, selectedForeground)
                        val result = if (selectedForeground) {
                            if (accepted) strings.foregroundAccepted else strings.foregroundFailed
                        } else {
                            if (accepted) strings.fcmAccepted else strings.fcmFailed
                        }
                        AnonToastController.show(result)
                    } finally {
                        busy = false
                    }
                }
            }
            if (profile != null && peers.any { it.id == profile.id }) {
                NotificationDivider()
                NotificationRow(strings.relay, profile.title) {
                    coroutineScope.launch {
                        val queued = withContext(Dispatchers.IO) { NotificationTestRunner.sendThroughRelay(context, profile) }
                        AnonToastController.show(if (queued) strings.sent else strings.relayHint)
                    }
                }
                Text(strings.relayHint, color = scheme.textSecondary, fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }
        }
    }
}
