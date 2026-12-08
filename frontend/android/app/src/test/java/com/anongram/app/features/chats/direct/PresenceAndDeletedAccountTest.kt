package com.anongram.app.features.chats.direct

import com.anongram.app.features.contacts.common.Contact
import com.anongram.app.features.contacts.data.InMemoryContactRepository
import com.anongram.app.features.profile.appearance.ProfileAppearanceState
import com.anongram.app.features.profile.appearance.ProfileAppearanceStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Юнит-тесты с ускоренным таймлайном для:
 * 1) перехода статуса активности в «был(а) давно» / «last seen a long time ago» ровно через 1 месяц (30 дней);
 * 2) физического удаления аватара, биографии, имени и @username удалённого аккаунта при сохранении ключа и статуса «был(а) давно».
 */
class PresenceAndDeletedAccountTest {

    @Test
    fun acceleratedTimelineTransitionsToLongTimeAgoAfterOneMonth() {
        val peerPid = "aabbccddeeff00112233445566778899"
        val t0 = 1_760_000_000_000L // базовая точка времени

        PeerPresenceStore.applyFullPeerSnapshot(
            publicId = peerPid,
            displayName = "Alice",
            handle = "@alice",
            bio = "Crypto notes",
            avatarSpec = "emoji|🐱",
            online = false,
            lastSeenMs = t0,
            hideLastSeen = false
        )

        // T + 2 часа (тот же день): точное время HH:mm, НЕ «давно»
        val plus2h = t0 + 2L * 60L * 60L * 1000L
        val statusSameDayRu = PeerPresenceStore.formatStatusLine(
            rawPeerId = peerPid,
            isOnlineFallback = false,
            lastMessageEpochMs = t0,
            isPeerInContacts = true,
            isRu = true,
            nowMs = plus2h
        )
        assertTrue(statusSameDayRu.startsWith("был(а) в "))
        assertNotEquals("был(а) давно", statusSameDayRu)

        // T + 29 дней 23 часа 59 минут (< 1 месяца): ещё отображается дата dd.MM в HH:mm
        val justBeforeMonth = t0 + PeerPresenceStore.LONG_TIME_AGO_THRESHOLD_MS - 60_000L
        val status29DaysRu = PeerPresenceStore.formatStatusLine(
            rawPeerId = peerPid,
            isOnlineFallback = false,
            lastMessageEpochMs = t0,
            isPeerInContacts = true,
            isRu = true,
            nowMs = justBeforeMonth
        )
        val status29DaysEn = PeerPresenceStore.formatStatusLine(
            rawPeerId = peerPid,
            isOnlineFallback = false,
            lastMessageEpochMs = t0,
            isPeerInContacts = true,
            isRu = false,
            nowMs = justBeforeMonth
        )
        assertTrue(status29DaysRu.contains(" в "))
        assertNotEquals("был(а) давно", status29DaysRu)
        assertNotEquals("last seen a long time ago", status29DaysEn)

        // T + 30 дней ровно (1 месяц): статус становится «был(а) давно» / «last seen a long time ago»
        val atOneMonth = t0 + PeerPresenceStore.LONG_TIME_AGO_THRESHOLD_MS
        val status1MonthRu = PeerPresenceStore.formatStatusLine(
            rawPeerId = peerPid,
            isOnlineFallback = false,
            lastMessageEpochMs = t0,
            isPeerInContacts = true,
            isRu = true,
            nowMs = atOneMonth
        )
        val status1MonthEn = PeerPresenceStore.formatStatusLine(
            rawPeerId = peerPid,
            isOnlineFallback = false,
            lastMessageEpochMs = t0,
            isPeerInContacts = true,
            isRu = false,
            nowMs = atOneMonth
        )
        assertEquals("был(а) давно", status1MonthRu)
        assertEquals("last seen a long time ago", status1MonthEn)

        // T + 90 дней: статус остаётся «был(а) давно»
        val status90DaysRu = PeerPresenceStore.formatStatusLine(
            rawPeerId = peerPid,
            isOnlineFallback = false,
            lastMessageEpochMs = t0,
            isPeerInContacts = true,
            isRu = true,
            nowMs = t0 + 90L * 24L * 60L * 60L * 1000L
        )
        assertEquals("был(а) давно", status90DaysRu)
    }

