package com.anongram.app.features.settings.modules.ui.tinyasr

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.assets.AssetDownloadState
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.chats.media.voice.stt.tinyasr.TinyAsrAssets
import com.anongram.app.features.chats.media.voice.stt.tinyasr.TinyAsrCatalog
import com.anongram.app.features.chats.media.voice.stt.tinyasr.TinyAsrPack
import com.anongram.app.features.chats.media.voice.stt.tinyasr.TinyAsrModuleManager
import com.anongram.app.features.settings.common.ui.SettingsGlassScaffold
import com.anongram.app.features.settings.modules.data.TinyAsrSettingsStore
import com.anongram.app.features.settings.modules.i18n.ModulesI18n
import java.util.Locale
import com.anongram.app.features.chats.media.voice.stt.tinyasr.TinyAsrStorage
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun TinyAsrModuleRow(onClick: () -> Unit) {
    val context = LocalContext.current
    val ru = ModulesI18n.current.isRussian
    val scheme = LocalAnonGramScheme.current
    val settings by TinyAsrSettingsStore.state.collectAsState()
    val states by TinyAsrAssets.states.collectAsState()
    val nativeState by TinyAsrModuleManager.state.collectAsState()
    LaunchedEffect(Unit) {
        TinyAsrSettingsStore.ensureInitialized(context)
        withContext(Dispatchers.IO) { TinyAsrAssets.refresh(context) }
        TinyAsrModuleManager.refresh(context)
    }
    val size = states.values.filterIsInstance<AssetDownloadState.Installed>().sumOf { it.sizeBytes } + ((nativeState as? AssetDownloadState.Installed)?.sizeBytes ?: 0L)
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Outlined.GraphicEq, null, tint = scheme.accent, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text("TinyASR", color = scheme.textPrimary, fontSize = 15.5.sp, fontWeight = FontWeight.Medium)
            Text(
                (if (settings.liveEnabled) tr(ru, "В реальном времени", "Live transcription") else tr(ru, "Панель записи отключена", "Recording panel off")) + " • " + mb(size, ru),
                color = scheme.textSecondary, fontSize = 13.sp
            )
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = scheme.textMuted, modifier = Modifier.size(22.dp))
    }
}

