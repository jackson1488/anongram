package com.anongram.app.features.devai

import android.content.Context
import android.os.SystemClock
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.core.db.schema.chats.PersistedChatMeta
import com.anongram.app.features.chats.media.data.MediaVaultCategory
import com.anongram.app.features.chats.media.data.MediaVaultManager
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import com.anongram.app.features.chats.messages.domain.MessageDirection
import com.anongram.app.features.chats.messages.domain.MessageStatus
import com.anongram.app.features.settings.dev.data.DevModeStore
import kotlinx.coroutines.delay
import kotlin.random.Random

data class DevSessionPreset(
    val id: String,
    val title: String,
    val fingerprint: String,
    val isGroup: Boolean,
    val memberCount: Int = 2,
    val botKey: String
)

/**
 * Многоботовый движок AI-чатов для Dev Mode:
 * - Три постоянных чата (`dev_alice`, `dev_bob`, `dev_group`), сохраняемых в `anongram.db` + `MediaVaultManager`
 * - Потоковый вывод токенов (`stream = true` SSE)
 * - Разные модели ИИ и разные синтезированные голоса TTS для Алисы и Боба
 * - Генерация медиа по запросу и спонтанные случайные вложения при включённом `randomMediaEnabled`
 */
object DevAiChatEngine {
    const val DEV_ALICE_SESSION_ID = "dev_alice"
    const val DEV_BOB_SESSION_ID = "dev_bob"
    const val DEV_GROUP_SESSION_ID = "dev_group"

    // Обратная совместимость для существующих вызовов
    const val DEV_AI_SESSION_ID = DEV_ALICE_SESSION_ID
    const val DEV_AI_TITLE = "Алиса"
    const val DEV_AI_FINGERPRINT = "0xDEV…AL1C"

    val DEV_PRESETS = listOf(
        DevSessionPreset(
            id = DEV_ALICE_SESSION_ID,
            title = "Алиса",
            fingerprint = "0xDEV…AL1C",
            isGroup = false,
            botKey = "alice"
        ),
        DevSessionPreset(
            id = DEV_BOB_SESSION_ID,
            title = "Боб",
            fingerprint = "0xDEV…B0B0",
            isGroup = false,
            botKey = "bob"
        ),
        DevSessionPreset(
            id = DEV_GROUP_SESSION_ID,
            title = "Алиса и Боб",
            fingerprint = "0xDEV…GRP3",
            isGroup = true,
            memberCount = 3,
            botKey = "group"
        )
    )

    fun isDevSession(sessionId: String): Boolean =
        sessionId == DEV_ALICE_SESSION_ID ||
            sessionId == DEV_BOB_SESSION_ID ||
            sessionId == DEV_GROUP_SESSION_ID ||
            sessionId == "dev_ai"

    fun createWelcomeMessage(sessionId: String): ChatMessage {
        val text = when (sessionId) {
            DEV_BOB_SESSION_ID ->
                "Привет! Я Боб (AI). Могу общаться, скинуть «10 фото», «альбом», «видео», «кружок», «голосовое», «файл», «гео» или ответить своим голосом."
            DEV_GROUP_SESSION_ID ->
                "Алиса и Боб на связи! Напишите любую тему — обсудим вдвоём разными моделями ИИ и голосами."
            else ->
                "Привет! Я Алиса (AI). Пиши любой вопрос или команду: «скинь 10 фото», «скинь видео», «скинь кружок», «скинь голосовое», «скинь гео»."
        }
        return ChatMessage(
            id = "dev_welcome_$sessionId",
            direction = MessageDirection.INCOMING,
            text = text,
            epochMs = System.currentTimeMillis() - 5_000L,
            status = MessageStatus.READ
        )
    }

    suspend fun streamResponse(
        context: Context,
        sessionId: String,
        conversation: List<ChatMessage>,
        onStreamingMessage: suspend (ChatMessage) -> Unit,
        onCommitMessage: suspend (ChatMessage) -> Unit
    ) {
        DevModeStore.ensureInitialized(context)
        if (!DevModeStore.isEnabled() || !isDevSession(sessionId)) return

        val lastOutgoing = conversation.lastOrNull { it.direction == MessageDirection.OUTGOING } ?: return
        val prompt = lastOutgoing.text.trim()
        val devState = DevModeStore.state.value

        val commitEncrypted: suspend (ChatMessage) -> Unit = { msg ->
            val vaulted = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                vaultDevMessageMedia(context, sessionId, msg)
            }
            onCommitMessage(vaulted)
        }

