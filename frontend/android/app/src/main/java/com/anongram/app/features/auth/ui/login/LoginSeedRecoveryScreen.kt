package com.anongram.app.features.auth.ui.login

import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.auth.data.crypto.Bip39DictionaryRuEn
import com.anongram.app.features.auth.data.crypto.KeyExportManager
import com.anongram.app.features.auth.domain.model.SeedPhrase
import com.anongram.app.features.auth.i18n.AuthI18n
import com.anongram.app.features.auth.login.LoginViewModel
import com.anongram.app.features.auth.ui.components.AuthGlassHeader
import com.anongram.app.features.auth.ui.components.ChatPillTextField
import com.anongram.app.features.auth.ui.components.CleanCapsuleButton
import com.anongram.app.features.auth.ui.components.QrCornerActionButton
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Экран восстановления по 24 словам с единой размытой шапкой [AuthGlassHeader] (без двойных отступов).
 */
@Composable
fun LoginSeedRecoveryScreen(
    loginViewModel: LoginViewModel,
    onOpenQrLogin: () -> Unit,
    onQrAnchorPositioned: (Offset) -> Unit,
    onSuccess: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = AuthI18n.current
    val errorColor = MaterialTheme.colorScheme.error
    val scope = rememberCoroutineScope()
    val hazeState = remember { HazeState() }
    val scrollState = rememberScrollState()

    var seedText by rememberSaveable { mutableStateOf("") }
    var isWorking by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val words = remember(seedText) {
        seedText.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
    }
    val lastPrefix = remember(seedText) {
        if (seedText.endsWith(" ") || seedText.endsWith("\n")) ""
        else seedText.trimEnd().substringAfterLast(' ').substringAfterLast('\n')
    }
    val suggestions = remember(lastPrefix) {
        if (lastPrefix.length >= 2) {
            Bip39DictionaryRuEn.findSuggestions(prefix = lastPrefix, limit = 6, context = context)
        } else {
            emptyList()
        }
    }
    val validatedLang = remember(words) {
        if (words.size == SeedPhrase.WORD_COUNT) {
            Bip39DictionaryRuEn.validate24Words(words, context)
        } else {
            null
        }
    }

    val seedFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val raw = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    }.getOrNull()
                }
                val parsed = raw?.let { KeyExportManager.parseSeedFileText(it) }
                if (parsed != null) {
                    seedText = parsed.text
                    errorMsg = null
                } else {
                    errorMsg = strings.loginSeedInvalidError
                }
            }
        }
    }

    AnonGramScreenSurface(
        applySystemBarsPadding = false,
        modifier = modifier
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(state = hazeState)
                    .verticalScroll(scrollState)
                    .safeStatusBarPadding()
                    .safeNavigationBarPadding()
                    .imePadding()
                    .padding(start = 24.dp, end = 24.dp, top = 66.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = strings.loginSeedHonestDesc,
                        color = scheme.textSecondary,
                        fontSize = 13.sp,
                        lineHeight = 19.sp
                    )

                    Spacer(modifier = Modifier.height(20.dp))

                    ChatPillTextField(
                        value = seedText,
                        onValueChange = {
                            seedText = it
                            errorMsg = null
                        },
                        placeholder = strings.loginSeedPastePlaceholder,
                        singleLine = false,
                        minHeight = 136.dp,
                        isError = errorMsg != null
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${words.size} / 24",
                            color = if (validatedLang != null) scheme.accent else scheme.textMuted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    val clip = cm.primaryClip?.getItemAt(0)?.text?.toString()
                                    if (!clip.isNullOrBlank()) {
                                        val parsed = KeyExportManager.parseSeedFileText(clip)
                                        seedText = parsed?.text ?: clip.trim()
                                        errorMsg = null
                                    } else {
                                        Toast.makeText(context, strings.loginSeedInvalidError, Toast.LENGTH_SHORT).show()
                                    }
                                },
                                shape = RoundedCornerShape(20.dp),
                                border = BorderStroke(1.dp, scheme.islandBorder)
                            ) {
                                Icon(Icons.Rounded.ContentPaste, contentDescription = null, tint = scheme.accent, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(5.dp))
                                Text(strings.loginSeedPasteFromClipboard, color = scheme.textPrimary, fontSize = 12.sp)
                            }

                            OutlinedButton(
                                onClick = {
                                    seedFileLauncher.launch(arrayOf("text/plain", "application/octet-stream", "*/*"))
                                },
                                shape = RoundedCornerShape(20.dp),
                                border = BorderStroke(1.dp, scheme.islandBorder)
                            ) {
                                Icon(Icons.Rounded.FileOpen, contentDescription = null, tint = scheme.accent, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(5.dp))
                                Text(strings.loginSeedImportFile, color = scheme.textPrimary, fontSize = 12.sp)
                            }
                        }
                    }

                    if (suggestions.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            suggestions.forEach { hit ->
                                Surface(
                                    shape = RoundedCornerShape(18.dp),
                                    color = scheme.card,
                                    border = BorderStroke(1.dp, scheme.islandBorder),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(18.dp))
                                        .clickable {
                                            val cut = seedText.dropLast(lastPrefix.length)
                                            seedText = "$cut$hit "
                                        }
                                ) {
                                    Text(
                                        text = hit,
                                        color = scheme.textPrimary,
                                        fontSize = 13.sp,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                                    )
                                }
                            }
                        }
                    }

                    if (errorMsg != null) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = errorMsg!!,
                            color = errorColor,
                            fontSize = 13.sp
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    if (isWorking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(32.dp),
                            color = scheme.accent
                        )
                    } else {
                        CleanCapsuleButton(
                            text = strings.loginSeedEnterButton,
                            enabled = validatedLang != null,
                            onClick = {
                                scope.launch {
                                    isWorking = true
                                    errorMsg = null
                                    val res = loginViewModel.restoreFromSeedWords(words)
                                    isWorking = false
                                    res.fold(
                                        onSuccess = { onSuccess() },
                                        onFailure = { errorMsg = strings.loginSeedInvalidError }
                                    )
                                }
                            }
                        )
                    }
                }
            }

            AuthGlassHeader(
                title = strings.loginSeedTitle,
                hazeState = hazeState,
                scrollFraction = (scrollState.value / 120f).coerceIn(0f, 1f),
                onBack = onBack,
                trailing = {
                    QrCornerActionButton(
                        onOpenQrLogin = onOpenQrLogin,
                        onAnchorPositioned = onQrAnchorPositioned
                    )
                },
                modifier = Modifier.align(Alignment.TopCenter)
            )
        }
    }
}
