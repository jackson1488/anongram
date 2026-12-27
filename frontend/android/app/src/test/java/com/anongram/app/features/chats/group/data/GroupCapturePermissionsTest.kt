package com.anongram.app.features.chats.group.data

import com.anongram.app.features.chats.group.domain.GroupDetailsUi
import com.anongram.app.features.chats.group.domain.GroupMemberRole
import com.anongram.app.features.chats.group.domain.GroupMemberUi
import com.anongram.app.features.chats.group.domain.GroupPermissionsUi
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupCapturePermissionsTest {
    @Test
    fun groupCaptureRestrictionAlsoAppliesToTheOwner() {
        val owner = GroupMemberUi("owner", "Owner", role = GroupMemberRole.OWNER)
        val member = GroupMemberUi("member", "Member", customPermissions = GroupPermissionsUi())
        val group = GroupDetailsUi(
            groupId = "group",
            title = "Group",
            permissions = GroupPermissionsUi(blockScreenshots = true),
            members = listOf(owner, member)
        )

        assertTrue(DbGroupRepository.effectivePermissionsFor(group, owner.id).blockScreenshots)
        assertTrue(DbGroupRepository.effectivePermissionsFor(group, member.id).blockScreenshots)
        assertFalse(
            DbGroupRepository.effectivePermissionsFor(
                group.copy(permissions = GroupPermissionsUi()), owner.id
            ).blockScreenshots
        )
    }
}
