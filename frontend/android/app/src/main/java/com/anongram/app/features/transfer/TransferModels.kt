package com.anongram.app.features.transfer

import com.anongram.app.core.db.schema.chats.PersistedChatMeta
import com.anongram.app.features.auth.domain.repository.LinkedDeviceBundle
import com.anongram.app.features.chats.media.data.MediaVaultCategory
import com.anongram.app.features.chats.messages.domain.ChatMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class TransferContactEntry(
    val userId: String,
    val displayName: String,
    val username: String,
    val bio: String,
    val publicKey: String,
    val isBlocked: Boolean = false
)

data class TransferChatBundle(
    val meta: PersistedChatMeta,
    val messages: List<ChatMessage>
)

data class TransferMediaDescriptor(
    val fileId: String,
    val chatId: String,
    val category: MediaVaultCategory,
    val mimeType: String,
    val durationMs: Long,
    val sizeBytes: Long
)

/**
 * Начальный bootstrap-манифест переноса (передаётся в `encryptedArchiveB64`),
 * позволяющий новому устройству сразу войти в аккаунт и увидеть список всех разрешённых чатов,
 * пока сами сообщения и медиа продолжают расшифровываться и догружаться в фоне.
 */
data class TransferBootstrapArchive(
    val version: Int = 2,
    val bundle: LinkedDeviceBundle,
    val displayName: String,
    val bio: String,
    val birthday: String,
    val profileAvatarsJson: String = "",
    val contacts: List<TransferContactEntry> = emptyList(),
    val chatSkeletons: List<PersistedChatMeta> = emptyList(),
    val inlineChats: List<TransferChatBundle> = emptyList(),
    val streamKeyB64: String = "",
    val expectedStreamChunks: Int = 0,
    val keepChatsArchived: Boolean = false,
    val autoArchiveUnknown: Boolean = false,
    val blockedPeerIds: List<String> = emptyList(),
    val pinnedMessagesByChat: Map<String, List<String>> = emptyMap()
)

enum class TransferRole {
    IDLE,
    SENDER,
    RECEIVER
}

data class TransferProgressState(
    val isActive: Boolean = false,
    val role: TransferRole = TransferRole.IDLE,
    val sessionId: String = "",
    val completedChunks: Int = 0,
    val totalChunks: Int = 0,
    val activeChatIds: Set<String> = emptySet(),
    val error: String? = null
) {
    val progressFraction: Float
        get() = when {
            !isActive -> 1f
            totalChunks <= 0 -> 0f
            else -> (completedChunks.toFloat() / totalChunks.toFloat()).coerceIn(0f, 1f)
        }

    fun isChatSyncing(chatId: String): Boolean = isActive && chatId in activeChatIds
}

object TransferProgressRegistry {
    private val _state = MutableStateFlow(TransferProgressState())
    val state: StateFlow<TransferProgressState> = _state.asStateFlow()

    fun start(role: TransferRole, sessionId: String, totalChunks: Int, initialChatIds: Set<String>) {
        _state.value = TransferProgressState(
            isActive = true,
            role = role,
            sessionId = sessionId,
            completedChunks = 0,
            totalChunks = totalChunks.coerceAtLeast(1),
            activeChatIds = initialChatIds,
            error = null
        )
    }

    fun advance(completedDelta: Int = 1, currentChatId: String? = null, finishedChatId: String? = null) {
        _state.update { cur ->
            val nextChats = cur.activeChatIds.toMutableSet().apply {
                if (!currentChatId.isNullOrBlank()) add(currentChatId)
                if (!finishedChatId.isNullOrBlank()) remove(finishedChatId)
            }
            cur.copy(
                completedChunks = cur.completedChunks + completedDelta,
                totalChunks = maxOf(cur.totalChunks, cur.completedChunks + completedDelta),
                activeChatIds = nextChats
            )
        }
    }

    fun removeActiveChat(chatId: String) {
        _state.update { cur ->
            cur.copy(activeChatIds = cur.activeChatIds - chatId)
        }
    }

    fun finish() {
        _state.value = TransferProgressState()
    }

    fun fail(message: String) {
        _state.update { cur ->
            cur.copy(isActive = false, activeChatIds = emptySet(), error = message)
        }
    }
}

/**
 * Правило допуска чатов в перенос истории на связанное устройство:
 * - Одноразовые блокнот-чаты (`OTP_PAD`) НИКОГДА не переносятся.
 * - Постквантовые секретные чаты (`POST_QUANTUM` / `"secret"` / `"group_pq"`) переносятся
 *   ТОЛЬКО при явном разрешении `acceptSecretChats = true`.
 */
object TransferChatFilter {
    fun isTransferEligible(meta: PersistedChatMeta, acceptSecretChats: Boolean): Boolean {
        if (meta.isDeleted) return false
        if (com.anongram.app.features.chats.group.data.DbGroupRepository.groupsFlow.value[meta.chatId]?.deliveryDevices == "MASTER_ONLY") return false
        val t = meta.chatType.trim().lowercase()
        val idLower = meta.chatId.trim().lowercase()
        if (t == "otp" || t == "otp_pad" || idLower.startsWith("otp")) {
            return false
        }
        val isSecret = t == "secret" || t == "post_quantum" || t == "pq" || t == "group_pq"
        if (isSecret && !acceptSecretChats) {
            return false
        }
        return true
    }
}
