package com.anongram.app.features.auth.ui.registration

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.auth.data.crypto.KeyExportManager
import com.anongram.app.features.auth.domain.model.SeedPhrase
import com.anongram.app.features.auth.domain.model.UserIdentity
import com.anongram.app.features.auth.i18n.AuthI18n
import com.anongram.app.features.auth.ui.components.CleanCapsuleButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Шаг 3: Экран 24 секретных слов и Public ID БЕЗ прокрутки:
 * - Поясняющий текст сверху о важности сохранности 24 слов;
 * - Копируемый бабл Public ID с пояснением ниже, зачем нужен Public ID;
 * - Ровная адаптивная сетка 6 строк × 4 столбца под размер экрана;
 * - Кнопки экспорта и тумблер подтверждения («Я сохранил / сделал скриншот»).
 */
@Composable
fun RegSeedExportScreen(
    identity: UserIdentity?,
    seedPhrase: SeedPhrase?,
    confirmedBackup: Boolean,
    onConfirmedBackupChange: (Boolean) -> Unit,
    onContinue: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = AuthI18n.current
    val scope = rememberCoroutineScope()

    var seedFileSaved by rememberSaveable { mutableStateOf(false) }
    var keyFileSaved by rememberSaveable { mutableStateOf(false) }

    val seedDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null && seedPhrase != null && identity != null) {
            scope.launch {
                val content = KeyExportManager.buildSeedExportText(identity, seedPhrase)
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(content.toByteArray(Charsets.UTF_8))
                            out.flush()
                        } ?: throw IllegalStateException("openOutputStream null")
                    }.isSuccess
                }
                if (ok) {
                    seedFileSaved = true
                    onConfirmedBackupChange(true)
                    Toast.makeText(context, strings.seedExportSavedFileBadge, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val keyDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null && identity != null) {
            scope.launch {
                val content = KeyExportManager.buildPublicKeyExportText(identity)
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(content.toByteArray(Charsets.UTF_8))
                            out.flush()
                        } ?: throw IllegalStateException("openOutputStream null")
                    }.isSuccess
                }
                if (ok) {
                    keyFileSaved = true
                    Toast.makeText(context, strings.seedExportSavedFileBadge, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    if (identity == null || seedPhrase == null) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = scheme.accent)
        }
        return
    }

    val canProceed = confirmedBackup || (seedFileSaved && keyFileSaved)

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        // Верхний блок: пояснение важности фразы + копируемый Public ID + подпись о Public ID
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = strings.seedExportWarning,
                color = scheme.textSecondary,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)
            )

            Surface(
                shape = RoundedCornerShape(22.dp),
                color = scheme.islandBg,
                border = BorderStroke(1.dp, scheme.islandBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .clickable {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("AnonGram Public ID", identity.publicId))
                        Toast.makeText(context, strings.seedExportCopiedToast, Toast.LENGTH_SHORT).show()
                    }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Key,
                        contentDescription = null,
                        tint = scheme.accent,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = strings.seedExportPublicKeyLabel,
                            color = scheme.textMuted,
                            fontSize = 10.5.sp
                        )
                        Text(
                            text = identity.publicId,
                            color = scheme.textPrimary,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = strings.seedExportCopyAll,
                        tint = scheme.accent,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            Text(
                text = strings.seedExportPublicIdCaption,
                color = scheme.textMuted,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                modifier = Modifier.padding(horizontal = 6.dp)
            )
        }

        // Адаптивная сетка 6 строк × 4 столбца под размер экрана без скролла
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(vertical = 6.dp)
        ) {
            val rowSpacing = 6.dp
            val cellHeight = ((maxHeight - rowSpacing * 5) / 6f).coerceIn(34.dp, 54.dp)

            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(rowSpacing, Alignment.CenterVertically)
            ) {
                for (rowIdx in 0 until 6) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        for (colIdx in 0 until 4) {
                            val wordIdx = rowIdx * 4 + colIdx
                            val word = seedPhrase.words[wordIdx]

                            val animAlpha = remember(seedPhrase) { Animatable(0f) }
                            val animScale = remember(seedPhrase) { Animatable(0.84f) }
                            LaunchedEffect(seedPhrase) {
                                delay(wordIdx * 14L)
                                launch { animAlpha.animateTo(1f, tween(200, easing = FastOutSlowInEasing)) }
                                animScale.animateTo(1f, tween(220, easing = FastOutSlowInEasing))
                            }

                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = scheme.card,
                                border = BorderStroke(1.dp, scheme.islandBorder),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(cellHeight)
                                    .graphicsLayer {
                                        alpha = animAlpha.value
                                        scaleX = animScale.value
                                        scaleY = animScale.value
                                    }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "${wordIdx + 1}",
                                        color = scheme.accent,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = word,
                                        color = scheme.textPrimary,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Нижний блок: скачать/скопировать + «Я сохранил / сделал скриншот» + Продолжить
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        val fileName = identity.handle?.let { "${it}.anongram-seed.txt" }
                            ?: strings.seedExportDefaultFileName
                        seedDocumentLauncher.launch(fileName)
                    },
                    shape = RoundedCornerShape(22.dp),
                    border = BorderStroke(1.dp, if (seedFileSaved) scheme.accent else scheme.islandBorder),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(38.dp)
                ) {
                    Icon(
                        imageVector = if (seedFileSaved) Icons.Rounded.Check else Icons.Rounded.Download,
                        contentDescription = null,
                        tint = scheme.accent,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (seedFileSaved) strings.seedExportSavedFileBadge else strings.seedExportDownloadSeed,
                        color = scheme.textPrimary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                OutlinedButton(
                    onClick = {
                        val fileName = identity.handle?.let { "${it}.anongram-key.txt" }
                            ?: strings.keyExportDefaultFileName
                        keyDocumentLauncher.launch(fileName)
                    },
                    shape = RoundedCornerShape(22.dp),
                    border = BorderStroke(1.dp, if (keyFileSaved) scheme.accent else scheme.islandBorder),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(38.dp)
                ) {
                    Icon(
                        imageVector = if (keyFileSaved) Icons.Rounded.Check else Icons.Rounded.Download,
                        contentDescription = null,
                        tint = scheme.accent,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (keyFileSaved) strings.seedExportSavedFileBadge else strings.seedExportDownloadKey,
                        color = scheme.textPrimary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                OutlinedButton(
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val payload = KeyExportManager.buildSeedExportText(identity, seedPhrase)
                        clipboard.setPrimaryClip(ClipData.newPlainText("AnonGram Secret", payload))
                        Toast.makeText(context, strings.seedExportCopiedToast, Toast.LENGTH_SHORT).show()
                    },
                    shape = RoundedCornerShape(22.dp),
                    border = BorderStroke(1.dp, scheme.islandBorder),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.height(38.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = strings.seedExportCopyAll,
                        tint = scheme.accent,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            val toggleBg by animateColorAsState(
                targetValue = if (confirmedBackup) scheme.accent.copy(alpha = 0.14f) else scheme.card,
                label = "toggle_bg"
            )
            val toggleBorder by animateColorAsState(
                targetValue = if (confirmedBackup) scheme.accent else scheme.islandBorder,
                label = "toggle_border"
            )
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = toggleBg,
                border = BorderStroke(1.dp, toggleBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .clickable { onConfirmedBackupChange(!confirmedBackup) }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(if (confirmedBackup) scheme.accent else scheme.surface)
                            .border(
                                width = 1.5.dp,
                                color = if (confirmedBackup) scheme.accent else scheme.textMuted,
                                shape = CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        androidx.compose.animation.AnimatedVisibility(
                            visible = confirmedBackup,
                            enter = fadeIn()
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = scheme.onAccent,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    Text(
                        text = strings.seedExportConfirmCheckbox,
                        color = scheme.textPrimary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            CleanCapsuleButton(
                text = strings.seedExportContinueButton,
                onClick = onContinue,
                enabled = canProceed
            )
        }
    }
}