        if (prompt.isNotBlank() && DevMediaTestGenerator.isMediaCommand(prompt)) {
            val speaker = when (sessionId) {
                DEV_BOB_SESSION_ID -> "bob"
                DEV_GROUP_SESSION_ID -> if (Random.nextBoolean()) "alice" else "bob"
                else -> "alice"
            }
            val mediaMessages = DevMediaTestGenerator.generateForCommand(context, prompt, speakerTag = speaker)
            for (m in mediaMessages) {
                val labeled = if (sessionId == DEV_GROUP_SESSION_ID && m.text.isNotBlank()) {
                    val prefix = if (speaker == "bob") "Боб" else "Алиса"
                    m.copy(text = "[$prefix]: ${m.text}")
                } else m
                commitEncrypted(labeled)
            }
            return
        }

        if (prompt.isBlank()) return

        val wantsVoiceReply = prompt.lowercase().let {
            it.contains("голосом") || it.contains("озвучь") || it.contains("voice reply") || it.contains("speak")
        }

        if (sessionId == DEV_GROUP_SESSION_ID) {
            runGroupTurn(
                context = context,
                conversation = conversation,
                devState = devState,
                wantsVoiceReply = wantsVoiceReply,
                onStreamingMessage = onStreamingMessage,
                onCommitMessage = commitEncrypted
            )
            return
        }

        val speakerTag = if (sessionId == DEV_BOB_SESSION_ID) "bob" else "alice"
        val model = DevModeStore.modelForSession(sessionId)
        val systemPrompt = buildPersonaPrompt(speakerTag = speakerTag, isGroup = false, canEmitMediaTags = devState.randomMediaEnabled)
        val history = buildHistory(conversation)

        val replyText = generateReplyWithStreaming(
            context = context,
            history = history,
            model = model,
            systemPrompt = systemPrompt,
            streamingEnabled = devState.streamingEnabled,
            msgPrefix = "",
            onStreamingMessage = onStreamingMessage
        )

        val (cleanText, requestedTag) = extractMediaTag(replyText)
        val mainMsgId = "dev_${speakerTag}_${System.currentTimeMillis()}_${Random.nextInt(100, 999)}"
        onCommitMessage(
            ChatMessage(
                id = mainMsgId,
                direction = MessageDirection.INCOMING,
                text = cleanText,
                epochMs = System.currentTimeMillis(),
                status = MessageStatus.READ
            )
        )

