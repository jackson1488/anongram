package com.anongram.app.features.chats.mainmenu.components

import androidx.compose.runtime.Composable
import com.anongram.app.features.chats.state.ChatListUiState
import com.anongram.app.features.chats.state.ChatListViewModel
import com.anongram.app.features.chats.saved.ui.SavedDeleteConfirmation
import com.anongram.app.features.chats.saved.ui.SavedDeleteKind

/**
 * Единая точка показа диалогов/листов списка чатов — используется и главным
 * меню, и экраном архива, чтобы режим выбора вёл себя одинаково везде.
 */
@Composable
internal fun ChatListDialogs(
    state: ChatListUiState,
    viewModel: ChatListViewModel
) {
    state.muteSheetFor?.let {
        MuteDurationSheet(
            onSelect = viewModel::muteFor,
            onDismiss = viewModel::dismissMuteSheet
        )
    }

    state.deleteDialogFor?.let { ids ->
        if (ids.size == 1 && "0" in ids) {
            SavedDeleteConfirmation(
                kind = SavedDeleteKind.DELETE_CHAT,
                onConfirm = { viewModel.confirmDeleteSessions(false) },
                onDismiss = viewModel::dismissDeleteDialog
            )
        } else DeleteSessionsDialog(
            sessions = state.sessions.filter { it.id in ids },
            onConfirm = viewModel::confirmDeleteSessions,
            onDismiss = viewModel::dismissDeleteDialog
        )
    }

    state.clearDialogFor?.let { ids ->
        if (ids.size == 1 && "0" in ids) {
            SavedDeleteConfirmation(
                kind = SavedDeleteKind.CLEAR_HISTORY,
                onConfirm = { viewModel.confirmClearHistory(false) },
                onDismiss = viewModel::dismissClearDialog
            )
        } else ClearHistoryDialog(
            sessions = state.sessions.filter { it.id in ids },
            onConfirm = viewModel::confirmClearHistory,
            onDismiss = viewModel::dismissClearDialog
        )
    }
}
