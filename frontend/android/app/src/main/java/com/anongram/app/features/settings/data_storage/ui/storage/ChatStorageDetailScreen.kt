package com.anongram.app.features.settings.data_storage.ui.storage

import android.widget.Toast
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramGlassHeaderBackdrop
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.chats.media.data.IndexedMediaEntry
import com.anongram.app.features.chats.media.data.MediaVaultManager
import com.anongram.app.features.profile.avatar.AnonPeerAvatarContent
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import com.anongram.app.features.settings.common.ui.settingsGlassPill
import com.anongram.app.features.settings.data_storage.data.StorageUsageManager
import com.anongram.app.features.settings.data_storage.domain.ChatStorageSummary
import com.anongram.app.features.settings.data_storage.i18n.DataStorageI18n
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Плавная шторка памяти конкретного чата (механика как в `AttachSheetDragState`):
 * - Открывается на 50% высоты экрана;
 * - Перетягивается и фиксируется в ЛЮБОЙ точке от 50% до 100%;
 * - При прокрутке медиа внутри шторки она сначала плавно дотягивается вверх, а шапка остаётся закреплённой сверху;
 * - Фон вокруг самой шторки БЕЗ блюра;
 * - В режиме выбора: слева ✕ + жирный объём сверху / кол-во файлов снизу, справа округлая кнопка «Очистить» (без нижней кнопки выбора).
 */
