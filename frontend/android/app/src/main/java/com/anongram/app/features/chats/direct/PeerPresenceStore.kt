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
    val publicId: String = "",
    val masterVkHex: String = "",
    val displayName: String = "",
    val handle: String = "",
    val bio: String = "",
    val birthday: String = "",
    val avatarSpec: String = "",
    val hasServerPresence: Boolean = false,
    val isOnline: Boolean = false,
    val lastActiveMs: Long = 0L,
    val peerHidesLastSeen: Boolean = false,
    val peerHidesAvatar: Boolean = false,
    val peerHidesBio: Boolean = false,
    val peerHidesBirthday: Boolean = false,
    val allowVoice: Boolean = true,
    val allowVideo: Boolean = true,
    val allowCalls: Boolean = true,
    val allowTyping: Boolean = true,
    val invitePolicy: String = "EVERYBODY",
    val isBlockedByPeer: Boolean = false,
    val isDeleted: Boolean = false
)

/**
 * Реестр реальной сетевой активности, живого профиля и флагов приватности собеседников
 * (`presence_snapshot`, `peer_presence`, `peer_profile_updated`, `peer_privacy_updated`).
 * Автоматически связывает `publicId` и `masterVkHex` (чтобы старые и новые чаты матчились 1:1).
 */
object PeerPresenceStore {

    const val LONG_TIME_AGO_THRESHOLD_MS: Long = 30L * 24L * 60L * 60L * 1000L

    private val _peerStates = MutableStateFlow<Map<String, PeerRemoteState>>(emptyMap())
    val peerStates: StateFlow<Map<String, PeerRemoteState>> = _peerStates.asStateFlow()

    private val aliasLock = Any()
    private val aliasMap = HashMap<String, String>()

    fun registerAlias(publicId: String, masterVkHex: String) {
        val pid = normalize(publicId)
        val vk = normalize(masterVkHex)
        if (pid.isBlank() || vk.isBlank() || pid == vk) return
        synchronized(aliasLock) {
            aliasMap[vk] = pid
            aliasMap[pid] = pid
        }
    }

    fun resolveCanonicalId(rawPeerId: String): String {
        val norm = normalize(rawPeerId)
        if (norm.isBlank()) return ""
        return synchronized(aliasLock) { aliasMap[norm] ?: norm }
    }

    fun matchesPeer(candidateA: String, candidateB: String): Boolean {
        val a = normalize(candidateA)
        val b = normalize(candidateB)
        if (a.isBlank() || b.isBlank()) return false
        if (a == b) return true
        return resolveCanonicalId(a) == resolveCanonicalId(b)
    }

    private fun putForAllKeys(publicId: String, masterVkHex: String, updated: PeerRemoteState) {
        val pid = normalize(publicId)
        val vk = normalize(masterVkHex)
        if (pid.isNotBlank() && vk.isNotBlank()) {
            registerAlias(pid, vk)
        }
        val next = LinkedHashMap(_peerStates.value)
        if (pid.isNotBlank()) next[pid] = updated
        if (vk.isNotBlank()) next[vk] = updated
        _peerStates.value = next
    }

    fun markActive(
        rawPeerId: String,
        epochMs: Long = System.currentTimeMillis(),
        online: Boolean = true,
        masterVkHex: String = "",
        hideLastSeen: Boolean? = null
    ) {
        val pid = resolveCanonicalId(rawPeerId).ifBlank { normalize(rawPeerId) }
        val vk = normalize(masterVkHex)
        if (pid.isBlank() && vk.isBlank()) return
        val cur = _peerStates.value
        val prev = cur[pid] ?: cur[vk] ?: PeerRemoteState()
        val effectiveHideLs = hideLastSeen ?: prev.peerHidesLastSeen
        val updated = prev.copy(
            publicId = pid.ifBlank { prev.publicId },
            masterVkHex = vk.ifBlank { prev.masterVkHex },
            hasServerPresence = true,
            isOnline = if (effectiveHideLs) false else online,
            lastActiveMs = if (effectiveHideLs) 0L else maxOf(prev.lastActiveMs, epochMs),
            peerHidesLastSeen = effectiveHideLs,
            isDeleted = false
        )
        putForAllKeys(updated.publicId.ifBlank { pid }, updated.masterVkHex.ifBlank { vk }, updated)
    }

