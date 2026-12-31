package com.anongram.app.features.chats.group.crypto

import com.anongram.app.features.qr.domain.QrScanPayload
import com.anongram.app.features.qr.domain.UniversalQrRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class GroupTrustedInviteTest {
    @Test
    fun qrRouterPreservesTheTrustedLinkWhileTheApiUsesOnlyThePublicCode() {
        val code = "a".repeat(24)
        val groupId = "b".repeat(32)
        val owner = "c".repeat(64)
        val secret = "e".repeat(64)
        val link = "anongram://group-invite/$code#1.$groupId.$owner.2.${"d".repeat(64)}.$owner.$groupId.$secret.${"f".repeat(128)}"

        val route = UniversalQrRouter.parse(link) as QrScanPayload.GroupTarget
        assertEquals(link, route.inviteCode)
        assertEquals(code, GroupTrustedInvite.code(link))
        assertEquals(groupId, GroupTrustedInvite.parse(link)?.groupId)
        assertFalse(GroupTrustedInvite.parse(link).toString().contains(secret))
        assertNull(GroupTrustedInvite.parse(link.substringBefore('#')))
        assertNull(GroupTrustedInvite.parse(link.replace("group-invite", "group-invite.example")))
    }
}