        maybeAttachFollowUpMedia(
            context = context,
            requestedTag = requestedTag,
            wantsVoice = wantsVoiceReply,
            spokenText = cleanText,
            speakerTag = speakerTag,
            randomMediaEnabled = devState.randomMediaEnabled,
            multiVoiceTtsEnabled = devState.multiVoiceTtsEnabled,
            onCommitMessage = commitEncrypted
        )
    }

    private suspend fun runGroupTurn(
        context: Context,
        conversation: List<ChatMessage>,
        devState: com.anongram.app.features.settings.dev.data.DevModeState,
        wantsVoiceReply: Boolean,
        onStreamingMessage: suspend (ChatMessage) -> Unit,
        onCommitMessage: suspend (ChatMessage) -> Unit
    ) {
        val baseHistory = buildHistory(conversation)

        // 1. Отвечает Алиса (своей моделью)
        val aliceModel = devState.aliceModel.ifBlank { devState.groupModel }
        val aliceRaw = generateReplyWithStreaming(
            context = context,
            history = baseHistory,
            model = aliceModel,
            systemPrompt = buildPersonaPrompt(speakerTag = "alice", isGroup = true, canEmitMediaTags = devState.randomMediaEnabled),
            streamingEnabled = devState.streamingEnabled,
            msgPrefix = "Алиса: ",
            onStreamingMessage = onStreamingMessage
        )
        val (aliceClean, aliceTag) = extractMediaTag(aliceRaw)
        val aliceText = "Алиса ($aliceModel): $aliceClean"
        onCommitMessage(
            ChatMessage(
                id = "dev_grp_a_${System.currentTimeMillis()}_${Random.nextInt(100, 999)}",
                direction = MessageDirection.INCOMING,
                text = aliceText,
                epochMs = System.currentTimeMillis(),
                status = MessageStatus.READ
            )
        )
        maybeAttachFollowUpMedia(
            context = context,
            requestedTag = aliceTag,
            wantsVoice = wantsVoiceReply,
            spokenText = aliceClean,
            speakerTag = "alice",
            randomMediaEnabled = devState.randomMediaEnabled,
            multiVoiceTtsEnabled = devState.multiVoiceTtsEnabled,
            onCommitMessage = onCommitMessage
        )

        // 2. Следом Боб отвечает своей моделью с учётом реплики Алисы
        delay(350L)
        val bobModel = devState.bobModel.ifBlank { devState.groupModel }
        val bobHistory = baseHistory + DevAiHistoryItem("assistant", "Алиса сказала: $aliceClean")
        val bobRaw = generateReplyWithStreaming(
            context = context,
            history = bobHistory,
            model = bobModel,
            systemPrompt = buildPersonaPrompt(speakerTag = "bob", isGroup = true, canEmitMediaTags = devState.randomMediaEnabled),
            streamingEnabled = devState.streamingEnabled,
            msgPrefix = "Боб: ",
            onStreamingMessage = onStreamingMessage
        )
        val (bobClean, bobTag) = extractMediaTag(bobRaw)
        val bobText = "Боб ($bobModel): $bobClean"
        onCommitMessage(
            ChatMessage(
                id = "dev_grp_b_${System.currentTimeMillis()}_${Random.nextInt(100, 999)}",
                direction = MessageDirection.INCOMING,
                text = bobText,
                epochMs = System.currentTimeMillis(),
                status = MessageStatus.READ
            )
        )
        maybeAttachFollowUpMedia(
            context = context,
            requestedTag = bobTag,
            wantsVoice = wantsVoiceReply && Random.nextBoolean(),
            spokenText = bobClean,
            speakerTag = "bob",
            randomMediaEnabled = devState.randomMediaEnabled,
            multiVoiceTtsEnabled = devState.multiVoiceTtsEnabled,
            onCommitMessage = onCommitMessage
        )
    }

    private suspend fun generateReplyWithStreaming(
        context: Context,
        history: List<DevAiHistoryItem>,
        model: String,
        systemPrompt: String,
        streamingEnabled: Boolean,
        msgPrefix: String,
        onStreamingMessage: suspend (ChatMessage) -> Unit
    ): String {
        val streamMsgId = "dev_stream_${System.currentTimeMillis()}_${Random.nextInt(100, 999)}"
        val sb = StringBuilder()

        if (streamingEnabled) {
            var lastUiPush = 0L
            val res = runCatching {
                DevAiClient.streamChatCompletion(
                    context = context,
                    history = history,
                    modelOverride = model,
                    systemPromptOverride = systemPrompt
                ).collect { chunk ->
                    sb.append(chunk)
                    val now = SystemClock.uptimeMillis()
                    if (now - lastUiPush >= 75L) {
                        lastUiPush = now
                        val preview = sb.toString().replace(Regex("\\[MEDIA:[A-Z]+]"), "").trim()
                        if (preview.isNotEmpty()) {
                            onStreamingMessage(
                                ChatMessage(
                                    id = streamMsgId,
                                    direction = MessageDirection.INCOMING,
                                    text = "$msgPrefix$preview",
                                    epochMs = System.currentTimeMillis(),
                                    status = MessageStatus.READ
                                )
                            )
                        }
                    }
                }
            }
            if (sb.isNotEmpty()) return sb.toString().trim()
            if (DevModeStore.state.value.customEndpointUrl.isBlank() && model != "DeepSeek-V4-Flash") {
                val rescue = DevAiClient.sendChatCompletion(
                    context = context,
                    history = history,
                    modelOverride = "DeepSeek-V4-Flash",
                    systemPromptOverride = systemPrompt
                )
                rescue.getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
            }
            val err = res.exceptionOrNull()
            return fallbackHint(model, err?.localizedMessage)
        } else {
            val res = DevAiClient.sendChatCompletion(
                context = context,
                history = history,
                modelOverride = model,
                systemPromptOverride = systemPrompt
            )
            if (res.isFailure && DevModeStore.state.value.customEndpointUrl.isBlank() && model != "DeepSeek-V4-Flash") {
                val rescue = DevAiClient.sendChatCompletion(
                    context = context,
                    history = history,
                    modelOverride = "DeepSeek-V4-Flash",
                    systemPromptOverride = systemPrompt
                )
                rescue.getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
            }
            return res.getOrElse { err -> fallbackHint(model, err.localizedMessage) }
        }
    }

    private suspend fun maybeAttachFollowUpMedia(
        context: Context,
        requestedTag: String?,
        wantsVoice: Boolean,
        spokenText: String,
        speakerTag: String,
        randomMediaEnabled: Boolean,
        multiVoiceTtsEnabled: Boolean,
        onCommitMessage: suspend (ChatMessage) -> Unit
    ) {
        when {
            wantsVoice && multiVoiceTtsEnabled -> {
                val voiceMsg = DevMediaTestGenerator.generateVoiceWithText(context, spokenText, speakerTag)
                onCommitMessage(voiceMsg)
            }
            requestedTag == "VOICE" && multiVoiceTtsEnabled -> {
                val voiceMsg = DevMediaTestGenerator.generateVoiceWithText(context, spokenText, speakerTag)
                onCommitMessage(voiceMsg)
            }
            requestedTag == "PHOTO" -> {
                onCommitMessage(DevMediaTestGenerator.generateForCommand(context, "скинь фото", speakerTag).first())
            }
            requestedTag == "CIRCLE" -> {
                onCommitMessage(DevMediaTestGenerator.generateForCommand(context, "скинь кружок", speakerTag).first())
            }
            requestedTag == "VIDEO" -> {
                onCommitMessage(DevMediaTestGenerator.generateForCommand(context, "скинь видео", speakerTag).first())
            }
            requestedTag == "GEO" -> {
                onCommitMessage(DevMediaTestGenerator.generateForCommand(context, "скинь гео", speakerTag).first())
            }
            requestedTag == "FILE" -> {
                onCommitMessage(DevMediaTestGenerator.generateForCommand(context, "скинь файл", speakerTag).first())
            }
            randomMediaEnabled && Random.nextInt(100) < 28 -> {
                // Спонтанная отправка случайного вложения (включая голосовое с голосом бота)
                val randomAtt = DevMediaTestGenerator.generateRandomMediaAttachment(
                    context = context,
                    speakerTag = speakerTag,
                    captionHint = spokenText.take(120)
                )
                onCommitMessage(randomAtt)
            }
        }
    }

    /**
     * Засевает реалистичные переписки и зашифрованные медиа в `anongram.db` + `MediaVaultManager`
     * для мгновенного тестирования скролла, TTS-голосов, кружков и E2EE-переноса между устройствами.
     */
    suspend fun seedTransferStressPack(context: Context) {
        val appCtx = context.applicationContext
        AnonGramEncryptedDb.ensureOpenWithoutPasscode(appCtx)

        val specs = listOf(
            DEV_ALICE_SESSION_ID to listOf("скинь фото", "скинь голосовое", "скинь кружок", "скинь гео"),
            DEV_BOB_SESSION_ID to listOf("скинь альбом", "скинь голосовое", "скинь видео", "скинь файл"),
            DEV_GROUP_SESSION_ID to listOf("скинь фото", "скинь голосовое", "скинь гео")
        )

        for ((chatId, cmds) in specs) {
            val preset = DEV_PRESETS.first { it.id == chatId }
            val speaker = preset.botKey.takeIf { it == "bob" } ?: "alice"
            val created = mutableListOf<ChatMessage>()
            created += ChatMessage(
                id = "dev_seed_txt_${chatId}_${System.currentTimeMillis()}",
                direction = MessageDirection.INCOMING,
                text = if (preset.isGroup) {
                    "Алиса + Боб: Загружен тестовый набор E2EE медиа и сообщений для проверки переноса!"
                } else {
                    "Привет! Это ${preset.title}. Пакет тестовых медиа готов к E2EE-переносу."
                },
                epochMs = System.currentTimeMillis(),
                status = MessageStatus.READ
            )
            for (cmd in cmds) {
                val msgs = DevMediaTestGenerator.generateForCommand(appCtx, cmd, speakerTag = speaker)
                msgs.forEach { m ->
                    val vaulted = vaultDevMessageMedia(appCtx, chatId, m)
                    created += vaulted
                }
            }
            if (created.isNotEmpty()) {
                ChatsDbDao.upsertMessagesBatch(chatId, created)
                val last = created.last()
                ChatsDbDao.upsertChatMeta(
                    PersistedChatMeta(
                        chatId = chatId,
                        title = preset.title,
                        chatType = if (preset.isGroup) "group" else "direct",
                        fingerprint = preset.fingerprint,
                        lastPreview = last.text.ifBlank { attachmentSummary(last.attachment) },
                        lastTs = last.epochMs,
                        unreadCount = 0,
                        isPinned = true,
                        isArchived = false,
                        mutedUntilMs = null
                    )
                )
                ChatsDbDao.notifyChatUpdated(chatId)
            }
        }
    }

    /** Запускает диалог между Алисой и Бобом в групповом чате (1-2 реплики друг другу + голос). */
    suspend fun runAliceBobGroupDialog(context: Context) {
        val appCtx = context.applicationContext
        AnonGramEncryptedDb.ensureOpenWithoutPasscode(appCtx)
        val devState = DevModeStore.state.value
        val existing = ChatsDbDao.loadMessages(DEV_GROUP_SESSION_ID, 12)
        val history = buildHistory(existing)

        val aReply = generateReplyWithStreaming(
            context = appCtx,
            history = history + DevAiHistoryItem("user", "Обсудите вдвоём с Бобом проверку E2EE-переноса и медиатестов в AnonGram."),
            model = devState.aliceModel,
            systemPrompt = buildPersonaPrompt("alice", isGroup = true, canEmitMediaTags = false),
            streamingEnabled = false,
            msgPrefix = "",
            onStreamingMessage = {}
        )
        val aliceMsg = ChatMessage(
            id = "dev_dlg_a_${System.currentTimeMillis()}",
            direction = MessageDirection.INCOMING,
            text = "Алиса (${devState.aliceModel}): $aReply",
            epochMs = System.currentTimeMillis(),
            status = MessageStatus.READ
        )
        ChatsDbDao.upsertMessage(DEV_GROUP_SESSION_ID, aliceMsg)

        val bReply = generateReplyWithStreaming(
            context = appCtx,
            history = history + DevAiHistoryItem("user", "Алиса только что сказала: $aReply. Ответь ей кратко и технично."),
            model = devState.bobModel,
            systemPrompt = buildPersonaPrompt("bob", isGroup = true, canEmitMediaTags = false),
            streamingEnabled = false,
            msgPrefix = "",
            onStreamingMessage = {}
        )
        val bobMsg = ChatMessage(
            id = "dev_dlg_b_${System.currentTimeMillis() + 100}",
            direction = MessageDirection.INCOMING,
            text = "Боб (${devState.bobModel}): $bReply",
            epochMs = System.currentTimeMillis() + 100,
            status = MessageStatus.READ
        )
        val bobVoice = if (devState.multiVoiceTtsEnabled) {
            vaultDevMessageMedia(
                appCtx,
                DEV_GROUP_SESSION_ID,
                DevMediaTestGenerator.generateVoiceWithText(appCtx, bReply, speakerTag = "bob")
            )
        } else null

        ChatsDbDao.upsertMessagesBatch(DEV_GROUP_SESSION_ID, listOfNotNull(bobMsg, bobVoice))
        val lastMsg = bobVoice ?: bobMsg
        ChatsDbDao.upsertChatMeta(
            PersistedChatMeta(
                chatId = DEV_GROUP_SESSION_ID,
                title = "Алиса + Боб (Группа · Dev)",
                chatType = "group",
                fingerprint = "0xDEV…GRP3",
                lastPreview = lastMsg.text.ifBlank { attachmentSummary(lastMsg.attachment) },
                lastTs = lastMsg.epochMs,
                unreadCount = 0,
                isPinned = true,
                isArchived = false,
                mutedUntilMs = null
            )
        )
        ChatsDbDao.notifyChatUpdated(DEV_GROUP_SESSION_ID)
    }

    private fun vaultDevMessageMedia(context: Context, chatId: String, msg: ChatMessage): ChatMessage {
        val att = msg.attachment ?: return msg
        val vaultedAtt = when (att) {
            is MessageAttachment.Photo -> att.copy(
                uri = MediaVaultManager.encryptFromUri(
                    context,
                    chatId,
                    if (att.isVideo) MediaVaultCategory.VIDEO else MediaVaultCategory.PHOTO,
                    att.uri
                )
            )
            is MessageAttachment.MediaAlbum -> att.copy(
                items = att.items.map { item ->
                    item.copy(
                        uri = MediaVaultManager.encryptFromUri(
                            context,
                            chatId,
                            if (item.isVideo) MediaVaultCategory.VIDEO else MediaVaultCategory.PHOTO,
                            item.uri
                        ) ?: item.uri
                    )
                }
            )
            is MessageAttachment.Voice -> att.copy(
                uri = MediaVaultManager.encryptFromUri(context, chatId, MediaVaultCategory.VOICE, att.uri)
            )
            is MessageAttachment.VideoCircle -> att.copy(
                uri = MediaVaultManager.encryptFromUri(context, chatId, MediaVaultCategory.VIDEO_NOTES, att.uri)
            )
            is MessageAttachment.File -> att.copy(
                uri = MediaVaultManager.encryptFromUri(context, chatId, MediaVaultCategory.FILES, att.uri)
            )
            is MessageAttachment.Music -> att.copy(
                uri = MediaVaultManager.encryptFromUri(context, chatId, MediaVaultCategory.MUSIC, att.uri)
            )
            else -> att
        }
        return msg.copy(attachment = vaultedAtt)
    }

    private fun attachmentSummary(att: MessageAttachment?): String = when (att) {
        is MessageAttachment.Photo -> if (att.isVideo) "Видео" else "Фото"
        is MessageAttachment.MediaAlbum -> "Альбом"
        is MessageAttachment.Voice -> "Голосовое сообщение"
        is MessageAttachment.VideoCircle -> "Видеосообщение"
        is MessageAttachment.Geo -> "Геолокация"
        is MessageAttachment.File -> att.name
        is MessageAttachment.Music -> att.title
        else -> ""
    }

    private fun buildHistory(conversation: List<ChatMessage>): List<DevAiHistoryItem> =
        conversation
            .filter { it.text.isNotBlank() }
            .takeLast(16)
            .map { msg ->
                DevAiHistoryItem(
                    role = if (msg.direction == MessageDirection.OUTGOING) "user" else "assistant",
                    content = msg.text
                )
            }

    private fun buildPersonaPrompt(speakerTag: String, isGroup: Boolean, canEmitMediaTags: Boolean): String {
        val persona = if (speakerTag == "bob") {
            "You are Bob, a pragmatic post-quantum cryptography engineer in AnonGram Dev Mode. Reply sharply and concisely in the user's language."
        } else {
            "You are Alice, a friendly and inventive assistant in AnonGram Dev Mode. Reply warmly and concisely in the user's language."
        }
        val groupExtra = if (isGroup) " You are in a group chat with Alice, Bob, and the user. Respond directly without adding your own name prefix." else ""
        val mediaExtra = if (canEmitMediaTags) {
            " If appropriate to illustrate your answer, you may append at the very end ONE optional tag: [MEDIA:PHOTO], [MEDIA:VOICE], [MEDIA:CIRCLE], [MEDIA:VIDEO], or [MEDIA:GEO]."
        } else ""
        return persona + groupExtra + mediaExtra
    }

    private fun extractMediaTag(raw: String): Pair<String, String?> {
        val regex = Regex("\\[MEDIA:(PHOTO|VOICE|CIRCLE|VIDEO|GEO|FILE)]")
        val match = regex.find(raw)
        val tag = match?.groupValues?.getOrNull(1)
        val clean = raw.replace(regex, "").trim()
        return clean to tag
    }

    private fun fallbackHint(model: String, detail: String?): String =
        "AI ($model): ${detail ?: "upstream unavailable"}\n\n" +
            "Подсказка: в оффлайне работают медиа-команды: «скинь 10 фото», «скинь 100 фото», «скинь видео», «скинь кружок», «скинь голосовое», «скинь гео»."
}