    fun applyPeerPrivacy(
        rawPeerId: String,
        hideLastSeen: Boolean,
        hideAvatar: Boolean,
        hideBio: Boolean,
        hideBirthday: Boolean,
        lastSeenMs: Long,
        masterVkHex: String = "",
        online: Boolean? = null,
        allowVoice: Boolean? = null,
        allowVideo: Boolean? = null,
        allowCalls: Boolean? = null,
        allowTyping: Boolean? = null
    ) {
        val pid = resolveCanonicalId(rawPeerId).ifBlank { normalize(rawPeerId) }
        val vk = normalize(masterVkHex)
        if (pid.isBlank() && vk.isBlank()) return
        val cur = _peerStates.value
        val prev = cur[pid] ?: cur[vk] ?: PeerRemoteState()
        val updated = prev.copy(
            publicId = pid.ifBlank { prev.publicId },
            masterVkHex = vk.ifBlank { prev.masterVkHex },
            hasServerPresence = true,
            isOnline = if (hideLastSeen) false else (online ?: prev.isOnline),
            lastActiveMs = if (hideLastSeen) 0L else maxOf(prev.lastActiveMs, lastSeenMs),
            peerHidesLastSeen = hideLastSeen,
            peerHidesAvatar = hideAvatar,
            peerHidesBio = hideBio,
            peerHidesBirthday = hideBirthday,
            allowVoice = allowVoice ?: prev.allowVoice,
            allowVideo = allowVideo ?: prev.allowVideo,
            allowCalls = allowCalls ?: prev.allowCalls,
            allowTyping = allowTyping ?: prev.allowTyping,
            bio = if (hideBio) "" else prev.bio,
            birthday = if (hideBirthday) "" else prev.birthday,
            avatarSpec = if (hideAvatar) "" else prev.avatarSpec
        )
        putForAllKeys(updated.publicId.ifBlank { pid }, updated.masterVkHex.ifBlank { vk }, updated)
    }

    fun applyPeerAcl(
        rawPeerId: String,
        masterVkHex: String = "",
        allowVoice: Boolean,
        allowVideo: Boolean,
        allowCalls: Boolean,
        allowTyping: Boolean,
        hideLastSeen: Boolean,
        hideAvatar: Boolean,
        hideBio: Boolean,
        hideBirthday: Boolean,
        blocked: Boolean
    ) {
        val pid = resolveCanonicalId(rawPeerId).ifBlank { normalize(rawPeerId) }
        val vk = normalize(masterVkHex)
        if (pid.isBlank() && vk.isBlank()) return
        val cur = _peerStates.value
        val prev = cur[pid] ?: cur[vk] ?: PeerRemoteState()
        val effHideLs = blocked || hideLastSeen
        val effHideAv = blocked || hideAvatar
        val effHideBio = blocked || hideBio
        val effHideBd = blocked || hideBirthday
        val updated = prev.copy(
            publicId = pid.ifBlank { prev.publicId },
            masterVkHex = vk.ifBlank { prev.masterVkHex },
            displayName = if (blocked) "" else prev.displayName,
            handle = if (blocked) "" else prev.handle,
            isOnline = if (effHideLs) false else prev.isOnline,
            lastActiveMs = if (effHideLs) 0L else prev.lastActiveMs,
            peerHidesLastSeen = effHideLs,
            peerHidesAvatar = effHideAv,
            peerHidesBio = effHideBio,
            peerHidesBirthday = effHideBd,
            allowVoice = !blocked && allowVoice,
            allowVideo = !blocked && allowVideo,
            allowCalls = !blocked && allowCalls,
            allowTyping = !blocked && allowTyping,
            isBlockedByPeer = blocked,
            bio = if (effHideBio) "" else prev.bio,
            birthday = if (effHideBd) "" else prev.birthday,
            avatarSpec = if (effHideAv) "" else prev.avatarSpec
        )
        putForAllKeys(updated.publicId.ifBlank { pid }, updated.masterVkHex.ifBlank { vk }, updated)
    }

