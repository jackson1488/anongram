package com.anongram.app.features.settings.data_storage.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.draggable
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.unit.dp
import com.anongram.app.core.theme.CrimsonKillSwitch
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.chats.attach.tabs.gallery.loadHdBitmap
import com.anongram.app.features.chats.media.data.IndexedMediaEntry
import com.anongram.app.features.chats.media.data.MediaVaultCategory
import com.anongram.app.features.chats.media.data.MediaVaultManager
import com.anongram.app.features.chats.viewer.video.ViewerVideoPage
import com.anongram.app.features.chats.viewer.video.ViewerVideoPlaybackState
import com.anongram.app.features.settings.data_storage.data.AutoDownloadPreferences
import com.anongram.app.features.settings.data_storage.data.NetworkTrafficTracker
import com.anongram.app.features.settings.data_storage.data.StorageUsageManager
import com.anongram.app.features.settings.data_storage.domain.DetailedStorageReport
import com.anongram.app.features.settings.data_storage.i18n.DataStorageI18n
import com.anongram.app.features.settings.data_storage.ui.autodownload.AutoDownloadDetailScreen
import com.anongram.app.features.settings.data_storage.ui.main.DataStorageMainScreen
import com.anongram.app.features.settings.data_storage.ui.storage.ChatStorageDetailScreen
import com.anongram.app.features.settings.data_storage.ui.storage.StorageUsageScreen
import com.anongram.app.features.settings.data_storage.ui.traffic.TrafficUsageScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Шина перехода «Показать в чате» из раздела «Использование памяти» прямо в нужный чат.
 */
object DataStorageNavigationBus {
    private val _openChatFlow = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val openChatFlow = _openChatFlow.asSharedFlow()

    fun requestOpenChat(chatId: String) {
        if (chatId.isNotBlank()) _openChatFlow.tryEmit(chatId)
    }
}

private sealed interface DataStorageSubRoute {
    data object Main : DataStorageSubRoute
    data object StorageUsage : DataStorageSubRoute
    data class ChatStorage(val chatId: String) : DataStorageSubRoute
    data object TrafficUsage : DataStorageSubRoute
    data class AutoDownload(val isWifi: Boolean) : DataStorageSubRoute
}

/**
 * Модульный координатор раздела «Данные и память» (`features/settings/data_storage/`).
 */
