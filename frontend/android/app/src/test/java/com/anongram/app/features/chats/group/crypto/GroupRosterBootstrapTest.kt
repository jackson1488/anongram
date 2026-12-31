package com.anongram.app.features.chats.group.crypto

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupRosterBootstrapTest {
    @Test
    fun savedOwnerVerifiesAnOwnerSignedFirstCheckpointWithoutCode() {
        assertTrue(GroupRosterBootstrap.canAccept("owner", "owner", true, "", "digest", null))
    }

    @Test
    fun savedOwnerCannotBeReplacedByACheckpoint() {
        assertFalse(GroupRosterBootstrap.canAccept("owner", "other", true, "", "digest", "digest"))
    }

    @Test
    fun permissionToBootstrapDoesNotSkipTheSignedHistory() {
        assertFalse(GroupRosterBootstrap.canAccept("owner", "owner", false, "parent", "digest", null))
        assertFalse(GroupRosterBootstrap.canAccept("owner", "owner", true, "parent", "digest", null))
    }

    @Test
    fun aNewDeviceWithoutAnchorNeedsTheExactCurrentCode() {
        assertFalse(GroupRosterBootstrap.canAccept(null, "owner", true, "", "digest", null))
        assertFalse(GroupRosterBootstrap.canAccept(null, "owner", true, "", "digest", "old"))
        assertTrue(GroupRosterBootstrap.canAccept(null, "owner", false, "parent", "digest", " DIGEST "))
    }
}