@Composable
fun ChatStorageDetailScreen(
    chat: ChatStorageSummary,
    onBack: () -> Unit,
    onChanged: () -> Unit,
    onShowInChat: (String) -> Unit,
    onPreviewEntry: (IndexedMediaEntry) -> Unit,
    onPlayAudioEntry: (IndexedMediaEntry) -> Unit = {}
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = DataStorageI18n.current
    val scope = rememberCoroutineScope()
    val lang by LanguageSettingsStore.language.collectAsState()
    val isRu = lang == AppLanguage.RU
    val animState by AnimationsSettingsStore.state.collectAsState()

    val nonZeroBuckets = remember(chat) {
        chat.bytesByBucket.entries.filter { it.value > 0L }.sortedByDescending { it.value }.map { it.key }
    }
    var checkedBuckets by remember(chat.chatId, nonZeroBuckets) { mutableStateOf(nonZeroBuckets.toSet()) }
    var selectedFileIds by remember(chat.chatId) { mutableStateOf(emptySet<String>()) }

    val selectedFilesBytes = remember(chat.entries, selectedFileIds) {
        chat.entries.filter { it.fileId in selectedFileIds }.sumOf { it.sizeBytes }
    }
    val checkedBucketsBytes = remember(chat.bytesByBucket, checkedBuckets) {
        checkedBuckets.sumOf { chat.bytesByBucket[it] ?: 0L }
    }

    val scrollState = rememberScrollState()
    val sheetHaze = remember { HazeState() }
    val decelerateEasing = remember { CubicBezierEasing(0.0f, 0.0f, 0.2f, 1.0f) }
    val smoothInOutEasing = remember { CubicBezierEasing(0.4f, 0.0f, 0.2f, 1.0f) }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val totalHeightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val halfOffset = totalHeightPx * 0.50f

        var offsetPx by remember(chat.chatId, totalHeightPx) { mutableFloatStateOf(totalHeightPx) }
        var isClosing by remember(chat.chatId) { mutableStateOf(false) }
        var animJob by remember(chat.chatId) { mutableStateOf<Job?>(null) }

        fun animateOffsetTo(target: Float, ms: Int = 240, isFling: Boolean = false, onEnd: () -> Unit = {}) {
            animJob?.cancel()
            val easing = if (isFling) decelerateEasing else smoothInOutEasing
            animJob = scope.launch {
                animate(
                    initialValue = offsetPx,
                    targetValue = target,
                    animationSpec = tween(ms, easing = easing)
                ) { v, _ -> offsetPx = v }
                onEnd()
            }
        }

        fun dismissSheet() {
            if (isClosing) return
            isClosing = true
            animateOffsetTo(totalHeightPx, ms = 220, isFling = true) { onBack() }
        }

        fun releaseSheet(velocityY: Float) {
            animJob?.cancel()
            // Быстрый свайп вниз -> сразу плавно закрываем шторку
            if (velocityY > 1200f) {
                if (offsetPx > halfOffset * 0.45f || velocityY > 2000f) {
                    dismissSheet()
                } else {
                    animateOffsetTo(halfOffset, ms = 200, isFling = true)
                }
                return
            }
            // Быстрый свайп вверх -> плавно раскрываем на 100%
            if (velocityY < -1400f) {
                animateOffsetTo(0f, ms = 210, isFling = true)
                return
            }
            // Отпустили ниже 50% -> плавно закрываемся вниз сами
            if (offsetPx > halfOffset + 32f) {
                dismissSheet()
                return
            }
            // Медленное перетягивание между 50% и 100% -> фиксируем в любой точке!
            if (offsetPx <= halfOffset) {
                offsetPx = offsetPx.coerceIn(0f, halfOffset)
            } else {
                animateOffsetTo(halfOffset, ms = 190, isFling = false)
            }
        }

        LaunchedEffect(chat.chatId, totalHeightPx) {
            animateOffsetTo(halfOffset, ms = 260, isFling = false)
        }

        val isNearFull by remember { derivedStateOf { offsetPx <= totalHeightPx * 0.08f } }
        val scrimAlpha = (1f - (offsetPx / totalHeightPx)).coerceIn(0f, 1f) * 0.42f
        val topCornerDp = ((offsetPx / (totalHeightPx * 0.12f)).coerceIn(0f, 1f) * 28f).dp
        val headerScrollFraction by remember {
            derivedStateOf { (scrollState.value / 120f).coerceIn(0f, 1f) }
        }
        val animatedHeaderAlpha by animateFloatAsState(
            targetValue = if (selectedFileIds.isNotEmpty()) 1f else headerScrollFraction,
            label = "chatSheetHeaderAlpha"
        )

        val sheetNestedScroll = remember(totalHeightPx, halfOffset) {
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    val dy = available.y
                    // Тянем вверх — сначала плавно дотягиваем шторку к 100%, потом скроллим контент
                    if (dy < 0f && offsetPx > 0f) {
                        animJob?.cancel()
                        val prev = offsetPx
                        offsetPx = (offsetPx + dy).coerceIn(0f, totalHeightPx)
                        return Offset(0f, offsetPx - prev)
                    }
                    // Тянем вниз при scrollState.value == 0 — двигаем шторку вниз
                    if (dy > 0f && scrollState.value == 0) {
                        animJob?.cancel()
                        val prev = offsetPx
                        offsetPx = (offsetPx + dy).coerceIn(0f, totalHeightPx)
                        return Offset(0f, offsetPx - prev)
                    }
                    return Offset.Zero
                }

                override suspend fun onPreFling(available: Velocity): Velocity {
                    if (offsetPx > 0f && (available.y < 0f || scrollState.value == 0)) {
                        releaseSheet(available.y)
                        return Velocity(0f, available.y)
                    }
                    return Velocity.Zero
                }

                override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                    if (offsetPx > halfOffset) {
                        releaseSheet(available.y)
                    }
                    return Velocity.Zero
                }
            }
        }

        // Фон вокруг шторки — БЕЗ блюра, лёгкое затемнение с закрытием по тапу
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = scrimAlpha))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { dismissSheet() }
                )
        )

        // Сама шторка от 50% до 100%
        Box(
            modifier = Modifier
                .fillMaxSize()
                .offset { IntOffset(0, offsetPx.roundToInt()) }
                .clip(RoundedCornerShape(topStart = topCornerDp, topEnd = topCornerDp))
                .background(scheme.background)
                .border(
                    width = if (isNearFull) 0.dp else 0.7.dp,
                    color = scheme.islandBorder,
                    shape = RoundedCornerShape(topStart = topCornerDp, topEnd = topCornerDp)
                )
                .nestedScroll(sheetNestedScroll)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
        ) {
            // Прокручиваемый контент внутри шторки (уходит под закреплённую шапку)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(state = sheetHaze)
                    .verticalScroll(scrollState)
                    .padding(
                        top = if (isNearFull) 100.dp else 64.dp,
                        bottom = if (selectedFileIds.isEmpty() && checkedBucketsBytes > 0L) 94.dp else 28.dp,
                        start = 14.dp,
                        end = 14.dp
                    )
            ) {
                // Аватар чата в цветном кольце категорий
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Box(modifier = Modifier.size(92.dp), contentAlignment = Alignment.Center) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val strokePx = 4.5.dp.toPx()
                            val inset = strokePx / 2f
                            val arcSize = Size(size.width - strokePx, size.height - strokePx)
                            val activeBuckets = nonZeroBuckets.filter { it in checkedBuckets }
                            val tot = activeBuckets.sumOf { chat.bytesByBucket[it] ?: 0L }
                            if (tot <= 0L) {
                                drawArc(
                                    color = scheme.surface,
                                    startAngle = 0f,
                                    sweepAngle = 360f,
                                    useCenter = false,
                                    topLeft = Offset(inset, inset),
                                    size = arcSize,
                                    style = Stroke(width = strokePx)
                                )
                            } else {
                                var start = -90f
                                val gap = if (activeBuckets.size > 1) 3f else 0f
                                activeBuckets.forEach { b ->
                                    val v = chat.bytesByBucket[b] ?: 0L
                                    val sweep = (v.toFloat() / tot.toFloat()) * 360f
                                    drawArc(
                                        color = b.color,
                                        startAngle = start,
                                        sweepAngle = (sweep - gap).coerceAtLeast(4f),
                                        useCenter = false,
                                        topLeft = Offset(inset, inset),
                                        size = arcSize,
                                        style = Stroke(width = strokePx, cap = StrokeCap.Round)
                                    )
                                    start += sweep
                                }
                            }
                        }
                        Box(
                            modifier = Modifier
                                .size(74.dp)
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
                    text = StorageUsageManager.formatSize(checkedBucketsBytes, isRu),
                    color = scheme.textPrimary,
                    fontSize = 20.sp,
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

                // Адаптивные вкладки Медиа / Файлы / Музыка / Голосовые этого чата (со свайпом!)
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
                    onPreviewEntry = onPreviewEntry,
                    onPlayAudioEntry = onPlayAudioEntry
                )
            }

            // Закреплённая шапка шторки с бесшовным блюром внутри шторки + перетягиванием в любую точку 50%..100%
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .pointerInput(chat.chatId, totalHeightPx) {
                        val velocityTracker = androidx.compose.ui.input.pointer.util.VelocityTracker()
                        detectVerticalDragGestures(
                            onDragStart = {
                                animJob?.cancel()
                                velocityTracker.resetTracking()
                            },
                            onVerticalDrag = { change, delta ->
                                velocityTracker.addPosition(change.uptimeMillis, change.position)
                                offsetPx = (offsetPx + delta).coerceIn(0f, totalHeightPx)
                            },
                            onDragEnd = {
                                val vy = runCatching { velocityTracker.calculateVelocity().y }.getOrDefault(0f)
                                releaseSheet(vy)
                            },
                            onDragCancel = { releaseSheet(0f) }
                        )
                    }
            ) {
                AnonGramGlassHeaderBackdrop(
                    hazeState = sheetHaze,
                    glassBlurEnabled = animState.glassBlurEnabled,
                    scrollFraction = animatedHeaderAlpha,
                    modifier = Modifier.matchParentSize()
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (isNearFull) Modifier.safeStatusBarPadding() else Modifier)
                        .padding(top = 8.dp, bottom = 6.dp, start = 12.dp, end = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .width(38.dp)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(scheme.textMuted.copy(alpha = 0.45f))
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Box(modifier = Modifier.fillMaxWidth()) {
                        if (selectedFileIds.isNotEmpty()) {
                            Row(
                                modifier = Modifier.align(Alignment.CenterStart),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .settingsGlassPill(hazeState = sheetHaze, shape = CircleShape)
                                        .clickable { selectedFileIds = emptySet() },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Close,
                                        contentDescription = null,
                                        tint = scheme.textPrimary,
                                        modifier = Modifier.size(19.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Column {
                                    Text(
                                        text = StorageUsageManager.formatSize(selectedFilesBytes, isRu),
                                        color = scheme.textPrimary,
                                        fontSize = 15.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1
                                    )
                                    Text(
                                        text = strings.selectedFilesCount(selectedFileIds.size),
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
                                                MediaVaultManager.deleteMediaFiles(selectedFileIds)
                                            }
                                            selectedFileIds = emptySet()
                                            Toast.makeText(context, strings.cacheClearedToast, Toast.LENGTH_SHORT).show()
                                            onChanged()
                                        }
                                    }
                                    .padding(horizontal = 15.dp, vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = strings.clearSelectedAction,
                                    color = scheme.onAccent,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1
                                )
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.CenterStart)
                                    .size(38.dp)
                                    .settingsGlassPill(hazeState = sheetHaze, shape = CircleShape)
                                    .clickable { dismissSheet() },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = null,
                                    tint = scheme.textPrimary,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                            Text(
                                text = chat.title,
                                color = scheme.textPrimary,
                                fontSize = 16.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .padding(horizontal = 52.dp)
                            )
                        }
                    }
                }
            }

            // Нижняя кнопка «Очистить кэш» — ТОЛЬКО для полной очистки категорий чата (НЕ в режиме выбора отдельных файлов!)
            if (selectedFileIds.isEmpty() && checkedBucketsBytes > 0L) {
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
                                    StorageUsageManager.clearChatSelectedBuckets(context, chat.chatId, checkedBuckets)
                                }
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
                        Text(
                            text = strings.clearCacheAction(StorageUsageManager.formatSize(checkedBucketsBytes, isRu)),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}
