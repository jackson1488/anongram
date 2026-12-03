package com.anongram.app.features.settings.data_storage.ui.storage

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.anongram.app.features.chats.media.player.ChatAudioController
import com.anongram.app.features.profile.avatar.AnonPeerAvatarContent
import com.anongram.app.features.settings.data_storage.data.StorageUsageManager
import com.anongram.app.features.settings.data_storage.domain.ChatStorageSummary
import com.anongram.app.features.settings.data_storage.domain.InstalledModuleStorageItem
import com.anongram.app.features.settings.data_storage.i18n.DataStorageI18n
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal const val STORAGE_TAB_CHATS = 0
internal const val STORAGE_TAB_MEDIA = 1
internal const val STORAGE_TAB_FILES = 2
internal const val STORAGE_TAB_MUSIC = 3
internal const val STORAGE_TAB_VOICE = 4
internal const val STORAGE_TAB_MODULES = 5

@Composable
internal fun StorageTabsPillBar(
    visibleTabKeys: List<Int>,
    activeTabKey: Int,
    onSelectTabKey: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val strings = DataStorageI18n.current
    fun tabLabel(key: Int): String = when (key) {
        STORAGE_TAB_CHATS -> strings.tabChats
        STORAGE_TAB_MEDIA -> strings.tabMedia
        STORAGE_TAB_FILES -> strings.tabFiles
        STORAGE_TAB_MUSIC -> strings.tabMusic
        STORAGE_TAB_VOICE -> strings.tabVoice
        STORAGE_TAB_MODULES -> strings.tabModules
        else -> ""
    }

    val useScroll = visibleTabKeys.size >= 5
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(scheme.card)
            .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
            .then(if (useScroll) Modifier.horizontalScroll(rememberScrollState()) else Modifier)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        visibleTabKeys.forEach { key ->
            val active = activeTabKey == key
            Box(
                modifier = (if (useScroll) Modifier.padding(horizontal = 2.dp) else Modifier.weight(1f))
                    .clip(RoundedCornerShape(18.dp))
                    .background(if (active) scheme.accent.copy(alpha = 0.24f) else Color.Transparent)
                    .clickable { onSelectTabKey(key) }
                    .padding(horizontal = if (useScroll) 12.dp else 4.dp, vertical = 8.dp),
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
}

/**
 * Секция вкладок «Чаты / Медиа / Файлы / Музыка / Голосовые / Модули» с горизонтальным свайпом (HorizontalPager):
 * - Медиа отсортированы от новых сверху к старым снизу (`createdAt DESC`);
 * - Долгое нажатие открывает чистое меню БЕЗ блюра («Выбрать» / «Показать в чате»);
 * - Музыка и голосовые воспроизводятся прямо отсюда (появляются в системной шторке Android).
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
    onPreviewEntry: (IndexedMediaEntry) -> Unit,
    onPlayAudioEntry: (IndexedMediaEntry) -> Unit = {},
    installedModules: List<InstalledModuleStorageItem> = emptyList(),
    selectedModuleIds: Set<String> = emptySet(),
    onToggleSelectModule: (String) -> Unit = {},
    selectedTabKey: Int? = null,
    onSelectTabKey: ((Int) -> Unit)? = null,
    showInternalTabBar: Boolean = true
) {
    val scheme = LocalAnonGramScheme.current
    val strings = DataStorageI18n.current
    val scope = rememberCoroutineScope()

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
        entriesNewestFirst.filter { it.category == MediaVaultCategory.MUSIC }
            .sortedByDescending { it.createdAt }
    }
    val voiceItems = remember(entriesNewestFirst) {
        entriesNewestFirst.filter { it.category == MediaVaultCategory.VOICE }
            .sortedByDescending { it.createdAt }
    }

    val visibleTabKeys = remember(showChatsTab, mediaItems.size, fileItems.size, musicItems.size, voiceItems.size) {
        if (showChatsTab) {
            listOf(
                STORAGE_TAB_CHATS,
                STORAGE_TAB_MEDIA,
                STORAGE_TAB_FILES,
                STORAGE_TAB_MUSIC
            )
        } else {
            buildList {
                if (mediaItems.isNotEmpty()) add(STORAGE_TAB_MEDIA)
                if (fileItems.isNotEmpty()) add(STORAGE_TAB_FILES)
                if (musicItems.isNotEmpty()) add(STORAGE_TAB_MUSIC)
                if (voiceItems.isNotEmpty()) add(STORAGE_TAB_VOICE)
            }
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        if (visibleTabKeys.isEmpty()) {
            EmptyStoragePlaceholder(strings.emptyMediaLabel)
            return@Column
        }

        val pagerState = rememberPagerState(
            initialPage = visibleTabKeys.indexOf(selectedTabKey ?: visibleTabKeys.first()).coerceAtLeast(0),
            pageCount = { visibleTabKeys.size }
        )

        LaunchedEffect(selectedTabKey, visibleTabKeys) {
            val targetIdx = visibleTabKeys.indexOf(selectedTabKey)
            if (targetIdx >= 0 && targetIdx != pagerState.currentPage && !pagerState.isScrollInProgress) {
                pagerState.animateScrollToPage(targetIdx)
            }
        }
        LaunchedEffect(pagerState.settledPage, visibleTabKeys) {
            val currentKey = visibleTabKeys.getOrNull(pagerState.settledPage)
            if (currentKey != null && currentKey != selectedTabKey) {
                onSelectTabKey?.invoke(currentKey)
            }
        }

        val activeKey = visibleTabKeys.getOrElse(pagerState.currentPage) { visibleTabKeys.first() }

        if (showInternalTabBar) {
            StorageTabsPillBar(
                visibleTabKeys = visibleTabKeys,
                activeTabKey = activeKey,
                onSelectTabKey = { key ->
                    val idx = visibleTabKeys.indexOf(key)
                    if (idx >= 0) {
                        onSelectTabKey?.invoke(key)
                        scope.launch { pagerState.animateScrollToPage(idx) }
                    }
                }
            )
            Spacer(modifier = Modifier.height(12.dp))
        }

        val screenH = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp
        val minPagerH = if (showChatsTab) (screenH - 115).coerceAtLeast(620).dp else 280.dp
        HorizontalPager(
            state = pagerState,
            beyondViewportPageCount = 1,
            userScrollEnabled = true,
            verticalAlignment = Alignment.Top,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = minPagerH)
        ) { pageIdx ->
            when (visibleTabKeys.getOrNull(pageIdx)) {
                STORAGE_TAB_CHATS -> {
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

                STORAGE_TAB_MEDIA -> {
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
                                            hasAnySelection = selectedFileIds.isNotEmpty() || selectedModuleIds.isNotEmpty(),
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

                STORAGE_TAB_FILES -> {
                    if (fileItems.isEmpty()) {
                        EmptyStoragePlaceholder(strings.emptyMediaLabel)
                    } else {
                        StorageFileList(
                            items = fileItems,
                            selectedFileIds = selectedFileIds,
                            hasAnySelection = selectedFileIds.isNotEmpty() || selectedModuleIds.isNotEmpty(),
                            mode = StorageListMode.FILES,
                            isRu = isRu,
                            onToggleSelectFile = onToggleSelectFile,
                            onShowInChat = onShowInChat,
                            onPlayAudioEntry = onPlayAudioEntry,
                            onPreviewEntry = onPreviewEntry
                        )
                    }
                }

                STORAGE_TAB_MUSIC -> {
                    if (musicItems.isEmpty()) {
                        EmptyStoragePlaceholder(strings.emptyMediaLabel)
                    } else {
                        StorageFileList(
                            items = musicItems,
                            selectedFileIds = selectedFileIds,
                            hasAnySelection = selectedFileIds.isNotEmpty() || selectedModuleIds.isNotEmpty(),
                            mode = StorageListMode.MUSIC,
                            isRu = isRu,
                            onToggleSelectFile = onToggleSelectFile,
                            onShowInChat = onShowInChat,
                            onPlayAudioEntry = onPlayAudioEntry
                        )
                    }
                }

                STORAGE_TAB_VOICE -> {
                    if (voiceItems.isEmpty()) {
                        EmptyStoragePlaceholder(strings.emptyMediaLabel)
                    } else {
                        StorageFileList(
                            items = voiceItems,
                            selectedFileIds = selectedFileIds,
                            hasAnySelection = selectedFileIds.isNotEmpty() || selectedModuleIds.isNotEmpty(),
                            mode = StorageListMode.VOICE,
                            isRu = isRu,
                            onToggleSelectFile = onToggleSelectFile,
                            onShowInChat = onShowInChat,
                            onPlayAudioEntry = onPlayAudioEntry
                        )
                    }
                }

                STORAGE_TAB_MODULES -> {
                    if (installedModules.isEmpty()) {
                        EmptyStoragePlaceholder(strings.emptyModulesLabel)
                    } else {
                        StorageModulesList(
                            modules = installedModules,
                            selectedModuleIds = selectedModuleIds,
                            isRu = isRu,
                            onToggleSelectModule = onToggleSelectModule
                        )
                    }
                }
            }
        }
    }
}

private enum class StorageListMode { FILES, MUSIC, VOICE }

@Composable
internal fun StorageModulesList(
    modules: List<InstalledModuleStorageItem>,
    selectedModuleIds: Set<String>,
    isRu: Boolean,
    onToggleSelectModule: (String) -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(scheme.card)
            .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
    ) {
        modules.forEachIndexed { idx, mod ->
            val isSelected = mod.id in selectedModuleIds
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleSelectModule(mod.id) }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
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
                        .background(Color(0xFF00ACC1).copy(alpha = 0.22f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Extension,
                        contentDescription = null,
                        tint = Color(0xFF00ACC1),
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = mod.title,
                        color = scheme.textPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = mod.subtitle,
                        color = scheme.textMuted,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = StorageUsageManager.formatSize(mod.sizeBytes, isRu),
                    color = scheme.accent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            if (idx < modules.lastIndex) {
                HorizontalDivider(color = scheme.divider, thickness = 0.6.dp, modifier = Modifier.padding(start = 76.dp))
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
    hasAnySelection: Boolean,
    mode: StorageListMode,
    isRu: Boolean,
    onToggleSelectFile: (String) -> Unit,
    onShowInChat: (String) -> Unit,
    onPlayAudioEntry: (IndexedMediaEntry) -> Unit,
    onPreviewEntry: (IndexedMediaEntry) -> Unit = {}
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = DataStorageI18n.current
    val scope = rememberCoroutineScope()
    val playerState by remember { ChatAudioController.getInstance(context).state }.collectAsState()
    val dateFmt = remember(isRu) {
        SimpleDateFormat("dd MMM, HH:mm", if (isRu) Locale("ru") else Locale.US)
    }

    fun openFileSystemOrViewer(entry: IndexedMediaEntry) {
        val mime = entry.mimeType.lowercase()
        if (mime.startsWith("image/") || mime.startsWith("video/")) {
            onPreviewEntry(entry)
            return
        }
        scope.launch {
            val tmpFile = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = MediaVaultManager.decryptToBytes(entry.fileId, cacheInRam = false, maxBytes = 64 * 1024 * 1024)
                        ?: return@runCatching null
                    val ext = entry.mimeType.substringAfter("/", "bin").substringBefore(";").take(8).ifBlank { "bin" }
                    val dir = java.io.File(context.cacheDir, "open_files").apply { mkdirs() }
                    val out = java.io.File(dir, "${entry.fileId.take(16)}.$ext")
                    out.writeBytes(bytes)
                    out
                }.getOrNull()
            } ?: return@launch
            runCatching {
                val uri = androidx.core.content.FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.provider",
                    tmpFile
                )
                val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, entry.mimeType.ifBlank { "*/*" })
                    addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(android.content.Intent.createChooser(intent, null))
            }
        }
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
            val isPlayable = mode == StorageListMode.MUSIC || mode == StorageListMode.VOICE
            val isThisPlaying = isPlayable &&
                playerState.currentTrack?.id == "storage_${entry.fileId}" &&
                playerState.isPlaying
            var menuOpen by remember { mutableStateOf(false) }
            val ext = entry.mimeType.substringAfter("/", "file").take(6).uppercase()
            val fileTitle = when (mode) {
                StorageListMode.VOICE -> if (isRu) "Голосовое сообщение" else "Voice message"
                StorageListMode.MUSIC -> "Audio ${entry.fileId.take(8)}.${ext.lowercase()}"
                StorageListMode.FILES -> "${entry.fileId.take(12)}.${ext.lowercase()}"
            }

            Box {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .combinedClickable(
                            onClick = {
                                when {
                                    hasAnySelection -> onToggleSelectFile(entry.fileId)
                                    isPlayable -> onPlayAudioEntry(entry)
                                    else -> openFileSystemOrViewer(entry)
                                }
                            },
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
                            .border(1.5.dp, if (isSelected) scheme.accent else scheme.textMuted, CircleShape)
                            .clickable { onToggleSelectFile(entry.fileId) },
                        contentAlignment = Alignment.Center
                    ) {
                        if (isSelected) {
                            Icon(Icons.Outlined.Check, contentDescription = null, tint = scheme.onAccent, modifier = Modifier.size(14.dp))
                        }
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    val iconTint = when (mode) {
                        StorageListMode.MUSIC -> Color(0xFFE95866)
                        StorageListMode.VOICE -> Color(0xFFF5A623)
                        StorageListMode.FILES -> scheme.accent
                    }
                    val iconVector = when {
                        isThisPlaying -> Icons.Outlined.Pause
                        mode == StorageListMode.MUSIC -> Icons.Outlined.MusicNote
                        mode == StorageListMode.VOICE -> Icons.Outlined.Mic
                        else -> Icons.Outlined.Description
                    }
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(if (isPlayable) CircleShape else RoundedCornerShape(10.dp))
                            .background(iconTint.copy(alpha = 0.22f))
                            .clickable(enabled = isPlayable) { onPlayAudioEntry(entry) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = iconVector,
                            contentDescription = null,
                            tint = iconTint,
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
