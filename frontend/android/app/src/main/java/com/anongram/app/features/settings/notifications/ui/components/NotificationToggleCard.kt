package com.anongram.app.features.settings.notifications.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramIslandCard
import com.anongram.app.features.settings.notifications.i18n.NotificationsI18n

/** Background delivery options are explicitly deferred, not fake in-memory switches. */
@Composable
internal fun NotificationToggleCard(modifier: Modifier = Modifier) {
    val scheme = LocalAnonGramScheme.current
    val strings = NotificationsI18n.current
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(strings.backgroundOptions, color = scheme.accent, fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 12.dp))
        AnonGramIslandCard {
            DeferredNotificationRow(strings.privateChats, strings.postponed)
            HorizontalDivider(color = scheme.divider, modifier = Modifier.padding(horizontal = 16.dp))
            DeferredNotificationRow(strings.groups, strings.postponed)
            HorizontalDivider(color = scheme.divider, modifier = Modifier.padding(horizontal = 16.dp))
            DeferredNotificationRow(strings.hidePreview, strings.postponed)
        }
        Text(strings.postponedHint, color = scheme.textSecondary, fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 12.dp))
    }
}

@Composable
internal fun DeferredNotificationRow(title: String, value: String) {
    val scheme = LocalAnonGramScheme.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, color = scheme.textSecondary, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Text(value, color = scheme.textMuted, fontSize = 13.sp)
    }
}
