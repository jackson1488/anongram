package com.anongram.app.features.devai

import android.content.Context
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.MessageDirection
import com.anongram.app.features.chats.messages.domain.MessageStatus
import com.anongram.app.features.settings.dev.data.DevModeStore
import kotlin.random.Random

/**
 * Координатор ответов для чата `AnonGram AI (Dev)`:
 * - распознаёт команды медиатестов ("скинь 10 фото", "скинь 100 фото", "скинь видео", ...);
 * - остальные запросы отправляет на живую AI-модель через [DevAiClient].
 */
object DevAiChatEngine {
    const val DEV_AI_SESSION_ID = "dev_ai"
    const val DEV_AI_TITLE = "AnonGram AI (Dev)"
    const val DEV_AI_FINGERPRINT = "0xDEV…A100"

    suspend fun respondToMessages(
        context: Context,
        conversation: List<ChatMessage>
    ): List<ChatMessage> {
        DevModeStore.ensureInitialized(context)
        if (!DevModeStore.isEnabled()) return emptyList()

        val lastOutgoing = conversation.lastOrNull { it.direction == MessageDirection.OUTGOING }
            ?: return emptyList()
        val prompt = lastOutgoing.text.trim()
        if (prompt.isBlank()) return emptyList()

        if (DevMediaTestGenerator.isMediaCommand(prompt)) {
            val mediaMessages = DevMediaTestGenerator.generateForCommand(context, prompt)
            if (mediaMessages.isNotEmpty()) return mediaMessages
        }

        val history = conversation
            .filter { it.text.isNotBlank() }
            .takeLast(16)
            .map { msg ->
                DevAiHistoryItem(
                    role = if (msg.direction == MessageDirection.OUTGOING) "user" else "assistant",
                    content = msg.text
                )
            }

        val replyRes = DevAiClient.sendChatCompletion(context, history)
        val replyText = replyRes.getOrElse { err ->
            "AI (${DevModeStore.state.value.selectedModel}): ${err.localizedMessage ?: "upstream unavailable"}\n\n" +
                "Подсказка: в оффлайне или для UI-тестов работают медиа-команды: «скинь 10 фото», «скинь 100 фото», «скинь видео», «скинь кружок», «скинь голосовое», «скинь гео»."
        }

        return listOf(
            ChatMessage(
                id = "dev_ai_${System.currentTimeMillis()}_${Random.nextInt(100, 999)}",
                direction = MessageDirection.INCOMING,
                text = replyText,
                epochMs = System.currentTimeMillis(),
                status = MessageStatus.READ
            )
        )
    }
}
