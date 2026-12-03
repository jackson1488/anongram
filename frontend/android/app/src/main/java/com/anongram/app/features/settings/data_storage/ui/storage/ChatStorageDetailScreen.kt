package com.anongram.app.features.settings.data_storage.ui.storage

import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.chats.media.data.IndexedMediaEntry
import com.anongram.app.features.chats.media.data.MediaVaultManager
import com.anongram.app.features.profile.avatar.AnonPeerAvatarContent
import com.anongram.app.features.settings.data_storage.data.StorageUsageManager
import com.anongram.app.features.settings.data_storage.domain.ChatStorageSummary
import com.anongram.app.features.settings.data_storage.domain.StorageBucket
import com.anongram.app.features.settings.data_storage.i18n.DataStorageI18n
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Детальный экран памяти конкретного чата (аватар в цветном кольце, категории чата,
 * вкладки Медиа / Файлы / Музыка, очистка и переход в чат).
 */
@Composable
fun ChatStorageDetailScreen(
    chat: ChatStorageSummary,
    onBack: () -> Unit,
    onChanged: () -> Unit,
    onShowInChat: (String) -> Unit,
    onPreviewEntry: (IndexedMediaEntry) -> Unit
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = DataStorageI18n.current
    val scope = rememberCoroutineScope()
    val lang by LanguageSettingsStore.language.collectAsState()
    val isRu = lang == AppLanguage.RU

    val nonZeroBuckets = remember(chat) {
        chat.bytesByBucket.entries.filter { it.value > 0L }.sortedByDescending { it.value }.map { it.key }
    }
    var checkedBuckets by remember(chat.chatId, nonZeroBuckets) { mutableStateOf(nonZeroBuckets.toSet()) }
    var selectedFileIds by remember(chat.chatId) { mutableStateOf(emptySet<String>()) }

    val selectedSizeBytes = if (selectedFileIds.isNotEmpty()) {
        chat.entries.filter { it.fileId in selectedFileIds }.sumOf { it.sizeBytes }
    } else {
        checkedBuckets.sumOf { chat.bytesByBucket[it] ?: 0L }
    }

    AnonGramScreenSurface(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .safeStatusBarPadding()
                    .padding(top = 60.dp, bottom = 92.dp, start = 14.dp, end = 14.dp)
            ) {
                // Аватар чата в цветном кольце категорий
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Box(modifier = Modifier.size(96.dp), contentAlignment = Alignment.Center) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val strokePx = 4.5.dp.toPx()
                            val inset = strokePx / 2f
                            val arcSize = Size(size.width - strokePx, size.height - strokePx)
                            val tot = chat.totalBytes.coerceAtLeast(1L)
                            var start = -90f
                            nonZeroBuckets.forEach { b ->
                                val v = chat.bytesByBucket[b] ?: 0L
                                val sweep = (v.toFloat() / tot.toFloat()) * 360f
                                drawArc(
                                    color = b.color,
                                    startAngle = start,
                                    sweepAngle = (sweep - 3f).coerceAtLeast(4f),
                                    useCenter = false,
                                    topLeft = Offset(inset, inset),
                                    size = arcSize,
                                    style = Stroke(width = strokePx, cap = StrokeCap.Round)
                                )
                                start += sweep
                            }
                        }
                        Box(
                            modifier = Modifier
                                .size(78.dp)
                                .clip(CircleShape)
                                .background(scheme.accent.copy(alpha = 0.24f)),
                            contentAlignment = Alignment.Center
                        ) {
                            if (chat.chatId == "0") {
                                Icon(Icons.Outlined.BookmarkBorder, contentDescription = null, tint = scheme.accent, modifier = Modifier.size(34.dp))
                            } else {
                                AnonPeerAvatarContent(
                                    title = chat.title,
                                    avatarUri = chat.avatarUri,
                                    monogramFontSize = 26.sp,
                                    emojiFontSize = 36.sp,
                                    textColor = scheme.accent,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = StorageUsageManager.formatSize(chat.totalBytes, isRu),
                    color = scheme.textPrimary,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                )
                Text(
                    text = chat.title,
                    color = scheme.textSecondary,
                    fontSize = 13.5.sp,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                )

                Spacer(modifier = Modifier.height(14.dp))

                // Категории чата с чекбоксами
                if (nonZeroBuckets.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(22.dp))
                            .background(scheme.card)
                            .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
                    ) {
                        nonZeroBuckets.forEachIndexed { idx, bucket ->
                            val isChecked = bucket in checkedBuckets
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        checkedBuckets = if (isChecked) checkedBuckets - bucket else checkedBuckets + bucket
                                    }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(if (isChecked) bucket.color else Color.Transparent)
                                        .border(1.5.dp, if (isChecked) bucket.color else scheme.textMuted, CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (isChecked) {
                                        Icon(Icons.Outlined.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                                    }
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(
                                    text = strings.bucketLabel(bucket),
                                    color = scheme.textPrimary,
                                    fontSize = 15.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = StorageUsageManager.formatSize(chat.bytesByBucket[bucket] ?: 0L, isRu),
                                    color = scheme.accent,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            if (idx < nonZeroBuckets.lastIndex) {
                                HorizontalDivider(color = scheme.divider, thickness = 0.6.dp, modifier = Modifier.padding(start = 50.dp))
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                }

                // Вкладки Медиа / Файлы / Музыка этого чата
                CachedMediaBrowserSection(
                    showChatsTab = false,
                    chatSummaries = emptyList(),
                    entriesNewestFirst = chat.entries,
                    selectedFileIds = selectedFileIds,
                    isRu = isRu,
                    onToggleSelectFile = { fid ->
                        selectedFileIds = if (fid in selectedFileIds) selectedFileIds - fid else selectedFileIds + fid
                    },
                    onShowInChat = onShowInChat,
                    onPreviewEntry = onPreviewEntry
                )
            }

            // Топ-бар: кнопка «Назад» превращается в «✕» при выделении
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .background(scheme.background.copy(alpha = 0.92f))
                    .safeStatusBarPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(scheme.card)
                        .border(0.7.dp, scheme.islandBorder, CircleShape)
                        .clickable {
                            if (selectedFileIds.isNotEmpty()) selectedFileIds = emptySet() else onBack()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (selectedFileIds.isNotEmpty()) Icons.Outlined.Close else Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = null,
                        tint = scheme.textPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = if (selectedFileIds.isNotEmpty()) "${selectedFileIds.size}" else chat.title,
                    color = scheme.textPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            // Нижняя капсульная кнопка очистки
            if (selectedSizeBytes > 0L) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .safeNavigationBarPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Button(
                        onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    if (selectedFileIds.isNotEmpty()) {
                                        MediaVaultManager.deleteMediaFiles(selectedFileIds)
                                    } else {
                                        StorageUsageManager.clearChatSelectedBuckets(context, chat.chatId, checkedBuckets)
                                    }
                                }
                                selectedFileIds = emptySet()
                                Toast.makeText(context, strings.cacheClearedToast, Toast.LENGTH_SHORT).show()
                                onChanged()
                            }
                        },
                        shape = RoundedCornerShape(24.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = scheme.accent,
                            contentColor = scheme.onAccent
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                    ) {
                        val sizeText = StorageUsageManager.formatSize(selectedSizeBytes, isRu)
                        Text(
                            text = if (selectedFileIds.isNotEmpty()) {
                                strings.deleteSelectedAction(selectedFileIds.size, sizeText)
                            } else {
                                strings.clearCacheAction(sizeText)
                            },
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}
