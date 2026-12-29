package com.anongram.app.features.settings.data_storage.ui.storage

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import com.anongram.app.core.ui.AnonGramGlassHeaderColumn
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.theme.CrimsonKillSwitch
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramGlassHeaderBackdrop
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.chats.media.data.IndexedMediaEntry
import com.anongram.app.features.chats.media.data.MediaVaultManager
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import com.anongram.app.features.settings.common.ui.settingsGlassPill
import com.anongram.app.features.settings.data_storage.data.AutoDownloadPreferences
import com.anongram.app.features.settings.data_storage.data.StorageUsageManager
import com.anongram.app.features.settings.data_storage.domain.ChatStorageSummary
import com.anongram.app.features.settings.data_storage.domain.DetailedStorageReport
import com.anongram.app.features.settings.data_storage.domain.StorageBucket
import com.anongram.app.features.settings.data_storage.i18n.DataStorageI18n
import com.anongram.app.features.settings.data_storage.ui.components.DonutSegment
import com.anongram.app.features.settings.data_storage.ui.components.StorageDonutChart
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Экран «Использование памяти»:
 * - Donut-диаграмма, чекбоксы категорий + раскрываемый блок «Другое ⌄»;
 * - Автоудаление закэшированных медиа (Личные чаты / Группы);
 * - Максимальный размер кэша (5 GB / 16 GB / 32 GB / ∞);
 * - Вкладки Чаты / Медиа / Файлы / Музыка;
 * - В режиме выделения кнопка «Назад» (←) превращается в крестик (✕).
 */