@Composable
fun TinyAsrModuleSettingsScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val strings = ModulesI18n.current
    val ru = strings.isRussian
    val scheme = LocalAnonGramScheme.current
    val settings by TinyAsrSettingsStore.state.collectAsState()
    val states by TinyAsrAssets.states.collectAsState()
    val nativeState by TinyAsrModuleManager.state.collectAsState()
    var chooseLanguage by remember { mutableStateOf(false) }
    var confirmDeleteAll by remember { mutableStateOf(false) }
    var deletingAll by remember { mutableStateOf(false) }
    val screenScope=rememberCoroutineScope()
    LaunchedEffect(Unit) {
        TinyAsrSettingsStore.ensureInitialized(context)
        withContext(Dispatchers.IO) { TinyAsrAssets.refresh(context) }
        TinyAsrModuleManager.refresh(context)
    }

    if(confirmDeleteAll) {
        AlertDialog(onDismissRequest={confirmDeleteAll=false},
            title={Text(tr(ru,"Удалить все файлы TinyASR?","Delete all TinyASR files?"))},
            text={Text(tr(ru,"Будут удалены движок, детекторы и языковые модели. Сообщения не затрагиваются. При следующем распознавании нужные файлы скачаются заново.",
                "Engine, detectors and language models will be deleted. Messages are not affected. Required files will be downloaded again on the next recognition."))},
            confirmButton={TextButton(onClick={
                confirmDeleteAll=false;deletingAll=true
                screenScope.launch {
                    try{withContext(Dispatchers.IO){TinyAsrStorage.deleteAll(context)}}finally{deletingAll=false}
                }
            }){Text(strings.deleteBtn)}},
            dismissButton={TextButton(onClick={confirmDeleteAll=false}){Text(strings.cancelBtn)}},
            containerColor=scheme.surface)
    }
    if (chooseLanguage) {
        TinyLanguageDialog(
            selected = settings.language,
            onDismiss = { chooseLanguage = false },
            onSelected = {
                TinyAsrSettingsStore.setLanguage(context, it)
                chooseLanguage = false
            }
        )
    }

    val preferred = TinyAsrCatalog.packFor(settings.language)
    val shownPacks = remember(preferred) {
        listOfNotNull(preferred, TinyAsrCatalog.vad, TinyAsrCatalog.lid, TinyAsrCatalog.para) +
            TinyAsrCatalog.primary.filter { it != preferred }
    }
    val size = states.values.filterIsInstance<AssetDownloadState.Installed>().sumOf { it.sizeBytes } + ((nativeState as? AssetDownloadState.Installed)?.sizeBytes ?: 0L)
    SettingsGlassScaffold(
        title = "TinyASR",
        onBack = onBack,
        backContentDescription = strings.back,
        modifier = modifier,
        contentHorizontalPadding = 0.dp
    ) {
        Text(
            tr(ru, "Речь распознаётся на устройстве. Голос и текст не отправляются в сервисы распознавания.",
                "Speech is recognized on your device. Audio and text are not sent to transcription services."),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            color = scheme.textSecondary, fontSize = 13.sp
        )
        TinyToggle(tr(ru, "Расшифровка во время записи", "Live transcription"), settings.liveEnabled,
            { TinyAsrSettingsStore.setLiveEnabled(context, it) })
        TinyToggle(tr(ru, "Автоопределение языка", "Detect language automatically"), settings.autoLanguage,
            { TinyAsrSettingsStore.setAutoLanguage(context, it) })
        Row(
            Modifier.fillMaxWidth().clickable { chooseLanguage = true }.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(if (settings.autoLanguage) tr(ru, "Запасной язык", "Fallback language") else tr(ru, "Язык распознавания", "Recognition language"),
                    color = scheme.textPrimary, fontSize = 15.sp)
                Text(TinyAsrAssets.languageLabel(settings.language, ru), color = scheme.accent, fontSize = 13.sp)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = scheme.textSecondary)
        }
        Text(tr(ru, "Нужные языковые модели скачиваются только при распознавании. Движок, детекторы и вспомогательные файлы загружаются заранее.",
            "Language models download only when needed for recognition. The engine, detectors and supporting files are prepared in advance."),
            color=scheme.textSecondary,fontSize=12.sp,modifier=Modifier.padding(horizontal=16.dp,vertical=8.dp))
        TinyToggle(tr(ru, "Пунктуация", "Punctuation"), settings.punctuation,
            { TinyAsrSettingsStore.setPunctuation(context, it) })
        HorizontalDivider(color = scheme.divider)
        Text(
            tr(ru, "Языковые модели • ", "Language models • ") + mb(size, ru),
            color = scheme.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
        )
        Text(tr(ru, "Выберите нужный пакет. Установка языковой модели также загружает детектор речи. SHA-256 проверяется до распаковки.",
            "Install the pack you need. Installing a language model also downloads the voice detector. SHA-256 is checked before unpacking."),
            color = scheme.textSecondary, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        if (TinyAsrModuleManager.available) {
            NativeEngineRow(
                nativeState,
                ru,
                onDownload = { TinyAsrModuleManager.startDownload(context) },
                onCancel = TinyAsrModuleManager::cancelDownload,
                onDelete = { TinyAsrModuleManager.deleteNative(context) }
            )
        } else {
            Text(
                tr(ru, "Модуль недоступен для этого устройства.", "Engine is unavailable for this device."),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = scheme.textSecondary
            )
        }
        shownPacks.forEach { pack ->
            val state = states[pack.filename] ?: AssetDownloadState.NotInstalled
            TinyPackRow(pack, state,
                preferred == pack, ru,
                onDownload = {
                    TinyAsrAssets.startDownload(context, pack)
                    TinyAsrModuleManager.startDownload(context)
                    if (pack.languageCodes.isNotEmpty() || pack == TinyAsrCatalog.lid) {
                        TinyAsrAssets.startDownload(context, TinyAsrCatalog.vad)
                    }
                },
                onDelete = { TinyAsrAssets.deletePack(context, pack) },
                onCancel = { TinyAsrAssets.cancelDownload(pack) }
            )
            HorizontalDivider(color = scheme.divider, thickness = 0.5.dp, modifier = Modifier.padding(horizontal = 16.dp))
        }
        TextButton(enabled=!deletingAll,onClick={confirmDeleteAll=true},modifier=Modifier.padding(horizontal=12.dp)) {
            Icon(Icons.Outlined.DeleteOutline,null,tint=scheme.accent)
            Spacer(Modifier.width(8.dp))
            Text(tr(ru,"Удалить все файлы TinyASR","Delete all TinyASR files"),color=scheme.accent)
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun TinyToggle(title: String, value: Boolean, onChange: (Boolean) -> Unit, description: String? = null) {
    val scheme = LocalAnonGramScheme.current
    Row(Modifier.fillMaxWidth().clickable { onChange(!value) }.padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = scheme.textPrimary, fontSize = 15.sp)
            if (description != null) Text(description, color = scheme.textSecondary, fontSize = 12.sp)
        }
        Switch(checked = value, onCheckedChange = onChange, modifier = Modifier.scale(0.84f),
            colors = SwitchDefaults.colors(checkedThumbColor = scheme.onAccent, checkedTrackColor = scheme.accent,
                uncheckedThumbColor = scheme.textMuted, uncheckedTrackColor = scheme.surface))
    }
    HorizontalDivider(color = scheme.divider, thickness = 0.5.dp, modifier = Modifier.padding(horizontal = 16.dp))
}