@Composable
fun DataStorageSettingsScreen(
    onBack: () -> Unit,
    allowClearAllLocalData: Boolean = false,
    onAllLocalDataCleared: () -> Unit = {},
    startInStorageUsage: Boolean = false
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val scope = rememberCoroutineScope()
    val strings = DataStorageI18n.current

    var route by remember(startInStorageUsage) {
        mutableStateOf<DataStorageSubRoute>(
            if (startInStorageUsage) DataStorageSubRoute.StorageUsage else DataStorageSubRoute.Main
        )
    }
    var report by remember {
        mutableStateOf(
            DetailedStorageReport(
                totalCacheBytes = 0L,
                totalDataBytes = 0L,
                deviceTotalBytes = 0L,
                bytesByBucket = emptyMap(),
                chatSummaries = emptyList(),
                allEntriesNewestFirst = emptyList()
            )
        )
    }
    var previewQueue by remember { mutableStateOf<Pair<List<IndexedMediaEntry>, Int>?>(null) }
    var isConfirmClearAllOpen by remember { mutableStateOf(false) }

    fun reloadReport() {
        scope.launch {
            report = withContext(Dispatchers.IO) {
                StorageUsageManager.calculateDetailedReport(context)
            }
        }
    }

    LaunchedEffect(Unit) {
        AutoDownloadPreferences.ensureLoaded(context)
        NetworkTrafficTracker.ensureLoaded(context)
        reloadReport()
    }

    fun playStorageAudioEntry(entry: IndexedMediaEntry) {
        val controller = com.anongram.app.features.chats.media.player.ChatAudioController.getInstance(context)
        val trackId = "storage_${entry.fileId}"
        val current = controller.state.value
        if (current.currentTrack?.id == trackId) {
            controller.togglePlayPause()
            return
        }
        val chatTitle = report.chatSummaries.firstOrNull { it.chatId == entry.chatId }?.title ?: "AnonGram"
        val isVoice = entry.category == MediaVaultCategory.VOICE
        val durSec = (entry.durationMs / 1000L).coerceAtLeast(1L)
        val durLabel = String.format("%d:%02d", durSec / 60L, durSec % 60L)
        val track = com.anongram.app.features.chats.media.player.ChatTrack(
            id = trackId,
            chatId = entry.chatId,
            uri = Uri.parse(MediaVaultManager.buildVaultUri(entry.fileId)),
            title = if (isVoice) chatTitle else "Audio ${entry.fileId.take(8)}",
            artist = if (isVoice) chatTitle else "AnonGram Audio",
            durationLabel = durLabel,
            durationMs = entry.durationMs,
            isVoice = isVoice,
            isOutgoing = false,
            chatTitle = chatTitle
        )
        if (isVoice) {
            controller.playVoiceSequence(listOf(track), track)
        } else {
            controller.play(listOf(track), track)
        }
    }

    fun openMediaPreview(entry: IndexedMediaEntry, sourceEntries: List<IndexedMediaEntry>) {
        val mediaList = sourceEntries.filter {
            it.category == MediaVaultCategory.PHOTO ||
                it.category == MediaVaultCategory.VIDEO ||
                it.category == MediaVaultCategory.VIDEO_NOTES ||
                it.mimeType.lowercase().startsWith("image/") ||
                it.mimeType.lowercase().startsWith("video/")
        }.sortedByDescending { it.createdAt }
        val idx = mediaList.indexOfFirst { it.fileId == entry.fileId }
        previewQueue = if (idx >= 0) {
            mediaList to idx
        } else {
            listOf(entry) to 0
        }
    }

    val activeChatRoute = route as? DataStorageSubRoute.ChatStorage
    BackHandler(enabled = previewQueue != null) {
        previewQueue = null
    }
    BackHandler(enabled = previewQueue == null && activeChatRoute != null) {
        route = DataStorageSubRoute.StorageUsage
    }

    val isNestedRoute = route != DataStorageSubRoute.Main &&
        !(startInStorageUsage && route == DataStorageSubRoute.StorageUsage)

    Box(modifier = Modifier.fillMaxSize()) {
        com.anongram.app.core.navigation.AnonGramSubScreenTransitionHost(
            targetState = route,
            previousState = if (isNestedRoute && activeChatRoute == null) DataStorageSubRoute.Main else null,
            depthOf = { r ->
                when (r) {
                    DataStorageSubRoute.Main -> 0
                    DataStorageSubRoute.StorageUsage,
                    DataStorageSubRoute.TrafficUsage,
                    is DataStorageSubRoute.AutoDownload -> 1
                    is DataStorageSubRoute.ChatStorage -> 1
                }
            },
            contentKey = { r ->
                when (r) {
                    DataStorageSubRoute.StorageUsage, is DataStorageSubRoute.ChatStorage -> "storage_usage"
                    else -> r
                }
            },
            canGoBack = previewQueue == null && activeChatRoute == null && isNestedRoute,
            onBack = {
                when {
                    route is DataStorageSubRoute.ChatStorage -> route = DataStorageSubRoute.StorageUsage
                    startInStorageUsage -> onBack()
                    else -> route = DataStorageSubRoute.Main
                }
            }
        ) { r ->
            when (r) {
                DataStorageSubRoute.Main -> {
                    DataStorageMainScreen(
                        storageTotalBytes = report.totalOccupiedBytes,
                        onBack = onBack,
                        onOpenStorageUsage = {
                            reloadReport()
                            route = DataStorageSubRoute.StorageUsage
                        },
                        onOpenTrafficUsage = { route = DataStorageSubRoute.TrafficUsage },
                        onOpenAutoDownload = { isWifi -> route = DataStorageSubRoute.AutoDownload(isWifi) },
                        allowClearAllLocalData = allowClearAllLocalData,
                        onRequestClearAllLocalData = { isConfirmClearAllOpen = true }
                    )
                }

                DataStorageSubRoute.StorageUsage, is DataStorageSubRoute.ChatStorage -> {
                    StorageUsageScreen(
                        report = report,
                        onBack = { if (startInStorageUsage) onBack() else route = DataStorageSubRoute.Main },
                        onRefreshReport = { reloadReport() },
                        onOpenChatStorage = { chat -> route = DataStorageSubRoute.ChatStorage(chat.chatId) },
                        onShowInChat = { chatId ->
                            DataStorageNavigationBus.requestOpenChat(chatId)
                            onBack()
                        },
                        onPreviewEntry = { entry -> openMediaPreview(entry, report.allEntriesNewestFirst) },
                        onPlayAudioEntry = { entry -> playStorageAudioEntry(entry) },
                        onClearDatabaseConfirmed = {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    StorageUsageManager.clearAllLocalData(context)
                                }
                                Toast.makeText(context, strings.localDataClearedToast, Toast.LENGTH_SHORT).show()
                                onAllLocalDataCleared()
                            }
                        }
                    )
                }

                DataStorageSubRoute.TrafficUsage -> {
                    TrafficUsageScreen(
                        onBack = { route = DataStorageSubRoute.Main },
                        onOpenAutoDownload = { isWifi -> route = DataStorageSubRoute.AutoDownload(isWifi) }
                    )
                }

                is DataStorageSubRoute.AutoDownload -> {
                    AutoDownloadDetailScreen(
                        isWifi = r.isWifi,
                        onBack = { route = DataStorageSubRoute.Main }
                    )
                }
            }
        }

        // Полуоткрытая шторка конкретного чата поверх «Использование памяти» (не пересоздаёт StorageUsageScreen!)
        if (activeChatRoute != null) {
            val chatSummary = report.chatSummaries.firstOrNull { it.chatId == activeChatRoute.chatId }
            if (chatSummary == null) {
                LaunchedEffect(activeChatRoute.chatId) { route = DataStorageSubRoute.StorageUsage }
            } else {
                ChatStorageDetailScreen(
                    chat = chatSummary,
                    onBack = { route = DataStorageSubRoute.StorageUsage },
                    onChanged = { reloadReport() },
                    onShowInChat = { chatId ->
                        DataStorageNavigationBus.requestOpenChat(chatId)
                        onBack()
                    },
                    onPreviewEntry = { entry -> openMediaPreview(entry, chatSummary.entries) },
                    onPlayAudioEntry = { entry -> playStorageAudioEntry(entry) }
                )
            }
        }

        // Модульный полноэкранный просмотр с горизонтальным свайпом и вертикальным закрытием
        val pq = previewQueue
        if (pq != null) {
            com.anongram.app.features.settings.data_storage.ui.storage.StorageMediaFullscreenViewer(
                entries = pq.first,
                initialIndex = pq.second,
                onClose = { previewQueue = null }
            )
        }
    }

    if (isConfirmClearAllOpen) {
        AlertDialog(
            onDismissRequest = { isConfirmClearAllOpen = false },
            containerColor = scheme.card,
            titleContentColor = scheme.textPrimary,
            textContentColor = scheme.textSecondary,
            shape = RoundedCornerShape(24.dp),
            title = { Text(text = strings.confirmClearTitle, fontWeight = FontWeight.Bold) },
            text = { Text(text = strings.confirmClearBody) },
            confirmButton = {
                TextButton(
                    onClick = {
                        isConfirmClearAllOpen = false
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                StorageUsageManager.clearAllLocalData(context)
                            }
                            Toast.makeText(context, strings.localDataClearedToast, Toast.LENGTH_SHORT).show()
                            onAllLocalDataCleared()
                        }
                    },
                    shape = RoundedCornerShape(20.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = CrimsonKillSwitch)
                ) {
                    Text(strings.confirmClearButton, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { isConfirmClearAllOpen = false },
                    shape = RoundedCornerShape(20.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = scheme.textPrimary)
                ) {
                    Text(strings.cancelButton)
                }
            }
        )
    }
}

