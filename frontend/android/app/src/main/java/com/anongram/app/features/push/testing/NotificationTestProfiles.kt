package com.anongram.app.features.push.testing

import android.content.Context
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.chats.direct.PeerPresenceStore
import com.anongram.app.features.contacts.common.Contact

internal object NotificationTestProfiles {
    data class Profile(val id: String, val title: String, val cachedAvatar: String?)

    fun contact(contact: Contact): Profile? {
        val id = (contact.publicIdHex.ifBlank { contact.fingerprint }).trim()
            .removePrefix("0x").removePrefix("dm_").removePrefix("p2p_")
        return Profile(id, contact.name, contact.avatarUri).takeIf { id.matches(Regex("[a-fA-F0-9]{32,64}")) }
    }

    fun own(context: Context): Profile? = KeystoreVault(context).loadIdentity()?.let {
        Profile(it.publicId, it.nickname, it.avatarUri)
    }

    suspend fun fetchAvatar(context: Context, profile: Profile): String? {
        if (PeerPresenceStore.getPeerState(profile.id).peerHidesAvatar) return null
        return AuthRemoteApi.fetchAccountAvatar(context, profile.id).fold(
            onSuccess = { (avatar, _) -> avatar.takeIf { it.isNotBlank() } },
            onFailure = { profile.cachedAvatar }
        )
    }
}
