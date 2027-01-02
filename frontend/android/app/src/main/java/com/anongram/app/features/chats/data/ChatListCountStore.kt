package com.anongram.app.features.chats.data

import android.content.Context
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.features.auth.data.crypto.KeystoreVault

/** Only the number of rows is needed before the encrypted chat database opens. */
internal object ChatListCountStore {
    private const val KEY = "count"

    fun read(context: Context, scope: String): Int? {
        if (scope == "default") return null
        val sealed = prefs(context, scope).getString(KEY, null) ?: return null
        val value = KeystoreVault(context).openNotificationProfile(sealed) ?: return null
        val prefix = "$scope:"
        return value.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)
            ?.toIntOrNull()?.takeIf { it >= 0 }
    }

    fun write(context: Context, scope: String, count: Int) {
        if (scope == "default" || read(context, scope) == count) return
        runCatching {
            val sealed = KeystoreVault(context).sealNotificationProfile("$scope:$count")
            prefs(context, scope).edit().putString(KEY, sealed).apply()
        }
    }

    private fun prefs(context: Context, scope: String) = context.applicationContext.getSharedPreferences(
        AnonGramEncryptedDb.scopedPrefsName("anongram_chat_list_count", scope), Context.MODE_PRIVATE
    )
}
