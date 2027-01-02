package com.anongram.app.features.chats.mainmenu.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.features.chats.data.ChatListCountStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.ceil

internal val ChatListHeaderHeight = 62.dp
private val AvatarSize = 46.dp
private val RowVerticalPadding = 10.dp
private val RowHeight = AvatarSize + RowVerticalPadding * 2

@Composable
internal fun ChatListSkeleton(accountScope: String) {
    val app = LocalContext.current.applicationContext
    var showRows by remember(accountScope) { mutableStateOf(false) }
    var savedCount by remember(accountScope) { mutableStateOf<Int?>(null) }
    LaunchedEffect(app, accountScope) {
        delay(120)
        savedCount = withContext(Dispatchers.IO) {
            runCatching { ChatListCountStore.read(app, accountScope) }.getOrNull()
        }
        showRows = true
    }

    AnonGramScreenSurface(applySystemBarsPadding = false) {
        val scheme = LocalAnonGramScheme.current
        val topPadding = WindowInsets.statusBars
            .asPaddingValues().calculateTopPadding() + ChatListHeaderHeight
        BoxWithConstraints(Modifier.fillMaxSize().background(scheme.background)) {
            if (!showRows) return@BoxWithConstraints
            val viewportRows = ceil(((maxHeight - topPadding) / RowHeight).toDouble()).toInt().coerceAtLeast(1)
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = topPadding, bottom = 112.dp),
                userScrollEnabled = false
            ) {
                items(savedCount ?: viewportRows) { index ->
                    ChatListSkeletonRow(index)
                }
            }
        }
    }
}

@Composable
private fun ChatListSkeletonRow(index: Int) {
    val scheme = LocalAnonGramScheme.current
    val title = scheme.textPrimary.copy(alpha = 0.13f)
    val preview = scheme.textPrimary.copy(alpha = 0.08f)
    Row(
        modifier = Modifier.fillMaxWidth().height(RowHeight).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(AvatarSize).background(title, CircleShape))
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            SkeletonBar(Modifier.fillMaxWidth(if (index % 2 == 0) 0.42f else 0.3f), title)
            Spacer(Modifier.height(8.dp))
            SkeletonBar(Modifier.fillMaxWidth(if (index % 3 == 0) 0.74f else 0.62f), preview)
        }
        Spacer(Modifier.width(24.dp))
        SkeletonBar(Modifier.align(Alignment.Top).padding(top = 15.dp).width(32.dp), preview)
    }
}

@Composable
private fun SkeletonBar(modifier: Modifier, color: Color) {
    Box(modifier.height(9.dp).background(color, CircleShape))
}
