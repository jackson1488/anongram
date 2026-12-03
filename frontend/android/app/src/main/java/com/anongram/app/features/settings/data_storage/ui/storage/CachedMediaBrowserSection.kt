package com.anongram.app.features.settings.data_storage.ui.storage

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.chats.attach.tabs.gallery.loadMediaThumbnail
import com.anongram.app.features.chats.media.data.IndexedMediaEntry
import com.anongram.app.features.chats.media.data.MediaVaultCategory
import com.anongram.app.features.chats.media.data.MediaVaultManager
import com.anongram.app.features.profile.avatar.AnonPeerAvatarContent
import com.anongram.app.features.settings.data_storage.data.StorageUsageManager
import com.anongram.app.features.settings.data_storage.domain.ChatStorageSummary
import com.anongram.app.features.settings.data_storage.i18n.DataStorageI18n
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Секция вкладок «Чаты / Медиа / Файлы / Музыка»:
 * - Медиа отсортированы от новых сверху к старым снизу (`createdAt DESC`);
 * - Долгое нажатие открывает чистое меню БЕЗ блюра и БЕЗ лишнего бара («Выбрать» / «Показать в чате»).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CachedMediaBrowserSection(
    showChatsTab: Boolean,
    chatSummaries: List<ChatStorageSummary>,
    entriesNewestFirst: List<IndexedMediaEntry>,
    selectedFileIds: Set<String>,
    isRu: Boolean,
    onToggleSelectFile: (String) -> Unit,
    onOpenChatStorage: (ChatStorageSummary) -> Unit = {},
    onShowInChat: (String) -> Unit,
    onPreviewEntry: (IndexedMediaEntry) -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val strings = DataStorageI18n.current

    val mediaItems = remember(entriesNewestFirst) {
        entriesNewestFirst.filter {
            it.category == MediaVaultCategory.PHOTO ||
                it.category == MediaVaultCategory.VIDEO ||
                it.category == MediaVaultCategory.VIDEO_NOTES
        }.sortedByDescending { it.createdAt }
    }
    val fileItems = remember(entriesNewestFirst) {
        entriesNewestFirst.filter { it.category == MediaVaultCategory.FILES }
            .sortedByDescending { it.createdAt }
    }
    val musicItems = remember(entriesNewestFirst) {
        entriesNewestFirst.filter {
            it.category == MediaVaultCategory.MUSIC || it.category == MediaVaultCategory.VOICE
        }.sortedByDescending { it.createdAt }
    }

    // На главном экране (showChatsTab = true) показываем все 4 базовые вкладки;
    // внутри конкретного чата (showChatsTab = false) — адаптивно только непустые вкладки.
    val visibleTabKeys = remember(showChatsTab, chatSummaries.size, mediaItems.size, fileItems.size, musicItems.size) {
        if (showChatsTab) {
            listOf(0, 1, 2, 3)
        } else {
            buildList {
                if (mediaItems.isNotEmpty()) add(1)
                if (fileItems.isNotEmpty()) add(2)
                if (musicItems.isNotEmpty()) add(3)
            }
        }
    }
    var selectedTabKey by remember(showChatsTab) { mutableIntStateOf(visibleTabKeys.firstOrNull() ?: 0) }
    val activeTabKey = if (selectedTabKey in visibleTabKeys) selectedTabKey else (visibleTabKeys.firstOrNull() ?: -1)

    fun tabLabel(key: Int): String = when (key) {
        0 -> strings.tabChats
        1 -> strings.tabMedia
        2 -> strings.tabFiles
        else -> strings.tabMusic
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        if (visibleTabKeys.isEmpty()) {
            EmptyStoragePlaceholder(strings.emptyMediaLabel)
            return@Column
        }

        // Пилюли адаптивных вкладок (только непустые)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(scheme.card)
                .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            visibleTabKeys.forEach { key ->
                val active = activeTabKey == key
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(18.dp))
                        .background(if (active) scheme.accent.copy(alpha = 0.24f) else Color.Transparent)
                        .clickable { selectedTabKey = key }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = tabLabel(key),
                        color = if (active) scheme.accent else scheme.textSecondary,
                        fontSize = 13.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        when (activeTabKey) {
            0 -> {
                // Вкладка «Чаты»
                if (chatSummaries.isEmpty()) {
                    EmptyStoragePlaceholder(strings.emptyMediaLabel)
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(22.dp))
                            .background(scheme.card)
                            .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
                    ) {
                        chatSummaries.forEachIndexed { idx, chat ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenChatStorage(chat) }
                                    .padding(horizontal = 14.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(42.dp)
                                        .clip(CircleShape)
                                        .background(scheme.accent.copy(alpha = 0.20f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (chat.chatId == "0") {
                                        Icon(
                                            imageVector = Icons.Outlined.BookmarkBorder,
                                            contentDescription = null,
                                            tint = scheme.accent,
                                            modifier = Modifier.size(22.dp)
                                        )
                                    } else {
                                        AnonPeerAvatarContent(
                                            title = chat.title,
                                            avatarUri = chat.avatarUri,
                                            monogramFontSize = 14.sp,
                                            emojiFontSize = 20.sp,
                                            textColor = scheme.accent,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(
                                    text = chat.title,
                                    color = scheme.textPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = StorageUsageManager.formatSize(chat.totalBytes, isRu),
                                    color = scheme.accent,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            if (idx < chatSummaries.lastIndex) {
                                HorizontalDivider(
                                    color = scheme.divider,
                                    thickness = 0.6.dp,
                                    modifier = Modifier.padding(start = 68.dp)
                                )
                            }
                        }
                    }
                }
            }

            1 -> {
                // Вкладка «Медиа» — сетка 3 колонки, от новых сверху к старым снизу
                if (mediaItems.isEmpty()) {
                    EmptyStoragePlaceholder(strings.emptyMediaLabel)
                } else {
                    val rows = remember(mediaItems) { mediaItems.chunked(3) }
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        rows.forEach { rowItems ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                rowItems.forEach { entry ->
                                    MediaGridCell(
                                        entry = entry,
                                        isSelected = entry.fileId in selectedFileIds,
                                        hasAnySelection = selectedFileIds.isNotEmpty(),
                                        isRu = isRu,
                                        onToggleSelect = { onToggleSelectFile(entry.fileId) },
                                        onShowInChat = { onShowInChat(entry.chatId) },
                                        onPreview = { onPreviewEntry(entry) },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                repeat(3 - rowItems.size) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }

            2 -> {
                // Вкладка «Файлы»
                if (fileItems.isEmpty()) {
                    EmptyStoragePlaceholder(strings.emptyMediaLabel)
                } else {
                    StorageFileList(
                        items = fileItems,
                        selectedFileIds = selectedFileIds,
                        isMusic = false,
                        isRu = isRu,
                        onToggleSelectFile = onToggleSelectFile,
                        onShowInChat = onShowInChat
                    )
                }
            }

            3 -> {
                // Вкладка «Музыка»
                if (musicItems.isEmpty()) {
                    EmptyStoragePlaceholder(strings.emptyMediaLabel)
                } else {
                    StorageFileList(
                        items = musicItems,
                        selectedFileIds = selectedFileIds,
                        isMusic = true,
                        isRu = isRu,
                        onToggleSelectFile = onToggleSelectFile,
                        onShowInChat = onShowInChat
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MediaGridCell(
    entry: IndexedMediaEntry,
    isSelected: Boolean,
    hasAnySelection: Boolean,
    isRu: Boolean,
    onToggleSelect: () -> Unit,
    onShowInChat: () -> Unit,
    onPreview: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = DataStorageI18n.current
    val vaultUri = remember(entry.fileId) { android.net.Uri.parse(MediaVaultManager.buildVaultUri(entry.fileId)) }
    var thumb by remember(entry.fileId) { mutableStateOf<ImageBitmap?>(null) }
    var menuExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(entry.fileId) {
        thumb = withContext(Dispatchers.IO) {
            loadMediaThumbnail(context, vaultUri)?.asImageBitmap()
        }
    }

    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(10.dp))
            .background(scheme.surface)
            .combinedClickable(
                onClick = {
                    if (hasAnySelection) onToggleSelect() else onPreview()
                },
                onLongClick = { menuExpanded = true }
            )
    ) {
        if (thumb != null) {
            Image(
                bitmap = thumb!!,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
        if (entry.category == MediaVaultCategory.VIDEO || entry.category == MediaVaultCategory.VIDEO_NOTES) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.52f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Outlined.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
            }
        }

        // Бейдж размера слева снизу
        Text(
            text = StorageUsageManager.formatSize(entry.sizeBytes, isRu),
            color = Color.White,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(5.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color.Black.copy(alpha = 0.58f))
                .padding(horizontal = 5.dp, vertical = 2.dp)
        )

        // Галочка выбора справа сверху
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(5.dp)
                .size(22.dp)
                .clip(CircleShape)
                .background(if (isSelected) Color(0xFF42C767) else Color.Black.copy(alpha = 0.35f))
                .border(1.5.dp, Color.White, CircleShape)
                .clickable { onToggleSelect() },
            contentAlignment = Alignment.Center
        ) {
            if (isSelected) {
                Icon(Icons.Outlined.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
            }
        }

        // Чистое меню по удержанию (БЕЗ блюра, БЕЗ лишнего бара): только «Выбрать» и «Показать в чате»
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
            modifier = Modifier
                .background(scheme.card, RoundedCornerShape(16.dp))
                .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(16.dp))
        ) {
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.Outlined.CheckCircle, contentDescription = null, tint = scheme.accent, modifier = Modifier.size(18.dp)) },
                text = { Text(strings.selectAction, color = scheme.textPrimary, fontSize = 14.sp) },
                onClick = {
                    menuExpanded = false
                    onToggleSelect()
                }
            )
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.Outlined.ChatBubbleOutline, contentDescription = null, tint = scheme.textPrimary, modifier = Modifier.size(18.dp)) },
                text = { Text(strings.showInChatAction, color = scheme.textPrimary, fontSize = 14.sp) },
                onClick = {
                    menuExpanded = false
                    onShowInChat()
                }
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StorageFileList(
    items: List<IndexedMediaEntry>,
    selectedFileIds: Set<String>,
    isMusic: Boolean,
    isRu: Boolean,
    onToggleSelectFile: (String) -> Unit,
    onShowInChat: (String) -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val strings = DataStorageI18n.current
    val dateFmt = remember(isRu) {
        SimpleDateFormat("dd MMM, HH:mm", if (isRu) Locale("ru") else Locale.US)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(scheme.card)
            .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
    ) {
        items.forEachIndexed { idx, entry ->
            val isSelected = entry.fileId in selectedFileIds
            var menuOpen by remember { mutableStateOf(false) }
            val ext = entry.mimeType.substringAfter("/", "file").take(6).uppercase()
            val fileTitle = "${entry.fileId.take(12)}.${ext.lowercase()}"

            Box {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .combinedClickable(
                            onClick = { onToggleSelectFile(entry.fileId) },
                            onLongClick = { menuOpen = true }
                        )
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(if (isSelected) scheme.accent else Color.Transparent)
                            .border(1.5.dp, if (isSelected) scheme.accent else scheme.textMuted, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isSelected) {
                            Icon(Icons.Outlined.Check, contentDescription = null, tint = scheme.onAccent, modifier = Modifier.size(14.dp))
                        }
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isMusic) Color(0xFFE95866).copy(alpha = 0.22f) else scheme.accent.copy(alpha = 0.20f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (isMusic) Icons.Outlined.MusicNote else Icons.Outlined.Description,
                            contentDescription = null,
                            tint = if (isMusic) Color(0xFFE95866) else scheme.accent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = fileTitle,
                            color = scheme.textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = dateFmt.format(Date(entry.createdAt)),
                            color = scheme.textMuted,
                            fontSize = 11.5.sp
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = StorageUsageManager.formatSize(entry.sizeBytes, isRu),
                        color = scheme.accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                    modifier = Modifier
                        .background(scheme.card, RoundedCornerShape(16.dp))
                        .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(16.dp))
                ) {
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Outlined.CheckCircle, contentDescription = null, tint = scheme.accent, modifier = Modifier.size(18.dp)) },
                        text = { Text(strings.selectAction, color = scheme.textPrimary, fontSize = 14.sp) },
                        onClick = {
                            menuOpen = false
                            onToggleSelectFile(entry.fileId)
                        }
                    )
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Outlined.ChatBubbleOutline, contentDescription = null, tint = scheme.textPrimary, modifier = Modifier.size(18.dp)) },
                        text = { Text(strings.showInChatAction, color = scheme.textPrimary, fontSize = 14.sp) },
                        onClick = {
                            menuOpen = false
                            onShowInChat(entry.chatId)
                        }
                    )
                }
            }
            if (idx < items.lastIndex) {
                HorizontalDivider(color = scheme.divider, thickness = 0.6.dp, modifier = Modifier.padding(start = 76.dp))
            }
        }
    }
}

@Composable
private fun EmptyStoragePlaceholder(text: String) {
    val scheme = LocalAnonGramScheme.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(scheme.card)
            .padding(vertical = 28.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text = text, color = scheme.textMuted, fontSize = 13.5.sp)
    }
}