    fun applyFullPeerSnapshot(
        publicId: String,
        masterVkHex: String = "",
        displayName: String? = null,
        handle: String? = null,
        bio: String? = null,
        birthday: String? = null,
        avatarSpec: String? = null,
        online: Boolean? = null,
        lastSeenMs: Long? = null,
        hideLastSeen: Boolean? = null,
        hideAvatar: Boolean? = null,
        hideBio: Boolean? = null,
        hideBirthday: Boolean? = null,
        allowVoice: Boolean? = null,
        allowVideo: Boolean? = null,
        allowCalls: Boolean? = null,
        allowTyping: Boolean? = null,
        invitePolicy: String? = null,
        isBlockedByPeer: Boolean? = null
    ) {
        val pid = normalize(publicId)
        val vk = normalize(masterVkHex)
        if (pid.isBlank() && vk.isBlank()) return
        if (pid.isNotBlank() && vk.isNotBlank()) registerAlias(pid, vk)
        val canonical = pid.ifBlank { resolveCanonicalId(vk) }
        val cur = _peerStates.value
        val prev = cur[canonical] ?: cur[vk] ?: PeerRemoteState()

        val blocked = isBlockedByPeer ?: prev.isBlockedByPeer
        val hLs = blocked || (hideLastSeen ?: prev.peerHidesLastSeen)
        val hAv = blocked || (hideAvatar ?: prev.peerHidesAvatar)
        val hBio = blocked || (hideBio ?: prev.peerHidesBio)
        val hBd = blocked || (hideBirthday ?: prev.peerHidesBirthday)
        val cleanHandle = handle?.trim()?.let {
            when {
                it.isBlank() || it.equals("null", true) || it.equals("@null", true) -> ""
                it.startsWith("@") -> it
                else -> "@$it"
            }
        }

        val updated = prev.copy(
            publicId = canonical.ifBlank { prev.publicId },
            masterVkHex = vk.ifBlank { prev.masterVkHex },
            displayName = if (blocked) "" else (displayName?.trim()?.takeIf { !it.equals("null", true) } ?: prev.displayName),
            handle = if (blocked) "" else (cleanHandle ?: prev.handle),
            bio = if (hBio) "" else (bio?.trim()?.takeIf { !it.equals("null", true) } ?: prev.bio),
            birthday = if (hBd) "" else (birthday?.trim()?.takeIf { !it.equals("null", true) } ?: prev.birthday),
            avatarSpec = if (hAv) "" else (avatarSpec?.trim()?.takeIf { !it.equals("null", true) } ?: prev.avatarSpec),
            hasServerPresence = online != null || lastSeenMs != null || prev.hasServerPresence,
            isOnline = if (hLs) false else (online ?: prev.isOnline),
            lastActiveMs = if (hLs) 0L else maxOf(prev.lastActiveMs, lastSeenMs ?: 0L),
            peerHidesLastSeen = hLs,
            peerHidesAvatar = hAv,
            peerHidesBio = hBio,
            peerHidesBirthday = hBd,
            allowVoice = if (blocked) false else (allowVoice ?: prev.allowVoice),
            allowVideo = if (blocked) false else (allowVideo ?: prev.allowVideo),
            allowCalls = if (blocked) false else (allowCalls ?: prev.allowCalls),
            allowTyping = if (blocked) false else (allowTyping ?: prev.allowTyping),
            invitePolicy = if (blocked) "NOBODY" else (invitePolicy?.trim()?.uppercase()?.takeIf { it in setOf("EVERYBODY", "CONTACTS", "NOBODY") } ?: prev.invitePolicy),
            isBlockedByPeer = blocked,
            isDeleted = false
        )
        putForAllKeys(updated.publicId.ifBlank { canonical }, updated.masterVkHex.ifBlank { vk }, updated)
    }

    fun markAccountDeleted(rawPeerId: String, masterVkHex: String = "") {
        val pid = normalize(rawPeerId)
        val vk = normalize(masterVkHex)
        val canonical = pid.ifBlank { resolveCanonicalId(vk) }
        if (canonical.isBlank() && vk.isBlank()) return
        val wiped = PeerRemoteState(
            publicId = canonical,
            masterVkHex = vk,
            displayName = "",
            handle = "",
            bio = "",
            birthday = "",
            avatarSpec = "",
            hasServerPresence = true,
            isOnline = false,
            lastActiveMs = 0L,
            peerHidesLastSeen = false,
            peerHidesAvatar = true,
            peerHidesBio = true,
            peerHidesBirthday = true,
            allowVoice = false,
            allowVideo = false,
            allowCalls = false,
            allowTyping = false,
            isBlockedByPeer = false,
            isDeleted = true
        )
        putForAllKeys(canonical, vk, wiped)
    }

