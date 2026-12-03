package com.anongram.app.features.settings.data_storage.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
    onAllLocalDataCleared: () -> Unit = {}
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val scope = rememberCoroutineScope()
    val strings = DataStorageI18n.current

    var route by remember { mutableStateOf<DataStorageSubRoute>(DataStorageSubRoute.Main) }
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
    var previewEntry by remember { mutableStateOf<IndexedMediaEntry?>(null) }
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

    BackHandler(enabled = previewEntry != null || route != DataStorageSubRoute.Main) {
        when {
            previewEntry != null -> previewEntry = null
            route is DataStorageSubRoute.ChatStorage -> route = DataStorageSubRoute.StorageUsage
            else -> route = DataStorageSubRoute.Main
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        when (val r = route) {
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
                    onBack = { route = DataStorageSubRoute.Main },
                    onRefreshReport = { reloadReport() },
                    onOpenChatStorage = { chat -> route = DataStorageSubRoute.ChatStorage(chat.chatId) },
                    onShowInChat = { chatId ->
                        DataStorageNavigationBus.requestOpenChat(chatId)
                        onBack()
                    },
                    onPreviewEntry = { entry -> previewEntry = entry },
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
                if (r is DataStorageSubRoute.ChatStorage) {
                    val chatSummary = report.chatSummaries.firstOrNull { it.chatId == r.chatId }
                    if (chatSummary == null) {
                        LaunchedEffect(r.chatId) { route = DataStorageSubRoute.StorageUsage }
                    } else {
                        // Полуоткрытая шторка конкретного чата поверх «Использование памяти» БЕЗ блюра
                        ChatStorageDetailScreen(
                            chat = chatSummary,
                            onBack = { route = DataStorageSubRoute.StorageUsage },
                            onChanged = { reloadReport() },
                            onShowInChat = { chatId ->
                                DataStorageNavigationBus.requestOpenChat(chatId)
                                onBack()
                            },
                            onPreviewEntry = { entry -> previewEntry = entry }
                        )
                    }
                }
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

        // Полноэкранный чистый просмотр фото/видео из «Использование памяти → Медиа»
        val preview = previewEntry
        if (preview != null) {
            StorageMediaFullscreenPreview(
                entry = preview,
                onClose = { previewEntry = null }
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
    val vaultUriStr = remember(entry.fileId) { MediaVaultManager.buildVaultUri(entry.fileId) }
    val isVideo = entry.category == MediaVaultCategory.VIDEO || entry.category == MediaVaultCategory.VIDEO_NOTES

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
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

        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .safeStatusBarPadding()
                .padding(14.dp)
                .size(40.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.56f))
                .clickable(onClick = onClose),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Outlined.Close, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
        }
    }
}
