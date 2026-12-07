package com.anongram.app.features.settings.account.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.LockClock
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.theme.CrimsonKillSwitch
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.auth.data.MultiAccountStore
import com.anongram.app.features.auth.data.crypto.Bip39DictionaryRuEn
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.auth.data.wipe.AccountWipeManager
import com.anongram.app.features.auth.domain.model.DeviceRole
import com.anongram.app.features.auth.domain.model.SeedPhrase
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Выделенный экран необратимого удаления аккаунта по 24-словной seed-фразе.
 *
 * На привязанном (не-мастер) устройстве облачный пароль не используется:
 * единственной истиной является 24-словная seed-фраза (ввод по 24 отдельным ячейкам)
 * и защитный 24-часовой анти-тампер таймер, отсчитываемый с момента входа.
 */
@Composable
fun DeleteAccountBySeedScreen(
    onBack: () -> Unit,
    onAccountBurned: () -> Unit = {}
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val appLanguage by LanguageSettingsStore.language.collectAsState()
    val isRu = appLanguage == AppLanguage.RU
    val strings = remember(isRu) { DeleteAccountBySeedI18n.forLanguage(isRu) }

    val activeAccountId by MultiAccountStore.activeAccountId.collectAsState()
    val vault = remember(activeAccountId) { KeystoreVault(context) }
    val identity = remember(activeAccountId) { vault.loadIdentity() }
    val publicId = identity?.publicId.orEmpty()

    val seedWords = remember { mutableStateListOf<String>().apply { repeat(24) { add("") } } }
    var errorText by remember { mutableStateOf<String?>(null) }
    var isProcessing by remember { mutableStateOf(false) }
    var cooldownStatus by remember(activeAccountId, publicId) {
        mutableStateOf(
            publicId.takeIf { it.isNotBlank() }?.let { pid ->
                AccountWipeManager.ensureNonMasterLoginCooldownStarted(context, pid)
                AccountWipeManager.get24hBurnCooldownStatus(context, pid)
            }
        )
    }
    var lastServerNowMs by remember { mutableStateOf<Long?>(null) }
    var lastServerSyncElapsedMs by remember { mutableStateOf(0L) }

    LaunchedEffect(activeAccountId, publicId) {
        if (publicId.isBlank()) return@LaunchedEffect
        AccountWipeManager.ensureNonMasterLoginCooldownStarted(context, publicId)
        val srvMs = AuthRemoteApi.fetchServerTimeMs(context, publicId)
        if (srvMs != null) {
            lastServerNowMs = srvMs
            lastServerSyncElapsedMs = android.os.SystemClock.elapsedRealtime()
        }
        cooldownStatus = AccountWipeManager.get24hBurnCooldownStatus(context, publicId, srvMs)
        while (cooldownStatus != null && cooldownStatus?.isReady == false) {
            delay(1_000L)
            val estimatedServerNow = lastServerNowMs?.let { base ->
                val delta = (android.os.SystemClock.elapsedRealtime() - lastServerSyncElapsedMs).coerceAtLeast(0L)
                base + delta
            }
            cooldownStatus = AccountWipeManager.get24hBurnCooldownStatus(context, publicId, estimatedServerNow)
        }
    }

    val canBurnByTimer = cooldownStatus?.isReady == true
    val allWordsEntered = seedWords.all { it.trim().isNotEmpty() }

    BackHandler(enabled = !isProcessing, onBack = onBack)

    AnonGramScreenSurface(
        applySystemBarsPadding = false,
        modifier = Modifier.fillMaxSize()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeStatusBarPadding()
                .safeNavigationBarPadding()
                .imePadding()
        ) {
            // Верхняя панель
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(scheme.card)
                        .border(0.8.dp, scheme.cardBorder, CircleShape)
                        .clickable(enabled = !isProcessing, onClick = onBack),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = strings.back,
                        tint = scheme.textPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }

                Text(
                    text = strings.title,
                    color = scheme.textPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )

                Spacer(modifier = Modifier.size(40.dp))
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Пояснительная карточка
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(CrimsonKillSwitch.copy(alpha = 0.10f))
                        .border(1.dp, CrimsonKillSwitch.copy(alpha = 0.35f), RoundedCornerShape(22.dp))
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Key,
                        contentDescription = null,
                        tint = CrimsonKillSwitch,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = strings.subtitle,
                        color = scheme.textPrimary,
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                }

                // Статус 24-часового анти-тампер таймера с момента входа
                cooldownStatus?.let { status ->
                    val hours = (status.remainingMs / 3_600_000L).coerceAtLeast(0L)
                    val mins = ((status.remainingMs % 3_600_000L) / 60_000L).coerceAtLeast(0L)
                    val statusText = if (status.isReady) {
                        strings.timerReady
                    } else {
                        "${strings.timerWaitingPrefix} ${hours} ч ${mins} мин"
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(
                                if (status.isReady) scheme.accent.copy(alpha = 0.12f)
                                else CrimsonKillSwitch.copy(alpha = 0.10f)
                            )
                            .border(
                                1.dp,
                                if (status.isReady) scheme.accent.copy(alpha = 0.45f)
                                else CrimsonKillSwitch.copy(alpha = 0.35f),
                                RoundedCornerShape(20.dp)
                            )
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.LockClock,
                            contentDescription = null,
                            tint = if (status.isReady) scheme.accent else CrimsonKillSwitch,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = statusText,
                            color = if (status.isReady) scheme.accent else CrimsonKillSwitch,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            lineHeight = 18.sp
                        )
                    }

                    if (status.tamperDetected) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(CrimsonKillSwitch.copy(alpha = 0.14f))
                                .border(1.dp, CrimsonKillSwitch.copy(alpha = 0.50f), RoundedCornerShape(20.dp))
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.WarningAmber,
                                contentDescription = null,
                                tint = CrimsonKillSwitch,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = strings.tamperWarning,
                                color = CrimsonKillSwitch,
                                fontSize = 12.5.sp,
                                lineHeight = 17.sp
                            )
                        }
                    }

                    if (status.requiresServerTimeCheck && !status.isReady) {
                        Text(
                            text = strings.rebootServerCheckHint,
                            color = scheme.textSecondary,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    }
                }

                // Сетка из 24 отдельных пронумерованных ячеек для seed-фразы
                Text(
                    text = strings.seedLabel,
                    color = scheme.textSecondary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (rowIdx in 0 until 12) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            for (col in 0..1) {
                                val index = rowIdx * 2 + col
                                val wordValue = seedWords[index]
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(20.dp))
                                        .background(scheme.card)
                                        .border(0.9.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = "${index + 1}.",
                                        color = scheme.textMuted,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    BasicTextField(
                                        value = wordValue,
                                        onValueChange = { raw ->
                                            val parts = raw.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
                                            if (parts.size > 1) {
                                                parts.forEachIndexed { offset, w ->
                                                    val target = index + offset
                                                    if (target < 24) {
                                                        seedWords[target] = w.lowercase()
                                                    }
                                                }
                                            } else {
                                                seedWords[index] = raw.replace("\n", "").lowercase()
                                            }
                                            errorText = null
                                        },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(
                                            imeAction = if (index == 23) ImeAction.Done else ImeAction.Next
                                        ),
                                        keyboardActions = KeyboardActions(
                                            onNext = { focusManager.moveFocus(FocusDirection.Next) },
                                            onDone = { focusManager.clearFocus() }
                                        ),
                                        cursorBrush = SolidColor(scheme.accent),
                                        textStyle = TextStyle(
                                            color = scheme.textPrimary,
                                            fontSize = 14.sp
                                        ),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }
                }

                if (errorText != null) {
                    Text(
                        text = errorText.orEmpty(),
                        color = CrimsonKillSwitch,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }
            }

            // Нижняя кнопка подтверждения
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                val actionLabel = when {
                    isProcessing -> strings.deletingInProgress
                    canBurnByTimer -> strings.destroyAction
                    else -> {
                        val rem = (cooldownStatus?.remainingMs ?: 0L).coerceAtLeast(0L)
                        val totalSec = rem / 1000L
                        val h = totalSec / 3600L
                        val m = (totalSec % 3600L) / 60L
                        val s = totalSec % 60L
                        "${strings.timerActiveAction} (${"%02d:%02d:%02d".format(h, m, s)})"
                    }
                }
                Button(
                    enabled = !isProcessing && canBurnByTimer && allWordsEntered,
                    onClick = {
                        val words = seedWords.map { it.trim().lowercase() }.filter { it.isNotBlank() }
                        if (Bip39DictionaryRuEn.validate24Words(words, context) == null) {
                            errorText = strings.seedInvalidError
                            return@Button
                        }
                        val phrase = SeedPhrase(words)
                        val derivedMaster = KeyGenerator.deriveIdentity("", phrase, deviceRole = DeviceRole.MASTER)
                        if (publicId.isNotBlank() && !derivedMaster.publicId.equals(publicId, ignoreCase = true)) {
                            errorText = strings.seedMismatchError
                            return@Button
                        }
                        isProcessing = true
                        errorText = null
                        scope.launch {
                            val res = AccountWipeManager.burnAccountForever(
                                context = context,
                                overrideSeedPhrase = phrase
                            )
                            isProcessing = false
                            res.onSuccess {
                                onAccountBurned()
                            }.onFailure { err ->
                                errorText = "${strings.burnFailedPrefix}${err.localizedMessage ?: "error"}"
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CrimsonKillSwitch,
                        contentColor = scheme.onAccent,
                        disabledContainerColor = CrimsonKillSwitch.copy(alpha = 0.35f),
                        disabledContentColor = scheme.onAccent.copy(alpha = 0.65f)
                    ),
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                ) {
                    if (isProcessing) {
                        CircularProgressIndicator(
                            color = scheme.onAccent,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                    }
                    Text(
                        text = actionLabel,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

private data class DeleteAccountBySeedStrings(
    val back: String,
    val title: String,
    val subtitle: String,
    val seedLabel: String,
    val timerActiveAction: String,
    val destroyAction: String,
    val deletingInProgress: String,
    val timerWaitingPrefix: String,
    val timerReady: String,
    val tamperWarning: String,
    val rebootServerCheckHint: String,
    val seedInvalidError: String,
    val seedMismatchError: String,
    val burnFailedPrefix: String
)

private object DeleteAccountBySeedI18n {
    private val ru = DeleteAccountBySeedStrings(
        back = "Назад",
        title = "Удаление по Seed-фразе",
        subtitle = "На привязанном устройстве удаление выполняется только по 24 словам seed-фразы по истечении 24 часов с момента входа в аккаунт.",
        seedLabel = "Введите 24 слова по ячейкам",
        timerActiveAction = "Ожидание",
        destroyAction = "Уничтожить навсегда",
        deletingInProgress = "Удаление аккаунта...",
        timerWaitingPrefix = "Удаление откроется через",
        timerReady = "24 часа после входа прошли — введите 24 слова для удаления",
        tamperWarning = "Обнаружена попытка перевода системного времени! Таймер защищён от подмены часов и отсчитывает только реальное время.",
        rebootServerCheckHint = "Устройство перезагружалось — для учёта времени в выключенном состоянии требуется подключение к сети.",
        seedInvalidError = "Введите корректные 24 слова BIP-39",
        seedMismatchError = "Эти 24 слова не принадлежат текущему аккаунту",
        burnFailedPrefix = "Ошибка удаления: "
    )

    private val en = DeleteAccountBySeedStrings(
        back = "Back",
        title = "Delete via Seed Phrase",
        subtitle = "On a linked device, account deletion requires only your 24-word seed phrase after 24 hours have elapsed since login.",
        seedLabel = "Enter 24 words into the cells",
        timerActiveAction = "Waiting",
        destroyAction = "Destroy forever",
        deletingInProgress = "Deleting account...",
        timerWaitingPrefix = "Deletion unlocks in",
        timerReady = "24h since login elapsed — enter your 24 words to destroy",
        tamperWarning = "System date/time tampering detected! The cooldown uses monotonic & server time and cannot be bypassed by changing the clock.",
        rebootServerCheckHint = "Device was rebooted — connect to the internet to verify elapsed offline time with the server.",
        seedInvalidError = "Please enter valid 24 BIP-39 words",
        seedMismatchError = "This seed phrase does not match the active account",
        burnFailedPrefix = "Deletion failed: "
    )

    fun forLanguage(isRu: Boolean): DeleteAccountBySeedStrings = if (isRu) ru else en
}