    fun getPeerState(
        rawPeerId: String,
        fallbackFingerprint: String = "",
        snapshot: Map<String, PeerRemoteState> = _peerStates.value
    ): PeerRemoteState {
        val k1 = normalize(rawPeerId)
        val c1 = resolveCanonicalId(k1)
        val k2 = normalize(fallbackFingerprint)
        val c2 = resolveCanonicalId(k2)
        return snapshot[k1]
            ?: snapshot[c1]
            ?: (if (k2.isNotBlank()) snapshot[k2] else null)
            ?: (if (c2.isNotBlank()) snapshot[c2] else null)
            ?: PeerRemoteState()
    }

    fun formatStatusLine(
        rawPeerId: String,
        isOnlineFallback: Boolean,
        lastMessageEpochMs: Long,
        isPeerInContacts: Boolean,
        myPolicy: PrivacyPolicyState = PrivacyPolicyStore.state.value,
        snapshot: Map<String, PeerRemoteState> = _peerStates.value,
        fallbackFingerprint: String = "",
        isRu: Boolean = true,
        isDeleted: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        isLocalOnline: Boolean = true
    ): String {
        val remote = getPeerState(rawPeerId, fallbackFingerprint, snapshot)
        val effectiveDeleted = isDeleted ||
            remote.isDeleted ||
            DeletedAccountsStore.isDeleted(rawPeerId) ||
            DeletedAccountsStore.isDeleted(fallbackFingerprint) ||
            DeletedAccountsStore.isDeleted(remote.publicId)
        val longTimeAgoLabel = if (isRu) "был(а) давно" else "last seen a long time ago"
        if (effectiveDeleted) {
            return longTimeAgoLabel
        }

        val canonicalKey = remote.publicId.ifBlank { resolveCanonicalId(rawPeerId) }
        val allowByMyPolicy = PrivacyPolicyStore.isAllowedForPeer(
            PrivacyRuleKey.LAST_SEEN,
            canonicalKey,
            isPeerInContacts
        )
        val recentlyLabel = if (isRu) "был(а) недавно" else "last seen recently"
        val onlineLabel = if (isRu) "в сети" else "online"

        if (!allowByMyPolicy || remote.peerHidesLastSeen) {
            return recentlyLabel
        }

        if (!isLocalOnline) {
            return if (isRu) "ожидание сети" else "waiting for network"
        }

        val effectiveOnline = if (remote.hasServerPresence) remote.isOnline else isOnlineFallback
        if (effectiveOnline) {
            return onlineLabel
        }

        val lastSeenMs = maxOf(remote.lastActiveMs, lastMessageEpochMs)
        if (lastSeenMs <= 0L) {
            return recentlyLabel
        }

        val elapsedMs = nowMs - lastSeenMs
        if (elapsedMs >= LONG_TIME_AGO_THRESHOLD_MS) {
            return longTimeAgoLabel
        }

        val calNow = Calendar.getInstance().apply { timeInMillis = nowMs }
        val calSeen = Calendar.getInstance().apply { timeInMillis = lastSeenMs }
        val sameDay = calNow.get(Calendar.YEAR) == calSeen.get(Calendar.YEAR) &&
            calNow.get(Calendar.DAY_OF_YEAR) == calSeen.get(Calendar.DAY_OF_YEAR)
        val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(lastSeenMs))
        return if (sameDay) {
            if (isRu) "был(а) в $timeFmt" else "last seen at $timeFmt"
        } else {
            val dateFmt = SimpleDateFormat("dd.MM", Locale.getDefault()).format(Date(lastSeenMs))
            if (isRu) "был(а) $dateFmt в $timeFmt" else "last seen $dateFmt at $timeFmt"
        }
    }

    fun normalize(raw: String): String =
        raw.trim().lowercase().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x")
}
