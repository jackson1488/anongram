package com.anongram.app.features.chats.input.voice

import android.media.AudioAttributes
import android.media.MediaPlayer
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import android.media.MediaMetadataRetriever
import android.media.MediaDataSource
import com.anongram.app.features.chats.media.data.MediaVaultManager
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material.icons.outlined.Check
import androidx.compose.runtime.mutableIntStateOf
import com.anongram.app.features.chats.input.recording.recordingMatte
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.chats.media.common.MediaTrimmer
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/**
 * Панель редактирования, обрезки и предпрослушивания голосового сообщения:
 * - Слева: корзина [ 🗑 ] для удаления / отмены
 * - По центру: [ ▶ 0:04 ] + интерактивная волна с ДВУМЯ подвижными ползунками обрезки (левый и правый)
 *   и возможностью перемотки по волне в любую точку
 * - Справа: кнопка отправки [ ➤ ] (или сохранения [ ✓ ] в режиме редактирования отправленного ГС)
 */
@Composable
fun VoiceTrimBar(
    voice: MessageAttachment.Voice?,
    onDiscard: () -> Unit,
    onSend: (startFraction: Float, endFraction: Float) -> Unit,
    modifier: Modifier = Modifier,
    isEditingMode: Boolean = false,
    busy: Boolean = false,
    fallbackDurationSeconds: Int = 4,
    fallbackWaveform: List<Int> = remember { listOf(4, 9, 6, 14, 8, 12, 5, 10, 7, 13, 6, 11, 4, 9, 7, 12, 8, 14, 6, 10) }
) {
    val scheme = LocalAnonGramScheme.current
    val density = LocalDensity.current
    val effectiveWaveform = voice?.waveform?.takeIf { it.isNotEmpty() } ?: fallbackWaveform

    val fallbackSec = remember(voice?.durationLabel, fallbackDurationSeconds) {
        if (voice != null) {
            val parts = voice.durationLabel.split(":")
            if (parts.size == 2) {
                (parts[0].toIntOrNull() ?: 0) * 60 + (parts[1].toIntOrNull() ?: fallbackDurationSeconds)
            } else fallbackDurationSeconds
        } else fallbackDurationSeconds
    }

    var actualDurationMs by remember(voice?.uri) { mutableIntStateOf(fallbackSec.coerceAtLeast(1) * 1000) }
    var isPlaying by remember { mutableStateOf(false) }
    var currentProgress by remember(voice?.uri) { mutableFloatStateOf(0f) }
    var trimStartFraction by remember(voice?.uri) { mutableFloatStateOf(0f) }
    var trimEndFraction by remember(voice?.uri) { mutableFloatStateOf(1f) }
    var mediaPlayer by remember { mutableStateOf<MediaPlayer?>(null) }
    var vaultSource by remember { mutableStateOf<MediaDataSource?>(null) }

    LaunchedEffect(voice?.uri) {
        val path = voice?.uri
        if (!path.isNullOrBlank()) {
            val ms = withContext(Dispatchers.IO) {
                val source=MediaVaultManager.openMediaDataSource(path)
                if(source==null) MediaTrimmer.readDurationMs(File(path))
                else source.use { ds ->
                    val meta=MediaMetadataRetriever()
                    try {meta.setDataSource(ds);meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?:0L}
                    catch(_:Exception){0L}
                    finally {runCatching{meta.release()}}
                }
            }
            if (ms > 0L) actualDurationMs = ms.toInt()
        }
    }

    DisposableEffect(voice?.uri) {
        onDispose {
            mediaPlayer?.run {
                runCatching { stop() }
                release()
            }
            mediaPlayer = null
            runCatching { vaultSource?.close() }
            vaultSource=null
        }
    }

    fun ensurePlayer(): MediaPlayer? {
        mediaPlayer?.let { return it }
        val uriStr = voice?.uri ?: return null
        val ds=MediaVaultManager.openMediaDataSource(uriStr)
        val file = File(uriStr)
        if (ds==null&&!file.exists()) return null
        var created:MediaPlayer?=null
        return try {
            MediaPlayer().also{created=it}.apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .build()
                )
                if(ds!=null)setDataSource(ds) else setDataSource(file.absolutePath)
                prepare()
                vaultSource=ds
                if (duration > 0) actualDurationMs = duration
                setOnCompletionListener {
                    isPlaying = false
                    currentProgress = trimStartFraction
                }
                mediaPlayer = this
            }
        } catch (_: Exception) {
            runCatching { created?.release() }
            runCatching { ds?.close() }
            null
        }
    }

    fun seekToFraction(frac: Float) {
        val clamped = frac.coerceIn(trimStartFraction, trimEndFraction)
        currentProgress = clamped
        val mp = mediaPlayer
        if (mp != null) {
            val dur = mp.duration.takeIf { it > 0 } ?: actualDurationMs
            runCatching { mp.seekTo((clamped * dur).toInt()) }
        }
    }

    fun togglePlayPause() {
        if (isPlaying) {
            runCatching { mediaPlayer?.pause() }
            isPlaying = false
        } else {
            val mp = ensurePlayer()
            if (mp != null) {
                val dur = mp.duration.takeIf { it > 0 } ?: actualDurationMs
                val startPos = if (currentProgress < trimStartFraction || currentProgress >= trimEndFraction - 0.01f) {
                    trimStartFraction
                } else {
                    currentProgress
                }
                currentProgress = startPos
                isPlaying = runCatching {
                    mp.seekTo((startPos * dur).toInt())
                    mp.start()
                    true
                }.getOrDefault(false)
            } else isPlaying=false
        }
    }

    LaunchedEffect(busy) {
        if (busy) {
            runCatching { mediaPlayer?.pause() }
            isPlaying=false
        }
    }

    LaunchedEffect(isPlaying, trimEndFraction, trimStartFraction) {
        while (isActive && isPlaying) {
            delay(50)
            val mp = mediaPlayer
            if (mp != null && mp.isPlaying) {
                val dur = mp.duration.coerceAtLeast(1)
                val prog = (mp.currentPosition.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
                currentProgress = prog
                if (prog >= trimEndFraction) {
                    runCatching { mp.pause() }
                    isPlaying = false
                    currentProgress = trimStartFraction
                }
            } else if (mp == null) {
                isPlaying=false
            }
        }
    }

    val totalSec = (actualDurationMs / 1000f).coerceAtLeast(1f)
    val displaySeconds = if (isPlaying) {
        ((currentProgress - trimStartFraction).coerceAtLeast(0f) * totalSec).toInt()
    } else {
        ((trimEndFraction - trimStartFraction) * totalSec).roundToInt().coerceAtLeast(1)
    }
    val displayLabel = "%d:%02d".format(displaySeconds / 60, displaySeconds % 60)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
            .padding(horizontal = 0.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Кнопка удаления / сброса слева
        IconButton(
            enabled = !busy,
            onClick = {
                mediaPlayer?.run {
                    runCatching { stop() }
                    release()
                }
                mediaPlayer = null
                runCatching { vaultSource?.close() };vaultSource=null
                onDiscard()
            },
            modifier = Modifier.size(40.dp).recordingMatte(CircleShape)
        ) {
            Icon(
                imageVector = Icons.Outlined.Delete,
                contentDescription = com.anongram.app.features.chats.input.i18n.LocalInputStrings.current.deleteRecording,
                tint = scheme.textPrimary.copy(alpha = 0.9f),
                modifier = Modifier.size(20.dp)
            )
        }

        Spacer(modifier = Modifier.width(4.dp))

        Row(
            modifier = Modifier
                .weight(1f)
                .height(40.dp)
                .recordingMatte(RoundedCornerShape(20.dp))
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(scheme.accent.copy(alpha = 0.24f))
                    .clickable(enabled=!busy) { togglePlayPause() }
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (isPlaying) com.anongram.app.features.chats.input.i18n.LocalInputStrings.current.pause else com.anongram.app.features.chats.input.i18n.LocalInputStrings.current.listen,
                    tint = scheme.textPrimary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = displayLabel,
                    color = scheme.textPrimary,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            // Дорожка аудиоволны с двумя подвижными ползунками обрезки
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .height(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(scheme.accent.copy(alpha = 0.9f)),
                contentAlignment = Alignment.CenterStart
            ) {
                val handleWidthDp = 7.dp
                val handleWidthPx = with(density) { handleWidthDp.toPx() }
                val totalWidthPx = constraints.maxWidth.toFloat().coerceAtLeast(handleWidthPx * 3f)
                val usableWidthPx = (totalWidthPx - handleWidthPx * 2f).coerceAtLeast(1f)
                val minSpan = 0.08f

                // Волна по всей ширине дорожки
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(28.dp)
                        .padding(horizontal = handleWidthDp / 2f)
                        .pointerInput(usableWidthPx, trimStartFraction, trimEndFraction) {
                            detectTapGestures { offset ->
                                val frac = ((offset.x - handleWidthPx / 2f) / usableWidthPx).coerceIn(0f, 1f)
                                seekToFraction(frac)
                            }
                        },
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val bars = if(effectiveWaveform.size <= 42) effectiveWaveform else
                        List(42) { i -> effectiveWaveform[(i * effectiveWaveform.size / 42).coerceAtMost(effectiveWaveform.lastIndex)] }
                    val count = bars.size.coerceAtLeast(1)
                    bars.forEachIndexed { index, height ->
                        val barFraction = index.toFloat() / count.toFloat()
                        val isInTrimZone = barFraction in trimStartFraction..trimEndFraction
                        val isPlayed = barFraction <= currentProgress && barFraction >= trimStartFraction

                        val barColor = when {
                            isPlayed && isInTrimZone -> scheme.onAccent
                            isInTrimZone -> scheme.onAccent.copy(alpha = 0.60f)
                            else -> scheme.onAccent.copy(alpha = 0.20f)
                        }

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height((height * 1.45f).dp.coerceIn(4.dp, 24.dp))
                                .clip(RoundedCornerShape(2.dp))
                                .background(barColor)
                        )
                    }
                }

                // Рамка активного выделенного фрагмента между левым и правым ползунком
                val leftXPx = (trimStartFraction * usableWidthPx).roundToInt()
                val rightXPx = (handleWidthPx + trimEndFraction * usableWidthPx).roundToInt()
                val activeWidthDp = with(density) { (rightXPx - leftXPx + handleWidthPx.roundToInt()).coerceAtMost(totalWidthPx.toInt()-leftXPx).toDp() }
                Box(
                    modifier = Modifier
                        .offset { IntOffset(leftXPx, 0) }
                        .width(activeWidthDp)
                        .height(30.dp)
                        .border(1.5.dp, scheme.onAccent.copy(alpha = 0.85f), RoundedCornerShape(6.dp))
                )

                // Подвижный левый ползунок [ ❙ ]
                Box(
                    modifier = Modifier
                        .offset { IntOffset(leftXPx, 0) }
                        .size(width = handleWidthDp, height = 30.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(scheme.onAccent)
                        .pointerInput(usableWidthPx) {
                            detectDragGestures { change, dragAmount ->
                                change.consume()
                                val deltaFraction = dragAmount.x / usableWidthPx
                                trimStartFraction = (trimStartFraction + deltaFraction).coerceIn(0f, trimEndFraction - minSpan)
                                if (currentProgress < trimStartFraction) {
                                    seekToFraction(trimStartFraction)
                                }
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .width(2.dp)
                            .height(16.dp)
                            .background(scheme.accent)
                    )
                }

                // Подвижный правый ползунок [ ❙ ]
                Box(
                    modifier = Modifier
                        .offset { IntOffset(rightXPx, 0) }
                        .size(width = handleWidthDp, height = 30.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(scheme.onAccent)
                        .pointerInput(usableWidthPx) {
                            detectDragGestures { change, dragAmount ->
                                change.consume()
                                val deltaFraction = dragAmount.x / usableWidthPx
                                trimEndFraction = (trimEndFraction + deltaFraction).coerceIn(trimStartFraction + minSpan, 1f)
                                if (currentProgress > trimEndFraction) {
                                    seekToFraction(trimEndFraction)
                                }
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .width(2.dp)
                            .height(16.dp)
                            .background(scheme.accent)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(8.dp))

        // Круглая кнопка отправки [ ➤ ] или подтверждения правки [ ✓ ]
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(scheme.accent)
                .clickable(enabled=!busy) {
                    mediaPlayer?.run {
                        runCatching { stop() }
                        release()
                    }
                    mediaPlayer = null
                    runCatching { vaultSource?.close() };vaultSource=null
                    onSend(trimStartFraction, trimEndFraction)
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (isEditingMode) Icons.Outlined.Check else Icons.AutoMirrored.Outlined.Send,
                contentDescription = if (isEditingMode) com.anongram.app.features.chats.input.i18n.LocalInputStrings.current.save else com.anongram.app.features.chats.input.i18n.LocalInputStrings.current.send,
                tint = scheme.onAccent,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}
