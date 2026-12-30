package com.anongram.app.features.chats.messages.data

import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.chats.group.crypto.GroupRosterTrust
import com.anongram.app.features.chats.group.data.DbGroupRepository
import com.anongram.app.features.chats.messages.domain.MessageAttachment

internal fun canSendGroupContent(chatId: String, text: String, attachment: MessageAttachment?): Boolean {
    val group = DbGroupRepository.groupsFlow.value[chatId] ?: return true
    val context = AnonGramEncryptedDb.getAppContextOrNull() ?: return false
    val vault = KeystoreVault(context)
    if (group.viewerBanned || (group.deliveryDevices == "MASTER_ONLY" && !vault.isMasterDevice())) return false
    val publicId = vault.loadIdentity()?.publicId ?: return false
    val deviceId = vault.loadDeviceIdHex() ?: return false
    val roster = GroupRosterTrust.current(group) ?: return false
    if (roster.key(publicId, deviceId) == null) return false
    if (group.members.none { it.id.equals(publicId, ignoreCase = true) }) return false
    return DbGroupRepository.effectivePermissionsFor(group, publicId).allowsMessage(text, attachment)
}