@Composable
fun StorageUsageScreen(
    report: DetailedStorageReport,
    onBack: () -> Unit,
    onRefreshReport: () -> Unit,
    onOpenChatStorage: (ChatStorageSummary) -> Unit,
    onShowInChat: (String) -> Unit,
    onPreviewEntry: (IndexedMediaEntry) -> Unit,
    onClearDatabaseConfirmed: () -> Unit,
    onPlayAudioEntry: (IndexedMediaEntry) -> Unit = {}
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = DataStorageI18n.current
    val scope = rememberCoroutineScope()
    val lang by LanguageSettingsStore.language.collectAsState()
    val isRu = lang == AppLanguage.RU

    val settings by AutoDownloadPreferences.state.collectAsState()
    var checkedBuckets by remember { mutableStateOf(StorageBucket.entries.toSet()) }
    var isOtherExpanded by remember { mutableStateOf(false) }
    var isModulesExpanded by remember { mutableStateOf(false) }
    var isTinyAsrExpanded by remember { mutableStateOf(false) }
    var selectedFileIds by remember { mutableStateOf(emptySet<String>()) }
    var selectedModuleIds by remember { mutableStateOf(emptySet<String>()) }
    var selectedTabKey by remember { mutableIntStateOf(STORAGE_TAB_CHATS) }
    var tabsOffsetYInColumn by remember { mutableFloatStateOf(Float.MAX_VALUE) }
    var overflowOpen by remember { mutableStateOf(false) }
    var confirmClearDbOpen by remember { mutableStateOf(false) }
    var ttlPickerForGroup by remember { mutableStateOf<Boolean?>(null) }

    LaunchedEffect(Unit) {
        AutoDownloadPreferences.ensureLoaded(context)
    }

    val totalBytes = report.totalOccupiedBytes
    val formattedTotal = StorageUsageManager.formatSize(totalBytes, isRu)
    val totalParts = formattedTotal.split(" ")

    val topBuckets = listOf(StorageBucket.VIDEO, StorageBucket.OTHER_CACHE, StorageBucket.MUSIC)
    val modulesTotalBytes = report.bytesByBucket[StorageBucket.MODULES] ?: 0L
    val allModulesChecked = StorageBucket.MODULES in checkedBuckets ||
        (report.installedModules.isNotEmpty() && report.installedModules.all { it.id in selectedModuleIds })
    val otherSubBuckets = listOf(
        StorageBucket.FILES,
        StorageBucket.PHOTOS,
        StorageBucket.PROFILE_AVATARS,
        StorageBucket.VOICE
    )
    val otherTotalBytes = otherSubBuckets.sumOf { report.bytesByBucket[it] ?: 0L }
    val allOtherChecked = otherSubBuckets.all { it in checkedBuckets }

    val selectedBucketsBytes = checkedBuckets.sumOf { report.bytesByBucket[it] ?: 0L } +
        if (StorageBucket.MODULES !in checkedBuckets) {
            report.installedModules.filter { it.id in selectedModuleIds }.sumOf { it.sizeBytes }
        } else 0L
    val formattedSelectedDonut = StorageUsageManager.formatSize(selectedBucketsBytes, isRu)
    val donutParts = formattedSelectedDonut.split(" ")
    val selectedFilesBytes = report.allEntriesNewestFirst
        .filter { it.fileId in selectedFileIds }
        .sumOf { it.sizeBytes } +
        report.installedModules
            .filter { it.id in selectedModuleIds }
            .sumOf { it.sizeBytes }
    val totalSelectedCount = selectedFileIds.size + selectedModuleIds.size
    val hasAnySelection = totalSelectedCount > 0

    val maxCacheIndex = when (settings.maxCacheGb) {
        5 -> 0
        16 -> 1
        32 -> 2
        else -> 3
    }

    fun ttlLabel(days: Int): String = when (days) {
        1 -> strings.oneDayLabel
        7 -> strings.oneWeekLabel
        30 -> strings.oneMonthLabel
        else -> strings.neverLabel
    }

    val hazeState = remember { HazeState() }
    val scrollState = rememberScrollState()
    val animState by AnimationsSettingsStore.state.collectAsState()
    val headerScrollFraction by remember {
        derivedStateOf { (scrollState.value / 140f).coerceIn(0f, 1f) }
    }
    val animatedHeaderAlpha by animateFloatAsState(
        targetValue = if (hasAnySelection) 1f else headerScrollFraction,
        label = "storageHeaderAlpha"
    )
    val isTabsPinned by remember {
        derivedStateOf { scrollState.value > 0 && scrollState.value.toFloat() >= (tabsOffsetYInColumn - 140f) }
    }
    val mainTabKeys = remember {
        listOf(STORAGE_TAB_CHATS, STORAGE_TAB_MEDIA, STORAGE_TAB_FILES, STORAGE_TAB_MUSIC)
    }

    val bgBrush = com.anongram.app.core.theme.rememberRainbowBackgroundBrush(scheme)
    AnonGramScreenSurface(modifier = Modifier.fillMaxSize(), applySystemBarsPadding = false) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Контейнер-источник Haze с реальным фоном (точно как в SettingsMainScreen) для видимого бесшовного блюра!
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(state = hazeState)
                    .background(bgBrush)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(scrollState)
                        .safeStatusBarPadding()
                        .padding(top = 8.dp, bottom = 36.dp, start = 14.dp, end = 14.dp)
                ) {
                // Интерактивная кольцевая диаграмма — динамически перестраивается по выбранным галочкам!
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    StorageDonutChart(
                        segments = StorageBucket.entries.map { b ->
                            val v = when {
                                b in checkedBuckets -> report.bytesByBucket[b] ?: 0L
                                b == StorageBucket.MODULES -> report.installedModules.filter { it.id in selectedModuleIds }.sumOf { it.sizeBytes }
                                else -> 0L
                            }
                            DonutSegment(value = v, color = b.color)
                        },
                        centerValue = donutParts.firstOrNull().orEmpty(),
                        centerUnit = donutParts.getOrNull(1).orEmpty()
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = strings.storageUsageTitle,
                    color = scheme.textPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                )
                Text(
                    text = strings.deviceUsageCaption(report.deviceUsagePercent),
                    color = scheme.textSecondary,
                    fontSize = 12.5.sp,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                )

                Spacer(modifier = Modifier.height(16.dp))

                // Карточка категорий + Очистить кэш
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(scheme.card)
                        .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
                        .padding(bottom = 14.dp)
                ) {
                    topBuckets.forEach { b ->
                        val v = report.bytesByBucket[b] ?: 0L
                        val pct = if (totalBytes > 0L) ((v * 100L) / totalBytes).toInt() else 0
                        BucketCheckRow(
                            label = strings.bucketLabel(b),
                            pctText = if (v > 0L && pct == 0) "<1%" else "$pct%",
                            sizeText = StorageUsageManager.formatSize(v, isRu),
                            color = b.color,
                            checked = b in checkedBuckets,
                            onToggle = {
                                checkedBuckets = if (b in checkedBuckets) checkedBuckets - b else checkedBuckets + b
                            }
                        )
                        HorizontalDivider(color = scheme.divider, thickness = 0.6.dp, modifier = Modifier.padding(start = 52.dp))
                    }

                    // Раскрываемая строка «Модули ⌄» прямо внутри карточки (как «Другое ⌄», без модальных окон!)
                    val modulesPct = if (totalBytes > 0L) ((modulesTotalBytes * 100L) / totalBytes).toInt() else 0
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { isModulesExpanded = !isModulesExpanded }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(if (allModulesChecked) StorageBucket.MODULES.color else Color.Transparent)
                                .border(1.5.dp, if (allModulesChecked) StorageBucket.MODULES.color else scheme.textMuted, CircleShape)
                                .clickable {
                                    val ids=report.installedModules.map{it.id}.toSet()
                                    if(allModulesChecked) {
                                        checkedBuckets=checkedBuckets-StorageBucket.MODULES
                                        selectedModuleIds=selectedModuleIds-ids
                                    } else checkedBuckets=checkedBuckets+StorageBucket.MODULES
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            if (allModulesChecked) {
                                Icon(Icons.Outlined.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                            }
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(strings.bucketLabel(StorageBucket.MODULES), color = scheme.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (modulesTotalBytes > 0L && modulesPct == 0) "<1%" else "$modulesPct%",
                            color = scheme.textMuted,
                            fontSize = 12.5.sp
                        )
                        Icon(
                            imageVector = if (isModulesExpanded) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
                            contentDescription = null,
                            tint = scheme.textMuted,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        Text(
                            text = StorageUsageManager.formatSize(modulesTotalBytes, isRu),
                            color = scheme.accent,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    AnimatedVisibility(visible = isModulesExpanded) {
                        Column(modifier = Modifier.padding(start = 18.dp, bottom = 4.dp)) {
                            if (report.installedModules.isEmpty()) {
                                Text(
                                    text = strings.emptyModulesLabel,
                                    color = scheme.textMuted,
                                    fontSize = 12.5.sp,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                                )
                            } else {
                                val tinyModules=report.installedModules.filter { it.groupId=="tinyasr" }
                                fun toggleModules(ids:Set<String>) {
                                    val current=if(StorageBucket.MODULES in checkedBuckets)
                                        report.installedModules.map{it.id}.toSet() else selectedModuleIds
                                    checkedBuckets=checkedBuckets-StorageBucket.MODULES
                                    selectedModuleIds=if(current.containsAll(ids))current-ids else current+ids
                                }
                                if(tinyModules.isNotEmpty()) {
                                    val ids=tinyModules.map{it.id}.toSet()
                                    val bytes=tinyModules.sumOf{it.sizeBytes}
                                    val pct=if(totalBytes>0L)((bytes*100L)/totalBytes).toInt() else 0
                                    BucketCheckRow(label="TinyASR",
                                        pctText=if(bytes>0L && pct==0)"<1%" else "$pct%",
                                        sizeText=StorageUsageManager.formatSize(bytes,isRu),
                                        color=StorageBucket.MODULES.color,
                                        checked=StorageBucket.MODULES in checkedBuckets || selectedModuleIds.containsAll(ids),
                                        onToggle={toggleModules(ids)},
                                        onRowClick={isTinyAsrExpanded=!isTinyAsrExpanded},expanded=isTinyAsrExpanded
                                    )
                                    AnimatedVisibility(visible=isTinyAsrExpanded) {
                                        Column(Modifier.padding(start=18.dp)) {
                                            tinyModules.forEach { mod ->
                                                val modPct=if(totalBytes>0L)((mod.sizeBytes*100L)/totalBytes).toInt() else 0
                                                BucketCheckRow(label=mod.title,
                                                    pctText=if(mod.sizeBytes>0L && modPct==0)"<1%" else "$modPct%",
                                                    sizeText=StorageUsageManager.formatSize(mod.sizeBytes,isRu),
                                                    color=StorageBucket.MODULES.color,
                                                    checked=mod.id in selectedModuleIds || StorageBucket.MODULES in checkedBuckets,
                                                    onToggle={toggleModules(setOf(mod.id))})
                                            }
                                        }
                                    }
                                }
                                report.installedModules.filter { it.groupId!="tinyasr" }.forEach { mod ->
                                    val modChecked = mod.id in selectedModuleIds || StorageBucket.MODULES in checkedBuckets
                                    val modPct = if (totalBytes > 0L) ((mod.sizeBytes * 100L) / totalBytes).toInt() else 0
                                    BucketCheckRow(
                                        label = mod.title,
                                        pctText = if (mod.sizeBytes > 0L && modPct == 0) "<1%" else "$modPct%",
                                        sizeText = StorageUsageManager.formatSize(mod.sizeBytes, isRu),
                                        color = StorageBucket.MODULES.color,
                                        checked = modChecked,
                                        onToggle = {toggleModules(setOf(mod.id))}
                                    )
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = scheme.divider, thickness = 0.6.dp, modifier = Modifier.padding(start = 52.dp))

                    // Раскрываемая строка «Другое ⌄»
                    val otherPct = if (totalBytes > 0L) ((otherTotalBytes * 100L) / totalBytes).toInt() else 0
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { isOtherExpanded = !isOtherExpanded }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(if (allOtherChecked) Color(0xFFD5A621) else Color.Transparent)
                                .border(1.5.dp, if (allOtherChecked) Color(0xFFD5A621) else scheme.textMuted, CircleShape)
                                .clickable {
                                    checkedBuckets = if (allOtherChecked) {
                                        checkedBuckets - otherSubBuckets.toSet()
                                    } else {
                                        checkedBuckets + otherSubBuckets
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            if (allOtherChecked) {
                                Icon(Icons.Outlined.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                            }
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(strings.otherGroupLabel, color = scheme.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (otherTotalBytes > 0L && otherPct == 0) "<1%" else "$otherPct%",
                            color = scheme.textMuted,
                            fontSize = 12.5.sp
                        )
                        Icon(
                            imageVector = if (isOtherExpanded) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
                            contentDescription = null,
                            tint = scheme.textMuted,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        Text(
                            text = StorageUsageManager.formatSize(otherTotalBytes, isRu),
                            color = scheme.accent,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    AnimatedVisibility(visible = isOtherExpanded) {
                        Column(modifier = Modifier.padding(start = 18.dp)) {
                            otherSubBuckets.forEach { b ->
                                val v = report.bytesByBucket[b] ?: 0L
                                val pct = if (totalBytes > 0L) ((v * 100L) / totalBytes).toInt() else 0
                                BucketCheckRow(
                                    label = strings.bucketLabel(b),
                                    pctText = if (v > 0L && pct == 0) "<1%" else "$pct%",
                                    sizeText = StorageUsageManager.formatSize(v, isRu),
                                    color = b.color,
                                    checked = b in checkedBuckets,
                                    onToggle = {
                                        checkedBuckets = if (b in checkedBuckets) checkedBuckets - b else checkedBuckets + b
                                    }
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Button(
                        onClick = {
                            if (selectedBucketsBytes <= 0L) return@Button
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    StorageUsageManager.clearSelectedBuckets(context, checkedBuckets)
                                }
                                com.anongram.app.core.ui.AnonToastController.show(strings.cacheClearedToast)
                                onRefreshReport()
                            }
                        },
                        enabled = selectedBucketsBytes > 0L,
                        shape = RoundedCornerShape(22.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = scheme.accent,
                            contentColor = scheme.onAccent
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .height(48.dp)
                    ) {
                        Text(
                            text = strings.clearCacheAction(StorageUsageManager.formatSize(selectedBucketsBytes, isRu)),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = strings.clearNoCloudWarning,
                        color = scheme.textMuted,
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Автоудаление закэшированных медиа (только Личные чаты и Группы)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(scheme.card)
                        .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
                        .padding(vertical = 10.dp)
                ) {
                    Text(
                        text = strings.autoDeleteCachedSection,
                        color = scheme.accent,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { ttlPickerForGroup = false }
                            .padding(horizontal = 16.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF3E8EF7).copy(alpha = 0.22f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Outlined.PersonOutline, contentDescription = null, tint = Color(0xFF3E8EF7), modifier = Modifier.size(18.dp))
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(strings.directChatsLabel, color = scheme.textPrimary, fontSize = 15.sp, modifier = Modifier.weight(1f))
                        Text(ttlLabel(settings.autoDeleteDirectDays), color = scheme.accent, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    }
                    HorizontalDivider(color = scheme.divider, thickness = 0.6.dp, modifier = Modifier.padding(start = 60.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { ttlPickerForGroup = true }
                            .padding(horizontal = 16.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF42C767).copy(alpha = 0.22f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Outlined.Group, contentDescription = null, tint = Color(0xFF42C767), modifier = Modifier.size(18.dp))
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(strings.groupsLabel, color = scheme.textPrimary, fontSize = 15.sp, modifier = Modifier.weight(1f))
                        Text(ttlLabel(settings.autoDeleteGroupDays), color = scheme.accent, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = strings.autoDeleteCachedNote,
                    color = scheme.textMuted,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    modifier = Modifier.padding(horizontal = 8.dp)
                )

                Spacer(modifier = Modifier.height(14.dp))

                // Максимальный размер кэша (5 GB / 16 GB / 32 GB / ∞)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(scheme.card)
                        .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(22.dp))
                        .padding(16.dp)
                ) {
                    Text(
                        text = strings.maxCacheSizeTitle,
                        color = scheme.accent,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        listOf("5 GB", "16 GB", "32 GB", "∞").forEachIndexed { i, lbl ->
                            Text(
                                text = lbl,
                                color = if (maxCacheIndex == i) scheme.accent else scheme.textSecondary,
                                fontSize = 13.sp,
                                fontWeight = if (maxCacheIndex == i) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    ModernCacheLimitSlider(
                        selectedIndex = maxCacheIndex,
                        accentColor = scheme.accent,
                        trackColor = scheme.surface,
                        onSelectIndex = { idx ->
                            val gb = when (idx) {
                                0 -> 5
                                1 -> 16
                                2 -> 32
                                else -> 0
                            }
                            AutoDownloadPreferences.update(context) { it.copy(maxCacheGb = gb) }
                            scope.launch(Dispatchers.IO) {
                                MediaVaultManager.enforceCacheLimits(gb, settings.autoDeleteDirectDays, settings.autoDeleteGroupDays)
                                onRefreshReport()
                            }
                        }
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = strings.maxCacheSizeNote,
                    color = scheme.textMuted,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    modifier = Modifier.padding(horizontal = 8.dp)
                )

                Spacer(modifier = Modifier.height(16.dp))

                // Вкладки Чаты / Медиа / Файлы / Музыка / Модули (при прокрутке вниз прилипают под шапкой!)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .onGloballyPositioned { coords ->
                            tabsOffsetYInColumn = coords.positionInParent().y
                        }
                ) {
                    CachedMediaBrowserSection(
                        showChatsTab = true,
                        chatSummaries = report.chatSummaries,
                        entriesNewestFirst = report.allEntriesNewestFirst,
                        selectedFileIds = selectedFileIds,
                        isRu = isRu,
                        onToggleSelectFile = { fid ->
                            selectedFileIds = if (fid in selectedFileIds) selectedFileIds - fid else selectedFileIds + fid
                        },
                        onOpenChatStorage = onOpenChatStorage,
                        onShowInChat = onShowInChat,
                        onPreviewEntry = onPreviewEntry,
                        onPlayAudioEntry = onPlayAudioEntry,
                        installedModules = report.installedModules,
                        selectedModuleIds = selectedModuleIds,
                        onToggleSelectModule = { mid ->
                            selectedModuleIds = if (mid in selectedModuleIds) selectedModuleIds - mid else selectedModuleIds + mid
                        },
                        selectedTabKey = selectedTabKey,
                        onSelectTabKey = { selectedTabKey = it },
                        showInternalTabBar = !isTabsPinned
                    )
                }
            }
            }

            // Бесшовная матовая шапка — ТОЧНО как в Главном меню Настроек (`SettingsMainScreen`)
            AnonGramGlassHeaderColumn(
                hazeState = hazeState,
                glassBlurEnabled = animState.glassBlurEnabled,
                scrollFraction = if (isTabsPinned) 1f else animatedHeaderAlpha,
                modifier = Modifier.align(Alignment.TopCenter)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .safeStatusBarPadding()
                        .padding(horizontal = 14.dp, vertical = 4.dp)
                        .height(44.dp)
                ) {
                    if (hasAnySelection) {
                        Row(
                            modifier = Modifier.align(Alignment.CenterStart),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(scheme.card.copy(alpha = 0.72f))
                                    .border(0.8.dp, scheme.cardBorder, CircleShape)
                                    .clickable {
                                        selectedFileIds = emptySet()
                                        selectedModuleIds = emptySet()
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = null,
                                    tint = scheme.textPrimary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = StorageUsageManager.formatSize(selectedFilesBytes, isRu),
                                    color = scheme.textPrimary,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1
                                )
                                Text(
                                    text = strings.selectedFilesCount(totalSelectedCount),
                                    color = scheme.textSecondary,
                                    fontSize = 12.sp,
                                    maxLines = 1
                                )
                            }
                        }

                        Box(
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .clip(RoundedCornerShape(22.dp))
                                .background(scheme.accent)
                                .clickable {
                                    scope.launch {
                                        withContext(Dispatchers.IO) {
                                            if (selectedFileIds.isNotEmpty()) {
                                                MediaVaultManager.deleteMediaFiles(selectedFileIds)
                                            }
                                            if (selectedModuleIds.isNotEmpty()) {
                                                StorageUsageManager.deleteInstalledModules(context, selectedModuleIds)
                                            }
                                        }
                                        selectedFileIds = emptySet()
                                        selectedModuleIds = emptySet()
                                        com.anongram.app.core.ui.AnonToastController.show(strings.cacheClearedToast)
                                        onRefreshReport()
                                    }
                                }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = strings.clearSelectedAction,
                                color = scheme.onAccent,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .align(Alignment.CenterStart)
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(scheme.card.copy(alpha = 0.72f))
                                .border(0.8.dp, scheme.cardBorder, CircleShape)
                                .clickable(onClick = onBack),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = null,
                                tint = scheme.textPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        if (animatedHeaderAlpha > 0.04f || isTabsPinned) {
                            Text(
                                text = strings.storageUsageTitle,
                                color = scheme.textPrimary.copy(alpha = if (isTabsPinned) 1f else animatedHeaderAlpha),
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                modifier = Modifier.align(Alignment.Center)
                            )
                        }

                        Box(modifier = Modifier.align(Alignment.CenterEnd)) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(scheme.card.copy(alpha = 0.72f))
                                    .border(0.8.dp, scheme.cardBorder, CircleShape)
                                    .clickable { overflowOpen = true },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Outlined.MoreVert, contentDescription = null, tint = scheme.textPrimary, modifier = Modifier.size(19.dp))
                            }
                            DropdownMenu(
                                expanded = overflowOpen,
                                onDismissRequest = { overflowOpen = false },
                                modifier = Modifier
                                    .background(scheme.card, RoundedCornerShape(18.dp))
                                    .border(0.7.dp, scheme.islandBorder, RoundedCornerShape(18.dp))
                            ) {
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Outlined.DeleteOutline, contentDescription = null, tint = CrimsonKillSwitch, modifier = Modifier.size(20.dp)) },
                                    text = { Text(strings.clearDatabaseAction, color = CrimsonKillSwitch, fontSize = 14.5.sp, fontWeight = FontWeight.Medium) },
                                    onClick = {
                                        overflowOpen = false
                                        confirmClearDbOpen = true
                                    }
                                )
                            }
                        }
                    }
                }
                if (isTabsPinned) {
                    StorageTabsPillBar(
                        visibleTabKeys = mainTabKeys,
                        activeTabKey = selectedTabKey,
                        onSelectTabKey = { selectedTabKey = it },
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
                    )
                }
                // Плавный хвост прогрессивного блюра — растворяется полностью без шва (как в SettingsMainScreen)
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    // Диалог выбора TTL автоудаления кэша
    val targetGroup = ttlPickerForGroup
    if (targetGroup != null) {
        AlertDialog(
            onDismissRequest = { ttlPickerForGroup = null },
            containerColor = scheme.card,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    text = if (targetGroup) strings.groupsLabel else strings.directChatsLabel,
                    color = scheme.textPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(1, 7, 30, 0).forEach { days ->
                        val active = (if (targetGroup) settings.autoDeleteGroupDays else settings.autoDeleteDirectDays) == days
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(if (active) scheme.accent.copy(alpha = 0.16f) else Color.Transparent)
                                .clickable {
                                    AutoDownloadPreferences.update(context) { cur ->
                                        if (targetGroup) cur.copy(autoDeleteGroupDays = days) else cur.copy(autoDeleteDirectDays = days)
                                    }
                                    ttlPickerForGroup = null
                                    scope.launch(Dispatchers.IO) {
                                        MediaVaultManager.enforceCacheLimits(
                                            settings.maxCacheGb,
                                            if (targetGroup) settings.autoDeleteDirectDays else days,
                                            if (targetGroup) days else settings.autoDeleteGroupDays
                                        )
                                        onRefreshReport()
                                    }
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = ttlLabel(days),
                                color = if (active) scheme.accent else scheme.textPrimary,
                                fontSize = 15.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                modifier = Modifier.weight(1f)
                            )
                            if (active) {
                                Icon(Icons.Outlined.Check, contentDescription = null, tint = scheme.accent, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { ttlPickerForGroup = null }) {
                    Text(strings.cancelButton, color = scheme.textSecondary)
                }
            }
        )
    }

    if (confirmClearDbOpen) {
        AlertDialog(
            onDismissRequest = { confirmClearDbOpen = false },
            containerColor = scheme.card,
            shape = RoundedCornerShape(24.dp),
            title = { Text(strings.confirmClearTitle, color = scheme.textPrimary, fontWeight = FontWeight.Bold) },
            text = { Text(strings.confirmClearBody, color = scheme.textSecondary) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClearDbOpen = false
                        onClearDatabaseConfirmed()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = CrimsonKillSwitch)
                ) {
                    Text(strings.confirmClearButton, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearDbOpen = false }) {
                    Text(strings.cancelButton, color = scheme.textPrimary)
                }
            }
        )
    }
}

@Composable
private fun BucketCheckRow(
    label: String,
    pctText: String,
    sizeText: String,
    color: Color,
    checked: Boolean,
    onToggle: () -> Unit,
    onRowClick: (() -> Unit)? = null,
    expanded:Boolean?=null
) {
    val scheme = LocalAnonGramScheme.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onRowClick ?: onToggle)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(if (checked) color else Color.Transparent)
                .border(1.5.dp, if (checked) color else scheme.textMuted, CircleShape)
                .clickable(onClick = onToggle),
            contentAlignment = Alignment.Center
        ) {
            if (checked) {
                Icon(Icons.Outlined.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Text(label, color = scheme.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        Spacer(modifier = Modifier.width(6.dp))
        Text(pctText, color = scheme.textMuted, fontSize = 12.5.sp)
        if(expanded!=null) Icon(if(expanded) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
            null,tint=scheme.textMuted,modifier=Modifier.size(16.dp))
        Spacer(modifier = Modifier.weight(1f))
        Text(sizeText, color = scheme.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ModernCacheLimitSlider(
    selectedIndex: Int,
    accentColor: Color,
    trackColor: Color,
    onSelectIndex: (Int) -> Unit
) {
    val animatedFraction by animateFloatAsState(
        targetValue = (selectedIndex.coerceIn(0, 3) / 3f),
        animationSpec = spring(dampingRatio = 0.82f, stiffness = 420f),
        label = "cacheLimitFraction"
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(34.dp)
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val padPx = 12.dp.toPx()
                    val usable = (size.width - padPx * 2f).coerceAtLeast(1f)
                    val frac = ((offset.x - padPx) / usable).coerceIn(0f, 1f)
                    onSelectIndex((frac * 3f).roundToInt().coerceIn(0, 3))
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    val padPx = 12.dp.toPx()
                    val usable = (size.width - padPx * 2f).coerceAtLeast(1f)
                    val frac = ((change.position.x - padPx) / usable).coerceIn(0f, 1f)
                    onSelectIndex((frac * 3f).roundToInt().coerceIn(0, 3))
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(24.dp)
        ) {
            val padPx = 12.dp.toPx()
            val cy = size.height / 2f
            val startX = padPx
            val endX = size.width - padPx
            val usableW = (endX - startX).coerceAtLeast(1f)
            val activeX = startX + usableW * animatedFraction

            // Неактивный трек
            drawLine(
                color = trackColor,
                start = Offset(startX, cy),
                end = Offset(endX, cy),
                strokeWidth = 4.5.dp.toPx(),
                cap = StrokeCap.Round
            )
            // Активная полоса
            drawLine(
                color = accentColor,
                start = Offset(startX, cy),
                end = Offset(activeX, cy),
                strokeWidth = 4.5.dp.toPx(),
                cap = StrokeCap.Round
            )
            // 4 аккуратные точки остановок
            for (i in 0..3) {
                val x = startX + usableW * (i / 3f)
                val passed = i <= selectedIndex
                drawCircle(
                    color = if (passed) accentColor else trackColor,
                    radius = 4.5.dp.toPx(),
                    center = Offset(x, cy)
                )
            }
            // Современный мягкий бегунок
            drawCircle(
                color = accentColor.copy(alpha = 0.24f),
                radius = 12.dp.toPx(),
                center = Offset(activeX, cy)
            )
            drawCircle(
                color = accentColor,
                radius = 8.dp.toPx(),
                center = Offset(activeX, cy)
            )
        }
    }
}