@Composable
private fun TinyLanguageDialog(selected: String, onDismiss: () -> Unit, onSelected: (String) -> Unit) {
    val scheme = LocalAnonGramScheme.current
    val ru = ModulesI18n.current.isRussian
    var query by remember { mutableStateOf("") }
    val options = remember(ru) { TinyAsrAssets.languages.sortedBy { TinyAsrAssets.languageLabel(it, ru).lowercase() } }
    val matches = options.filter { TinyAsrAssets.languageLabel(it, ru).contains(query, ignoreCase = true) ||
        it.contains(query, ignoreCase = true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr(ru, "Язык распознавания", "Recognition language"), color = scheme.textPrimary) },
        text = {
            Column {
                OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                    label = { Text(tr(ru, "Поиск", "Search")) }, modifier = Modifier.fillMaxWidth())
                LazyColumn(Modifier.heightIn(max = 340.dp)) {
                    items(matches, key = { it }) { code ->
                        Row(Modifier.fillMaxWidth().clickable { onSelected(code) }.padding(vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(TinyAsrAssets.languageLabel(code, ru), color = scheme.textPrimary, modifier = Modifier.weight(1f))
                            if (selected == code) Icon(Icons.Outlined.Check, null, tint = scheme.accent)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(tr(ru, "Закрыть", "Close")) } },
        containerColor = scheme.surface
    )
}

@Composable
private fun NativeEngineRow(state: AssetDownloadState, ru: Boolean, onDownload: () -> Unit, onCancel: () -> Unit, onDelete: () -> Unit) {
    val scheme = LocalAnonGramScheme.current
    val strings = ModulesI18n.current
    var confirmDelete by remember { mutableStateOf(false) }
    if (confirmDelete) {
        AlertDialog(onDismissRequest = { confirmDelete = false },
            title = { Text(tr(ru, "Удалить модуль?", "Delete engine?")) },
            text = { Text(tr(ru, "Скачанные языковые модели останутся на устройстве.", "Downloaded language models remain on your device.")) },
            confirmButton = { TextButton(onClick = { confirmDelete = false; onDelete() }) { Text(strings.deleteBtn) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(strings.cancelBtn) } },
            containerColor = scheme.surface)
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(tr(ru, "Движок TinyASR", "TinyASR engine"), color = scheme.accent, fontSize = 14.5.sp,
                    fontWeight = FontWeight.Medium)
                Text(when (state) {
                    AssetDownloadState.NotInstalled -> tr(ru, "Не установлен", "Not installed")
                    is AssetDownloadState.Downloading -> strings.downloadingProgress((state.progress * 100).toInt())
                    AssetDownloadState.Extracting -> strings.extractingLabel
                    is AssetDownloadState.Installed -> strings.installedLabel(mb(state.sizeBytes, ru))
                    is AssetDownloadState.Error -> strings.downloadErrorRetry
                }, color = scheme.textSecondary, fontSize = 12.sp)
            }
            when (state) {
                AssetDownloadState.NotInstalled, is AssetDownloadState.Error ->
                    IconButton(onClick = onDownload) { Icon(Icons.Outlined.Download, strings.downloadBtn, tint = scheme.accent) }
                is AssetDownloadState.Downloading, AssetDownloadState.Extracting ->
                    IconButton(onClick = onCancel) { Icon(Icons.Outlined.Close, strings.cancelBtn, tint = scheme.textSecondary) }
                is AssetDownloadState.Installed ->
                    IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Outlined.DeleteOutline, strings.deleteBtn, tint = scheme.textSecondary) }
            }
        }
        if (state is AssetDownloadState.Downloading)
            LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth().height(3.dp),
                color = scheme.accent, trackColor = scheme.divider)
    }
    HorizontalDivider(color = scheme.divider, thickness = 0.5.dp, modifier = Modifier.padding(horizontal = 16.dp))
}

