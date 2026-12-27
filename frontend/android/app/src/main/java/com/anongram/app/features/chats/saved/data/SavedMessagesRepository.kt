package com.anongram.app.features.chats.saved.data

import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.saved.domain.SAVED_CHAT_ID

/** Reuses the account-scoped SQLCipher message store; collections never create real chats. */
object SavedMessagesRepository {
    fun loadAll(): List<ChatMessage> {
        val account = AnonGramEncryptedDb.activeAccountScope
        val result = arrayListOf<ChatMessage>()
        var before: ChatMessage? = null
        while (AnonGramEncryptedDb.isUnlocked() && AnonGramEncryptedDb.activeAccountScope == account) {
            val page = ChatsDbDao.loadMessagesPage(SAVED_CHAT_ID, before, 256)
            if (page.isEmpty()) break
            result.addAll(page)
            if (page.size < 256) break
            before = page.first()
        }
        if (AnonGramEncryptedDb.activeAccountScope != account || !AnonGramEncryptedDb.isUnlocked()) return emptyList()
        return result.distinctBy { it.id }.sortedWith(compareBy<ChatMessage> { it.epochMs }.thenBy { it.id })
    }
}