@Composable
private fun StorageMediaFullscreenPreview(
    entry: IndexedMediaEntry,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vaultUriStr = remember(entry.fileId) { MediaVaultManager.buildVaultUri(entry.fileId) }
    val isVideo = entry.category == MediaVaultCategory.VIDEO ||
        entry.category == MediaVaultCategory.VIDEO_NOTES ||
        entry.mimeType.lowercase().startsWith("video/")

    val dragY = remember(entry.fileId) { androidx.compose.animation.core.Animatable(0f) }
    val dismissThresholdPx = with(androidx.compose.ui.platform.LocalDensity.current) { 120.dp.toPx() }
    val dragProgress = (kotlin.math.abs(dragY.value) / (dismissThresholdPx * 2.2f)).coerceIn(0f, 1f)
    val bgAlpha = (1f - dragProgress * 0.85f).coerceIn(0.15f, 1f)
    val contentScale = (1f - dragProgress * 0.14f).coerceIn(0.84f, 1f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = bgAlpha))
            .draggable(
                orientation = androidx.compose.foundation.gestures.Orientation.Vertical,
                state = androidx.compose.foundation.gestures.rememberDraggableState { delta ->
                    scope.launch { dragY.snapTo(dragY.value + delta) }
                },
                onDragStopped = { velocity ->
                    scope.launch {
                        if (kotlin.math.abs(dragY.value) > dismissThresholdPx || kotlin.math.abs(velocity) > 1200f) {
                            val targetY = if (dragY.value >= 0f) dismissThresholdPx * 4f else -dismissThresholdPx * 4f
                            dragY.animateTo(targetY, androidx.compose.animation.core.tween(170))
                            onClose()
                        } else {
                            dragY.animateTo(0f, androidx.compose.animation.core.spring(dampingRatio = 0.84f, stiffness = 360f))
                        }
                    }
                }
            )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationY = dragY.value
                    scaleX = contentScale
                    scaleY = contentScale
                }
        ) {
            if (isVideo) {
                var showControls by remember(entry.fileId) { mutableStateOf(true) }
                val playbackState = remember(entry.fileId) { ViewerVideoPlaybackState() }
                ViewerVideoPage(
                    uriString = vaultUriStr,
                    isActivePage = true,
                    showControls = showControls,
                    playbackSpeed = 1f,
                    isLooping = true,
                    playbackState = playbackState,
                    onTap = { showControls = !showControls },
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                var bmp by remember(entry.fileId) { mutableStateOf<ImageBitmap?>(null) }
                LaunchedEffect(entry.fileId) {
                    bmp = withContext(Dispatchers.IO) {
                        loadHdBitmap(context, Uri.parse(vaultUriStr))?.asImageBitmap()
                    }
                }
                if (bmp != null) {
                    Image(
                        bitmap = bmp!!,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .safeStatusBarPadding()
                .padding(14.dp)
                .size(40.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.56f * bgAlpha))
                .clickable(onClick = onClose),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Outlined.Close, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
        }
    }
}
