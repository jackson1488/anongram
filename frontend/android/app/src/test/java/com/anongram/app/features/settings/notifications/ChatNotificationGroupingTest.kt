package com.anongram.app.features.settings.notifications

import com.anongram.app.features.push.messages.ChatNotificationAge
import com.anongram.app.features.push.messages.ChatNotificationThreads
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatNotificationGroupingTest {
    @Test
    fun keepsAllTenChatsInNewestFirstOrder() {
        val threads = (1..10).associate { number ->
            "chat-$number" to ChatNotificationThreads.Thread(
                chatId = "chat-$number", messageId = "message-$number",
                revision = "revision-$number", receivedAt = number.toLong()
            )
        }
        assertEquals((10 downTo 1).map { "chat-$it" }, ChatNotificationThreads.newestFirst(threads))
        assertEquals((9 downTo 1).map { "chat-$it" }, ChatNotificationThreads.newestFirst(threads - "chat-10"))
    }

    @Test
    fun schedulesMinutesThenHoursThenDays() {
        val start = 1L
        assertEquals(60_000L, ChatNotificationAge.untilNextChange(start, start))
        assertEquals(1L, ChatNotificationAge.untilNextChange(start, start + 3_599_999L))
        assertEquals(3_600_000L, ChatNotificationAge.untilNextChange(start, start + 3_600_000L))
        assertEquals(1L, ChatNotificationAge.untilNextChange(start, start + 86_399_999L))
        assertEquals(86_400_000L, ChatNotificationAge.untilNextChange(start, start + 86_400_000L))
    }
}
