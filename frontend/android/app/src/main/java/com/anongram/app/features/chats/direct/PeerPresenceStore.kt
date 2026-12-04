package com.anongram.app.features.chats.direct

import com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore
import com.anongram.app.features.settings.privacy.data.PrivacyRuleKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Реестр реальной сетевой активности собеседников (`lastActiveEpochMs`).
 * Если у пользователя разрешён «Время захода» (`LAST_SEEN`), показывает точное время
 * («в сети» / «был(а) в HH:mm» / «был(а) dd.MM в HH:mm»); если скрыто — «был(а) недавно».
 */
object PeerPresenceStore {

    private val _lastActiveMap = MutableStateFlow<Map<String, Long>>(emptyMap())
    val lastActiveMap: StateFlow<Map<String, Long>> = _lastActiveMap.asStateFlow()

    fun markActive(rawPeerId: String, epochMs: Long = System.currentTimeMillis()) {
        val key = normalize(rawPeerId)
        if (key.isBlank()) return
        val current = _lastActiveMap.value
        val prev = current[key] ?: 0L
        if (epochMs >= prev) {
            _lastActiveMap.value = current + (key to epochMs)
        }
    }

    fun formatStatusLine(
        rawPeerId: String,
        isOnlineFallback: Boolean,
        lastMessageEpochMs: Long,
        isPeerInContacts: Boolean,
        mapSnapshot: Map<String, Long> = _lastActiveMap.value
    ): String {
        val key = normalize(rawPeerId)
        val allowExact = PrivacyPolicyStore.isAllowedForPeer(
            PrivacyRuleKey.LAST_SEEN,
            key,
            isPeerInContacts
        )
        if (!allowExact) {
            return "был(а) недавно"
        }

        val lastSeenMs = maxOf(mapSnapshot[key] ?: 0L, lastMessageEpochMs)
        val now = System.currentTimeMillis()
        if (isOnlineFallback || (lastSeenMs > 0L && (now - lastSeenMs) in 0..90_000L)) {
            return "в сети"
        }
        if (lastSeenMs <= 0L) {
            return "был(а) недавно"
        }

        val calNow = Calendar.getInstance()
        val calSeen = Calendar.getInstance().apply { timeInMillis = lastSeenMs }
        val sameDay = calNow.get(Calendar.YEAR) == calSeen.get(Calendar.YEAR) &&
            calNow.get(Calendar.DAY_OF_YEAR) == calSeen.get(Calendar.DAY_OF_YEAR)
        val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(lastSeenMs))
        return if (sameDay) {
            "был(а) в $timeFmt"
        } else {
            val dateFmt = SimpleDateFormat("dd.MM", Locale.getDefault()).format(Date(lastSeenMs))
            "был(а) $dateFmt в $timeFmt"
        }
    }

    private fun normalize(raw: String): String =
        raw.trim().lowercase().removePrefix("dm_").removePrefix("p2p_")
}
