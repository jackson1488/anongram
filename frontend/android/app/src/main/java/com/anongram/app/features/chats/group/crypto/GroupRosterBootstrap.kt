package com.anongram.app.features.chats.group.crypto

/** Evaluates an already verified checkpoint or a digest explicitly confirmed out of band. */
internal object GroupRosterBootstrap {
    fun canAccept(
        pinnedOwner: String?,
        checkpointOwner: String,
        ownerSigned: Boolean,
        parentDigest: String,
        digest: String,
        confirmationCode: String?
    ): Boolean {
        if (pinnedOwner != null && pinnedOwner != checkpointOwner) return false
        if (digest.equals(confirmationCode?.trim(), ignoreCase = true)) return true
        return pinnedOwner != null && ownerSigned && parentDigest.isEmpty()
    }
}
