package com.anongram.app.features.chats.input.recording

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.anongram.app.core.db.AnonGramEncryptedDb
import kotlinx.coroutines.delay

/** Each recording mode has one on-device, account-scoped review hint for life. */
internal enum class RecordingReviewHintMode { VOICE, VIDEO }

private object RecordingReviewHintStore {
    @Synchronized
    fun claim(context: Context, accountScope: String, mode: RecordingReviewHintMode): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(
            AnonGramEncryptedDb.scopedPrefsName("recording_review_hints", accountScope),
            Context.MODE_PRIVATE
        )
        val key = mode.name.lowercase()
        if (prefs.getBoolean(key, false)) return false
        return prefs.edit().putBoolean(key, true).commit()
    }
}

@Composable
internal fun rememberRecordingReviewHint(
    mode: RecordingReviewHintMode,
    active: Boolean
): MutableState<Boolean> {
    val context = LocalContext.current
    val scope by AnonGramEncryptedDb.scopeStateFlow.collectAsState()
    val visible = remember(scope.scope, scope.epoch, mode) { mutableStateOf(false) }
    LaunchedEffect(scope.scope, scope.epoch, mode, active) {
        visible.value = false
        if (active && scope.unlocked &&
            RecordingReviewHintStore.claim(context, scope.scope, mode)) {
            visible.value = true
            delay(10_000L)
            visible.value = false
        }
    }
    return visible
}
