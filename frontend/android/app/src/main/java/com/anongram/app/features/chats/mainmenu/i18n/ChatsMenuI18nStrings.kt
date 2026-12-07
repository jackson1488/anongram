package com.anongram.app.features.chats.mainmenu.i18n

/**
 * Контракт локализации главного меню чатов и режима выбора (RU / EN).
 */
interface ChatsMenuI18nStrings {
    val searchPlaceholder: String
    val selectChats: String
    val menu: String
    val back: String
    val exitSelection: String
    val selectionActions: String
    val pin: String
    val unpin: String
    val mute: String
    val unmute: String
    val delete: String
    val toArchive: String
    val fromArchive: String
    val markRead: String
    val clearHistory: String
    val selected: String
    val archiveTitle: String
    val emptyChatsTitle: String
    val emptyChatsSubtitle: String
    val newMessage: String
    val draftPrefix: String
    val leaveGroup: String
    val blockPeer: String
    val addAccount: String
    val addContact: String
    val cancel: String
    val clearHistoryTitle: String
    val clearHistorySingle: (String) -> String
    val clearHistoryMultiple: (Int) -> String
    val alsoClearForPeer: String
    val clearAction: String
    val deleteChatsTitle: String
    val leaveGroupDesc: String
    val burnOtpDesc: String
    val deleteDirectDesc: String
    val selectedChatsCount: (Int) -> String
    val burnAction: String
    val alsoDeleteForPeer: String
}
