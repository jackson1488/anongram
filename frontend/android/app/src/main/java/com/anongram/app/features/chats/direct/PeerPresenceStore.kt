package com.anongram.app.features.chats.direct

import com.anongram.app.features.settings.privacy.data.PrivacyPolicyState
import com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore
import com.anongram.app.features.settings.privacy.data.PrivacyRuleKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class PeerRemoteState(
    val isOnline: Boolean = false,
    val lastActiveMs: Long = 0L,
    val peerHidesLastSeen: Boolean = false,
    val peerHidesAvatar: Boolean = false,
    val peerHidesBio: Boolean = false,
    val peerHidesBirthday: Boolean = false
)

/**
 * Реестр реальной сетевой активности и флагов приватности собеседников (WS `peer_presence` / `peer_privacy_updated`).
 * - Если оба разрешают «Время захода» → показывает точное «в сети» / «был(а) в HH:mm» / «был(а) dd.MM в HH:mm».
 * - Если скрыто у себя ИЛИ у собеседника → показывает «был(а) недавно».
 * - Также хранит флаги скрытия `bio`, `birthday` и `avatar` для мгновенного применения в UI.
 */
object PeerPresenceStore {

    private val _peerStates = MutableStateFlow<Map<String, PeerRemoteState>>(emptyMap())
    val peerStates: StateFlow<Map<String, PeerRemoteState>> = _peerStates.asStateFlow()

    fun markActive(rawPeerId: String, epochMs: Long = System.currentTimeMillis(), online: Boolean = true) {
        val key = normalize(rawPeerId)
        if (key.isBlank()) return
        val cur = _peerStates.value
        val prev = cur[key] ?: PeerRemoteState()
        _peerStates.value = cur + (
            key to prev.copy(
                isOnline = online,
                lastActiveMs = maxOf(prev.lastActiveMs, epochMs)
            )
        )
    }

    fun applyPeerPrivacy(
        rawPeerId: String,
        hideLastSeen: Boolean,
        hideAvatar: Boolean,
        hideBio: Boolean,
        hideBirthday: Boolean,
        lastSeenMs: Long
    ) {
        val key = normalize(rawPeerId)
        if (key.isBlank()) return
        val cur = _peerStates.value
        val prev = cur[key] ?: PeerRemoteState()
        _peerStates.value = cur + (
            key to prev.copy(
                isOnline = if (hideLastSeen) false else prev.isOnline,
                lastActiveMs = if (hideLastSeen) 0L else maxOf(prev.lastActiveMs, lastSeenMs),
                peerHidesLastSeen = hideLastSeen,
                peerHidesAvatar = hideAvatar,
                peerHidesBio = hideBio,
                peerHidesBirthday = hideBirthday
            )
        )
    }

    fun getPeerState(rawPeerId: String, snapshot: Map<String, PeerRemoteState> = _peerStates.value): PeerRemoteState =
        snapshot[normalize(rawPeerId)] ?: PeerRemoteState()

    fun formatStatusLine(
        rawPeerId: String,
        isOnlineFallback: Boolean,
        lastMessageEpochMs: Long,
        isPeerInContacts: Boolean,
        myPolicy: PrivacyPolicyState = PrivacyPolicyStore.state.value,
        snapshot: Map<String, PeerRemoteState> = _peerStates.value
    ): String {
        val key = normalize(rawPeerId)
        val remote = snapshot[key] ?: PeerRemoteState()
        val allowByMyPolicy = PrivacyPolicyStore.isAllowedForPeer(
            PrivacyRuleKey.LAST_SEEN,
            key,
            isPeerInContacts
        )
        if (!allowByMyPolicy || remote.peerHidesLastSeen) {
            return "был(а) недавно"
        }

        val lastSeenMs = maxOf(remote.lastActiveMs, lastMessageEpochMs)
        val now = System.currentTimeMillis()
        if (remote.isOnline || isOnlineFallback || (lastSeenMs > 0L && (now - lastSeenMs) in 0..90_000L)) {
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

    fun normalize(raw: String): String =
        raw.trim().lowercase().removePrefix("dm_").removePrefix("p2p_")
}