@Composable
private fun TinyPackRow(pack: TinyAsrPack, state: AssetDownloadState, selected: Boolean, ru: Boolean,
    onDownload: () -> Unit, onDelete: () -> Unit, onCancel: () -> Unit) {
    val scheme = LocalAnonGramScheme.current
    val strings = ModulesI18n.current
    val title = TinyAsrStorage.title(pack,ru)
    var confirmDelete by remember { mutableStateOf(false) }
    if (confirmDelete) {
        AlertDialog(onDismissRequest = { confirmDelete = false },
            title = { Text(tr(ru, "Удалить модель?", "Delete model?")) },
            text = { Text(tr(ru, "Скачать её заново можно в любое время.", "You can download it again at any time.")) },
            confirmButton = { TextButton(onClick = { confirmDelete = false; onDelete() }) { Text(strings.deleteBtn) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(strings.cancelBtn) } },
            containerColor = scheme.surface)
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, color = if (selected) scheme.accent else scheme.textPrimary, fontSize = 14.5.sp,
                    fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal)
                Text(when (state) {
                    AssetDownloadState.NotInstalled -> mb(pack.bytes, ru)
                    is AssetDownloadState.Downloading -> strings.downloadingProgress((state.progress * 100).toInt())
                    AssetDownloadState.Extracting -> strings.extractingLabel
                    is AssetDownloadState.Installed -> strings.installedLabel(mb(state.sizeBytes, ru))
                    is AssetDownloadState.Error -> strings.downloadErrorRetry
                }, color = scheme.textSecondary, fontSize = 12.sp)
            }
            when (state) {
                AssetDownloadState.NotInstalled, is AssetDownloadState.Error ->
                    IconButton(onClick = onDownload) { Icon(Icons.Outlined.Download, strings.downloadBtn, tint = scheme.accent) }
                is AssetDownloadState.Downloading, AssetDownloadState.Extracting ->
                    IconButton(onClick = onCancel) { Icon(Icons.Outlined.Close, strings.cancelBtn, tint = scheme.textSecondary) }
                is AssetDownloadState.Installed ->
                    IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Outlined.DeleteOutline, strings.deleteBtn, tint = scheme.textSecondary) }
            }
        }
        if (state is AssetDownloadState.Downloading) {
            LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth().height(3.dp),
                color = scheme.accent, trackColor = scheme.divider)
        } else if (state == AssetDownloadState.Extracting) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(3.dp), color = scheme.accent, trackColor = scheme.divider)
        }
    }
}

private fun tr(ru: Boolean, russian: String, english: String) = if (ru) russian else english
private fun mb(bytes: Long, ru: Boolean) = String.format(if (ru) Locale.forLanguageTag("ru") else Locale.ENGLISH,
    "%.1f %s", bytes.toDouble() / (1024 * 1024), if (ru) "МБ" else "MB")
