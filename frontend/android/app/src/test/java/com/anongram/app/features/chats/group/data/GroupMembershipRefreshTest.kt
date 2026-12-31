package com.anongram.app.features.chats.group.data

import com.anongram.app.features.chats.group.domain.GroupDetailsUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupMembershipRefreshTest {
    private val group = GroupDetailsUi("new-group", "New group")

    @Test
    fun addsGroupFromMembershipListWithoutWaitingForMessages() {
        val changes = GroupMembershipRefresh.reconcile(emptyMap(), emptyMap(), listOf(group), emptySet())

        assertEquals(listOf(group), changes.upserts)
        assertTrue(changes.removals.isEmpty())
    }

    @Test
    fun olderResponseCannotUndoLiveMembershipUpdate() {
        val before = mapOf(group.groupId to group)
        val live = group.copy(epoch = group.epoch + 1)
        val current = mapOf(group.groupId to live)

        val omittedFromResponse = GroupMembershipRefresh.reconcile(before, current, emptyList(), emptySet())
        val staleSnapshot = GroupMembershipRefresh.reconcile(before, current, listOf(group), emptySet())

        assertTrue(omittedFromResponse.removals.isEmpty())
        assertTrue(staleSnapshot.upserts.isEmpty())
    }

    @Test
    fun removesAnUnchangedGroupMissingFromAnAuthoritativeList() {
        val current = mapOf(group.groupId to group)
        val changes = GroupMembershipRefresh.reconcile(current, current, emptyList(), emptySet())
        val pending = GroupMembershipRefresh.reconcile(current, current, emptyList(), setOf(group.groupId))

        assertEquals(setOf(group.groupId), changes.removals)
        assertTrue(pending.removals.isEmpty())
    }
}
