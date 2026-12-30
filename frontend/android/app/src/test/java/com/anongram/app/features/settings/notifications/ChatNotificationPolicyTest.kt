package com.anongram.app.features.settings.notifications

import com.anongram.app.features.settings.notifications.data.ChatNotificationSettings
import com.anongram.app.features.settings.notifications.data.NotificationDelivery
import com.anongram.app.features.settings.notifications.data.NotificationPreview
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatNotificationPolicyTest {
    @Test
    fun chatDeliveryOverridesTheDefaultOffMode() {
        assertEquals(NotificationDelivery.OFF,
            ChatNotificationSettings.delivery(NotificationDelivery.OFF, NotificationDelivery.INHERIT))
        assertEquals(NotificationDelivery.ALERT,
            ChatNotificationSettings.delivery(NotificationDelivery.OFF, NotificationDelivery.ALERT))
    }

    @Test
    fun quietModeRemainsVisibleAndCanBeOverriddenPerChat() {
        assertEquals(NotificationDelivery.QUIET,
            ChatNotificationSettings.delivery(NotificationDelivery.QUIET, NotificationDelivery.INHERIT))
        assertEquals(NotificationDelivery.ALERT,
            ChatNotificationSettings.delivery(NotificationDelivery.QUIET, NotificationDelivery.ALERT))
        assertEquals(NotificationDelivery.QUIET,
            ChatNotificationSettings.delivery(NotificationDelivery.ALERT, NotificationDelivery.QUIET))
    }

    @Test
    fun explicitChatPreviewOverridesTheDefault() {
        assertEquals(NotificationPreview.FULL,
            ChatNotificationSettings.preview(NotificationPreview.GENERIC, NotificationPreview.FULL))
        assertEquals(NotificationPreview.NAME,
            ChatNotificationSettings.preview(NotificationPreview.NAME, NotificationPreview.INHERIT))
        assertEquals(NotificationPreview.NAME,
            ChatNotificationSettings.preview(NotificationPreview.FULL, NotificationPreview.NAME))
    }
}