    @Test
    fun deletedAccountPhysicallyWipesAvatarBioHandleAndShowsLongTimeAgo() {
        val peerPid = "11223344556677889900aabbccddeeff"
        val peerVk = "ffeeddccbbaa00998877665544332211"
        val tNow = 1_760_005_000_000L

        // До удаления аккаунт имеет фото-аватар, имя, @username, биографию и оформление профиля
        PeerPresenceStore.applyFullPeerSnapshot(
            publicId = peerPid,
            masterVkHex = peerVk,
            displayName = "Bob",
            handle = "@bob_secret",
            bio = "Private bio that must disappear",
            birthday = "12.04",
            avatarSpec = "img|deadbeefcafebabe",
            online = true,
            lastSeenMs = tNow
        )
        ProfileAppearanceStore.applyRemotePeerAppearanceState(
            peerPid,
            ProfileAppearanceState(colorPresetId = "crimson", backgroundEmoji = "🔥")
        )
        InMemoryContactRepository.upsertSavedContact(
            Contact(
                id = "dm_$peerPid",
                name = "Bob Friend",
                fingerprint = peerPid,
                isOnline = true,
                isSasVerified = true,
                handle = "@bob_secret",
                bio = "Private bio that must disappear",
                publicIdHex = peerPid,
                note = "",
                avatarUri = "img|deadbeefcafebabe",
                avatarResId = 42
            )
        )

        // Симулируем удаление аккаунта собеседником
        DeletedAccountsStore.markDeleted(null, peerPid)
        DeletedAccountsStore.markDeleted(null, peerVk)
        PeerPresenceStore.markAccountDeleted(peerPid, peerVk)
        ProfileAppearanceStore.clearPeerAppearance(peerPid, peerVk)
        InMemoryContactRepository.wipeDeletedPeerByPublicId(peerPid, peerVk)

        assertTrue(DeletedAccountsStore.isDeleted(peerPid))
        assertTrue(DeletedAccountsStore.isDeleted(peerVk))

        // В PeerPresenceStore все профильные данные затёрты, остался только ключ
        val wipedState = PeerPresenceStore.getPeerState(peerPid, peerVk)
        assertTrue(wipedState.isDeleted)
        assertFalse(wipedState.isOnline)
        assertEquals("", wipedState.avatarSpec)
        assertEquals("", wipedState.bio)
        assertEquals("", wipedState.birthday)
        assertEquals("", wipedState.handle)
        assertEquals("", wipedState.displayName)
        assertEquals(peerPid, wipedState.publicId)

        // В локальном контакте физически очищены avatarUri, avatarResId, bio и @handle, ключ сохранён
        val storedContact = InMemoryContactRepository.contactsFlow.value.firstOrNull { it.publicIdHex == peerPid }!!
        assertNull(storedContact.avatarUri)
        assertNull(storedContact.avatarResId)
        assertNull(storedContact.bio)
        assertNull(storedContact.handle)
        assertFalse(storedContact.isOnline)
        assertEquals(peerPid, storedContact.fingerprint)

        // Оформление обложки тоже очищено
        val clearedAppearance = ProfileAppearanceStore.appearanceForPeer(peerPid)
        assertNull(clearedAppearance.colorPresetId)
        assertNull(clearedAppearance.backgroundEmoji)

        // Статус для удалённого аккаунта сразу «был(а) давно» / «last seen a long time ago»
        assertEquals(
            "был(а) давно",
            PeerPresenceStore.formatStatusLine(
                rawPeerId = peerPid,
                isOnlineFallback = true,
                lastMessageEpochMs = tNow,
                isPeerInContacts = true,
                isRu = true,
                nowMs = tNow + 1_000L
            )
        )
        assertEquals(
            "last seen a long time ago",
            PeerPresenceStore.formatStatusLine(
                rawPeerId = peerPid,
                isOnlineFallback = true,
                lastMessageEpochMs = tNow,
                isPeerInContacts = true,
                isRu = false,
                nowMs = tNow + 1_000L
            )
        )
    }

    @Test
    fun livePresenceAndUnmarkActiveRestoreFalseDeletedPeerState() {
        val peerPid = "99887766554433221100ffeeddccbbaa"
        val peerVk = "00112233445566778899aabbccddeeff"
        val now = 1_760_005_000_000L

        DeletedAccountsStore.markDeleted(null, peerPid)
        PeerPresenceStore.markAccountDeleted(peerPid, peerVk)
        assertTrue(DeletedAccountsStore.isDeleted(peerPid))
        assertTrue(PeerPresenceStore.getPeerState(peerPid).isDeleted)

        DeletedAccountsStore.unmarkActive(null, peerPid, peerVk)
        PeerPresenceStore.markActive(peerPid, epochMs = now, online = true, masterVkHex = peerVk)

        assertFalse(DeletedAccountsStore.isDeleted(peerPid))
        val restored = PeerPresenceStore.getPeerState(peerPid)
        assertFalse(restored.isDeleted)
        assertTrue(restored.isOnline)
    }
}
