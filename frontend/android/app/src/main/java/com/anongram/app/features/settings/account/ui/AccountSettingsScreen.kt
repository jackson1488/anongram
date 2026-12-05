package com.anongram.app.features.settings.account.ui

import androidx.compose.material.icons.filled.Close
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.AlternateEmail
import androidx.compose.material.icons.outlined.Cake
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.theme.CrimsonKillSwitch
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.auth.data.crypto.Bip39DictionaryRuEn
import com.anongram.app.features.auth.data.crypto.KeyGenerator
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.wipe.AccountWipeManager
import com.anongram.app.features.auth.domain.model.DeviceRole
import com.anongram.app.features.auth.domain.model.SeedPhrase
import com.anongram.app.features.profile.i18n.ProfileI18n
import com.anongram.app.features.settings.account.ui.components.BirthdayWheelSheet
import com.anongram.app.features.settings.account.ui.components.formatBirthdayWithAge
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Экран редактирования аккаунта (чистый дизайн без рамок полей, по референсу):
 * - «Ваше имя» (Имя + Фамилия);
 * - «О себе» со счётчиком символов;
 * - «Информация о Вас» (AnonGram ID, @username -> отдельный экран, День рождения -> шторка с 3D-барабаном);
 * - Красная кнопка «Выход» внизу с подтверждением.
 */
@Composable
fun AccountSettingsScreen(
    initialDisplayName: String,
    initialHandle: String,
    onSaveAccount: (displayName: String, handle: String) -> Unit,
    onBack: () -> Unit,
    onLogout: (() -> Unit)? = null,
    initialBio: String? = null,
    onProfileMetaSaved: (() -> Unit)? = null,
    onBurnAccountForever: (((Result<Unit>) -> Unit) -> Unit)? = null,
    onAddAccount: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = ProfileI18n.current
    val appLanguage by LanguageSettingsStore.language.collectAsState()
    val isRu = appLanguage == AppLanguage.RU
    val dangerStrings = remember(isRu) { AccountDangerI18n.forLanguage(isRu) }
    val scope = rememberCoroutineScope()
    val activeAccountId by com.anongram.app.features.auth.data.MultiAccountStore.activeAccountId.collectAsState()

    LaunchedEffect(activeAccountId) {
        com.anongram.app.features.profile.data.ProfileMetaStore.ensureLoaded(context)
    }
    val storedProfile by com.anongram.app.features.profile.data.ProfileMetaStore.profileFlow.collectAsState()
    val vault = remember { KeystoreVault(context) }
    val identity = remember(activeAccountId) { vault.loadIdentity() }
    val isMasterDevice = remember(activeAccountId) { vault.isMasterDevice() }
    val vaultHandle = remember(activeAccountId, identity) {
        identity?.handle?.takeIf { it.isNotBlank() && !it.equals("null", true) }
            ?: vault.loadHandle()?.takeIf { it.isNotBlank() && !it.equals("null", true) }
    }
    val rawPublicId = identity?.publicId ?: "0x4D9F88E1A7C2"
    val displayPublicId = if (rawPublicId.length >= 14) {
        "0x${rawPublicId.take(6)}…${rawPublicId.takeLast(6)}"
    } else {
        rawPublicId
    }

    val savedFullName = remember(initialDisplayName, storedProfile, identity) {
        storedProfile?.displayName?.takeIf { it.isNotBlank() && !it.equals("null", true) }
            ?: identity?.nickname?.takeIf { it.isNotBlank() && !it.equals("null", true) }
            ?: initialDisplayName
    }
    val initialParts = remember(savedFullName) {
        val parts = savedFullName.trim().split(" ", limit = 2)
        parts.getOrElse(0) { "" } to parts.getOrElse(1) { "" }
    }

    var firstName by remember(activeAccountId, identity?.publicId) { mutableStateOf(initialParts.first) }
    var lastName by remember(activeAccountId, identity?.publicId) { mutableStateOf(initialParts.second) }
    var handle by remember(activeAccountId, identity?.publicId) {
        mutableStateOf(
            (storedProfile?.username?.takeIf { it.isNotBlank() }
                ?: vaultHandle
                ?: initialHandle).removePrefix("@")
        )
    }
    var bio by remember(activeAccountId, identity?.publicId) {
        val rawBio = storedProfile?.bio?.takeIf { it.isNotBlank() }
            ?: initialBio
            ?: ""
        mutableStateOf(if (rawBio == strings.bioLabel || rawBio == strings.defaultBio || rawBio == "О себе" || rawBio == "Bio") "" else rawBio)
    }

    val parsedFallbackBd = remember(storedProfile, activeAccountId) {
        com.anongram.app.features.settings.account.ui.components.parseBirthdayParts(
            storedProfile?.birthday?.takeIf { it.isNotBlank() }
        )
    }
    var bDay by remember(activeAccountId, identity?.publicId) { mutableStateOf(parsedFallbackBd?.first) }
    var bMonth by remember(activeAccountId, identity?.publicId) { mutableStateOf(parsedFallbackBd?.second) }
    var bYear by remember(activeAccountId, identity?.publicId) { mutableStateOf(parsedFallbackBd?.third) }

    LaunchedEffect(storedProfile, identity?.publicId) {
        val sp = storedProfile ?: return@LaunchedEffect
        if (sp.displayName.isNotBlank() && firstName.isBlank()) {
            val parts = sp.displayName.trim().split(" ", limit = 2)
            firstName = parts.getOrElse(0) { "" }
            lastName = parts.getOrElse(1) { "" }
        }
        if (sp.username.isNotBlank() && handle.isBlank()) {
            handle = sp.username.removePrefix("@")
        }
        if (bio.isBlank() && sp.bio.isNotBlank() && sp.bio != strings.defaultBio) {
            bio = sp.bio
        }
        if (bDay == null && sp.birthday.isNotBlank()) {
            val bd = com.anongram.app.features.settings.account.ui.components.parseBirthdayParts(sp.birthday)
            if (bd != null) {
                bDay = bd.first
                bMonth = bd.second
                bYear = bd.third
            }
        }
    }

    var showUsernameEditor by remember { mutableStateOf(false) }
    var showBirthdaySheet by remember { mutableStateOf(false) }
    var showLogoutDialog by remember { mutableStateOf(false) }
    var burnConfirmStep by remember { mutableStateOf(0) }
    var showNonMasterBurnDialog by remember { mutableStateOf(false) }
    var nonMasterSeedInput by remember { mutableStateOf("") }
    var nonMasterPasswordInput by remember { mutableStateOf("") }
    var nonMasterForgotPassword by remember { mutableStateOf(false) }
    var nonMasterError by remember { mutableStateOf<String?>(null) }
    var nonMasterUnlockAtMs by remember(activeAccountId, identity?.publicId) {
        mutableStateOf(identity?.publicId?.let { AccountWipeManager.get24hBurnUnlockAtMs(context, it) })
    }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var isBurningAccount by remember { mutableStateOf(false) }
    var bannerText by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(showNonMasterBurnDialog, nonMasterUnlockAtMs) {
        while (showNonMasterBurnDialog && nonMasterUnlockAtMs != null) {
            nowMs = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    LaunchedEffect(bannerText) {
        if (bannerText != null) {
            delay(2000)
            bannerText = null
        }
    }

    BackHandler {
        when {
            showBirthdaySheet -> showBirthdaySheet = false
            showUsernameEditor -> showUsernameEditor = false
            else -> onBack()
        }
    }

    AnonGramScreenSurface(
        applySystemBarsPadding = false,
        modifier = Modifier.fillMaxSize()
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .safeStatusBarPadding()
            ) {
                // Верхний бар: ← | Аккаунт | Сохранить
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
                            .clickable(onClick = onBack),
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
                        text = strings.accountTitle,
                        color = scheme.textPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )

                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(22.dp))
                            .background(scheme.accent)
                            .clickable {
                                val cleanFirst = firstName.trim().ifBlank { initialParts.first.ifBlank { "AnonUser" } }
                                val cleanLast = lastName.trim()
                                val combinedName = if (cleanLast.isNotBlank()) "$cleanFirst $cleanLast" else cleanFirst
                                val cleanHandle = handle.trim().removePrefix("@")
                                val cleanBio = bio.trim()
                                val birthdayFormatted = if (bDay != null && bMonth != null && bYear != null) {
                                    formatBirthdayWithAge(bDay!!, bMonth!!, bYear!!, isRu)
                                } else {
                                    strings.defaultBirthday
                                }

                                val normalizedHandle = if (cleanHandle.isBlank()) "" else "@$cleanHandle"
                                val storedBirthday = if (bDay != null && bMonth != null && bYear != null) birthdayFormatted else ""
                                com.anongram.app.features.profile.data.ProfileMetaStore.saveFields(
                                    context = context,
                                    displayName = combinedName,
                                    username = normalizedHandle,
                                    bio = cleanBio,
                                    birthday = storedBirthday
                                )
                                vault.updateNickname(combinedName)
                                vault.updateHandle(normalizedHandle)
                                com.anongram.app.features.auth.data.MultiAccountStore.syncCurrentIdentity(context)

                                com.anongram.app.features.transfer.MultiDeviceChatSyncManager.publishFullProfileSync(context)
                                onSaveAccount(combinedName, cleanHandle)
                                onProfileMetaSaved?.invoke()
                                onBack()
                            }
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = strings.save,
                            color = scheme.onAccent,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp)
                        .safeNavigationBarPadding()
                        .padding(bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // 1. Карточка «Ваше имя» (чистые поля без рамок)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(scheme.card)
                            .border(0.8.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                            .padding(horizontal = 16.dp, vertical = 14.dp)
                    ) {
                        Text(
                            text = strings.yourNameSection,
                            color = scheme.accent,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        BorderlessAccountInput(
                            value = firstName,
                            onValueChange = { firstName = it },
                            placeholder = strings.firstNameHint
                        )
                        HorizontalDivider(
                            color = scheme.divider,
                            thickness = 0.6.dp,
                            modifier = Modifier.padding(vertical = 12.dp)
                        )
                        BorderlessAccountInput(
                            value = lastName,
                            onValueChange = { lastName = it },
                            placeholder = strings.lastNameHint
                        )
                    }

                    // 2. Карточка «О себе» со счётчиком символов
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.card)
                                .border(0.8.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(modifier = Modifier.weight(1f)) {
                                BorderlessAccountInput(
                                    value = bio,
                                    onValueChange = { if (it.length <= 70) bio = it },
                                    placeholder = strings.bioLabel,
                                    singleLine = false
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            if (bio.isNotEmpty()) {
                                Icon(
                                    imageVector = androidx.compose.material.icons.Icons.Default.Close,
                                    contentDescription = null,
                                    tint = scheme.textMuted,
                                    modifier = Modifier
                                        .size(18.dp)
                                        .clickable { bio = "" }
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            Text(
                                text = (70 - bio.length).toString(),
                                color = scheme.textMuted,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = strings.bioFooter,
                            color = scheme.textMuted,
                            fontSize = 12.5.sp,
                            modifier = Modifier.padding(horizontal = 14.dp)
                        )
                    }

                    // 3. Карточка «Информация о Вас»
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(scheme.card)
                            .border(0.8.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                            .padding(vertical = 12.dp)
                    ) {
                        Text(
                            text = strings.infoAboutYouSection,
                            color = scheme.accent,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                        )
                        Spacer(modifier = Modifier.height(6.dp))

                        val idSubtitle = if (!vaultHandle.isNullOrBlank()) {
                            "${strings.accountIdSubtitle} • @${vaultHandle.removePrefix("@")}"
                        } else {
                            strings.accountIdSubtitle
                        }
                        AccountInfoRow(
                            icon = Icons.Outlined.Key,
                            iconBg = Color(0xFF34C759),
                            title = displayPublicId,
                            subtitle = idSubtitle,
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("AnonGram ID", rawPublicId))
                                bannerText = strings.copiedToClipboard
                            }
                        )

                        AccountInfoRow(
                            icon = Icons.Outlined.AlternateEmail,
                            iconBg = Color(0xFFFF9F0A),
                            title = "@${handle.uppercase()}",
                            subtitle = strings.tapToChangeUsername,
                            onClick = { showUsernameEditor = true }
                        )

                        val birthdayDisplay = if (bDay != null && bMonth != null && bYear != null) {
                            formatBirthdayWithAge(bDay!!, bMonth!!, bYear!!, isRu)
                        } else {
                            strings.defaultBirthday
                        }
                        AccountInfoRow(
                            icon = Icons.Outlined.Cake,
                            iconBg = Color(0xFF0A84FF),
                            title = birthdayDisplay,
                            subtitle = strings.tapToChangeBirthday,
                            onClick = { showBirthdaySheet = true }
                        )
                    }

                    // 4. Кнопка «Добавить аккаунт»
                    if (onAddAccount != null) {
                        val menuStrings = com.anongram.app.features.chats.mainmenu.i18n.ChatsMenuI18n.current
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(24.dp))
                                .background(scheme.card)
                                .border(0.8.dp, scheme.cardBorder, RoundedCornerShape(24.dp))
                                .clickable(onClick = onAddAccount)
                                .padding(horizontal = 16.dp, vertical = 15.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = androidx.compose.material.icons.Icons.Outlined.AddCircleOutline,
                                contentDescription = null,
                                tint = scheme.accent,
                                modifier = Modifier.size(22.dp)
                            )
                            Text(
                                text = menuStrings.addAccount,
                                color = scheme.textPrimary,
                                fontSize = 15.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }

                    // 5. Кнопка «Выйти с устройства» внизу
                    if (onLogout != null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(24.dp))
                                .background(scheme.card)
                                .border(0.8.dp, scheme.cardBorder, RoundedCornerShape(24.dp))
                                .clickable { showLogoutDialog = true }
                                .padding(horizontal = 16.dp, vertical = 15.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.Logout,
                                contentDescription = null,
                                tint = CrimsonKillSwitch,
                                modifier = Modifier.size(22.dp)
                            )
                            Text(
                                text = dangerStrings.logoutAction,
                                color = CrimsonKillSwitch,
                                fontSize = 15.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }

                    // 5. Капсула «Удалить аккаунт навсегда» (активна только на Мастер-устройстве)
                    if (onBurnAccountForever != null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(24.dp))
                                .background(
                                    if (isMasterDevice) CrimsonKillSwitch.copy(alpha = 0.12f)
                                    else scheme.card
                                )
                                .border(
                                    1.dp,
                                    if (isMasterDevice) CrimsonKillSwitch.copy(alpha = 0.45f)
                                    else scheme.cardBorder,
                                    RoundedCornerShape(24.dp)
                                )
                                .clickable(enabled = !isBurningAccount) {
                                    if (isMasterDevice) {
                                        burnConfirmStep = 1
                                    } else {
                                        nonMasterError = null
                                        nonMasterSeedInput = ""
                                        nonMasterPasswordInput = ""
                                        nonMasterUnlockAtMs = identity?.publicId?.let {
                                            AccountWipeManager.get24hBurnUnlockAtMs(context, it)
                                        }
                                        showNonMasterBurnDialog = true
                                    }
                                }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (isBurningAccount) {
                                CircularProgressIndicator(
                                    color = CrimsonKillSwitch,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(22.dp)
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Outlined.DeleteForever,
                                    contentDescription = null,
                                    tint = if (isMasterDevice) CrimsonKillSwitch else scheme.textMuted,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (isBurningAccount) dangerStrings.burnInProgress else dangerStrings.burnTitle,
                                    color = if (isMasterDevice) CrimsonKillSwitch else scheme.textMuted,
                                    fontSize = 15.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = if (isMasterDevice) dangerStrings.burnSubtitleMaster else dangerStrings.burnSubtitleLinked,
                                    color = if (isMasterDevice) scheme.textSecondary else scheme.textMuted,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                }
            }

            // Отдельный экран редактирования @username
            AnimatedVisibility(
                visible = showUsernameEditor,
                enter = slideInVertically { it / 4 } + fadeIn(),
                exit = slideOutVertically { it / 6 } + fadeOut()
            ) {
                UsernameEditorScreen(
                    initialUsername = handle,
                    onSave = { newHandle ->
                        handle = newHandle
                        com.anongram.app.features.transfer.MultiDeviceChatSyncManager.publishHandleUpdate(context, newHandle)
                        com.anongram.app.features.auth.data.MultiAccountStore.syncCurrentIdentity(context)
                        showUsernameEditor = false
                    },
                    onBack = { showUsernameEditor = false }
                )
            }

            // Шторка 3D-барабана дня рождения
            if (showBirthdaySheet) {
                BirthdayWheelSheet(
                    initialDay = bDay,
                    initialMonth = bMonth,
                    initialYear = bYear,
                    onSave = { d, m, y ->
                        bDay = d
                        bMonth = m
                        bYear = y
                        showBirthdaySheet = false
                    },
                    onDelete = if (bDay != null) {
                        {
                            bDay = null
                            bMonth = null
                            bYear = null
                            showBirthdaySheet = false
                        }
                    } else null,
                    onDismiss = { showBirthdaySheet = false }
                )
            }

            // Диалог подтверждения выхода
            if (showLogoutDialog && onLogout != null) {
                AlertDialog(
                    onDismissRequest = { showLogoutDialog = false },
                    containerColor = scheme.card,
                    shape = RoundedCornerShape(24.dp),
                    title = {
                        Text(
                            text = dangerStrings.logoutDialogTitle,
                            color = scheme.textPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                    },
                    text = {
                        Text(
                            text = dangerStrings.logoutDialogBody,
                            color = scheme.textSecondary,
                            fontSize = 14.5.sp
                        )
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                showLogoutDialog = false
                                onLogout()
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = CrimsonKillSwitch,
                                contentColor = scheme.onAccent
                            ),
                            shape = RoundedCornerShape(22.dp)
                        ) {
                            Text(text = dangerStrings.logoutAction, fontWeight = FontWeight.SemiBold)
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = { showLogoutDialog = false },
                            shape = RoundedCornerShape(22.dp)
                        ) {
                            Text(text = strings.cancel, color = scheme.textPrimary)
                        }
                    }
                )
            }

            // Двойное подтверждение безвозвратного удаления аккаунта (только Мастер-устройство)
            if (burnConfirmStep == 1 && onBurnAccountForever != null) {
                AlertDialog(
                    onDismissRequest = { burnConfirmStep = 0 },
                    containerColor = scheme.card,
                    shape = RoundedCornerShape(24.dp),
                    title = {
                        Text(
                            text = dangerStrings.burnStep1Title,
                            color = scheme.textPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                    },
                    text = {
                        Text(
                            text = dangerStrings.burnStep1Body,
                            color = scheme.textSecondary,
                            fontSize = 14.sp
                        )
                    },
                    confirmButton = {
                        Button(
                            onClick = { burnConfirmStep = 2 },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = CrimsonKillSwitch,
                                contentColor = scheme.onAccent
                            ),
                            shape = RoundedCornerShape(22.dp)
                        ) {
                            Text(text = dangerStrings.burnContinue, fontWeight = FontWeight.SemiBold)
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = { burnConfirmStep = 0 },
                            shape = RoundedCornerShape(22.dp)
                        ) {
                            Text(text = strings.cancel, color = scheme.textPrimary)
                        }
                    }
                )
            }

            if (burnConfirmStep == 2 && onBurnAccountForever != null) {
                AlertDialog(
                    onDismissRequest = { if (!isBurningAccount) burnConfirmStep = 0 },
                    containerColor = scheme.card,
                    shape = RoundedCornerShape(24.dp),
                    title = {
                        Text(
                            text = dangerStrings.burnStep2Title,
                            color = CrimsonKillSwitch,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                    },
                    text = {
                        Text(
                            text = dangerStrings.burnStep2Body,
                            color = scheme.textSecondary,
                            fontSize = 14.sp
                        )
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                burnConfirmStep = 0
                                isBurningAccount = true
                                onBurnAccountForever { result ->
                                    isBurningAccount = false
                                    result.onFailure { err ->
                                        val msg = err.message?.takeIf { it.isNotBlank() } ?: ""
                                        bannerText = "${dangerStrings.burnFailedPrefix}$msg".trim()
                                    }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = CrimsonKillSwitch,
                                contentColor = scheme.onAccent
                            ),
                            shape = RoundedCornerShape(22.dp)
                        ) {
                            Text(text = dangerStrings.burnConfirmAction, fontWeight = FontWeight.Bold)
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = { burnConfirmStep = 0 },
                            shape = RoundedCornerShape(22.dp)
                        ) {
                            Text(text = strings.cancel, color = scheme.textPrimary)
                        }
                    }
                )
            }

            if (showNonMasterBurnDialog && onBurnAccountForever != null) {
                val unlockAt = nonMasterUnlockAtMs
                val remainingMs = unlockAt?.let { (it - nowMs).coerceAtLeast(0L) }
                val canBurnByTimer = remainingMs != null && remainingMs <= 0L

                AlertDialog(
                    onDismissRequest = { if (!isBurningAccount) showNonMasterBurnDialog = false },
                    containerColor = scheme.card,
                    shape = RoundedCornerShape(24.dp),
                    title = {
                        Text(
                            text = dangerStrings.nonMasterBurnTitle,
                            color = CrimsonKillSwitch,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                    },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                text = dangerStrings.nonMasterBurnBody,
                                color = scheme.textSecondary,
                                fontSize = 13.sp
                            )
                            OutlinedTextField(
                                value = nonMasterSeedInput,
                                onValueChange = {
                                    nonMasterSeedInput = it
                                    nonMasterError = null
                                },
                                label = { Text(dangerStrings.nonMasterSeedHint, fontSize = 12.sp) },
                                minLines = 3,
                                maxLines = 4,
                                shape = RoundedCornerShape(20.dp),
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (!nonMasterForgotPassword && !canBurnByTimer) {
                                OutlinedTextField(
                                    value = nonMasterPasswordInput,
                                    onValueChange = {
                                        nonMasterPasswordInput = it
                                        nonMasterError = null
                                    },
                                    label = { Text(dangerStrings.nonMasterPasswordHint, fontSize = 12.sp) },
                                    singleLine = true,
                                    shape = RoundedCornerShape(20.dp),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            if (unlockAt == null) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(16.dp))
                                        .clickable {
                                            nonMasterForgotPassword = !nonMasterForgotPassword
                                            nonMasterError = null
                                        }
                                        .padding(vertical = 4.dp)
                                ) {
                                    Checkbox(
                                        checked = nonMasterForgotPassword,
                                        onCheckedChange = {
                                            nonMasterForgotPassword = it
                                            nonMasterError = null
                                        }
                                    )
                                    Text(
                                        text = dangerStrings.nonMasterForgotPassword,
                                        color = scheme.textPrimary,
                                        fontSize = 13.sp
                                    )
                                }
                            } else if (remainingMs != null && remainingMs > 0L) {
                                val totalMin = (remainingMs / 60_000L) + 1L
                                val hrs = totalMin / 60L
                                val mins = totalMin % 60L
                                Text(
                                    text = "${dangerStrings.nonMasterTimerWaitingPrefix} ${hrs}ч ${mins}мин",
                                    color = scheme.accent,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            } else {
                                Text(
                                    text = dangerStrings.nonMasterTimerReady,
                                    color = CrimsonKillSwitch,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            if (!nonMasterError.isNullOrBlank()) {
                                Text(
                                    text = nonMasterError.orEmpty(),
                                    color = CrimsonKillSwitch,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    },
                    confirmButton = {
                        val waitingCooldown = remainingMs != null && remainingMs > 0L && nonMasterForgotPassword
                        Button(
                            enabled = !isBurningAccount && !waitingCooldown,
                            onClick = {
                                val rawWords = nonMasterSeedInput.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
                                val detectedLang = Bip39DictionaryRuEn.validate24Words(rawWords, context)
                                val pid = identity?.publicId.orEmpty()
                                if (detectedLang == null || rawWords.size != 24) {
                                    nonMasterError = dangerStrings.nonMasterSeedError
                                    return@Button
                                }
                                val normWords = rawWords.map { Bip39DictionaryRuEn.normalizeWord(it, detectedLang) }
                                val phrase = SeedPhrase(words = normWords, language = detectedLang)
                                val derivedPid = runCatching {
                                    KeyGenerator.deriveIdentity("", phrase, deviceRole = DeviceRole.MASTER).publicId
                                }.getOrNull()
                                if (pid.isBlank() || !derivedPid.equals(pid, ignoreCase = true)) {
                                    nonMasterError = dangerStrings.nonMasterSeedMismatch
                                    return@Button
                                }

                                if (canBurnByTimer) {
                                    isBurningAccount = true
                                    scope.launch {
                                        val res = AccountWipeManager.burnAccountForever(context, overrideSeedPhrase = phrase)
                                        isBurningAccount = false
                                        res.onSuccess { showNonMasterBurnDialog = false }
                                            .onFailure { nonMasterError = it.message ?: dangerStrings.burnFailedPrefix }
                                    }
                                    return@Button
                                }

                                if (nonMasterForgotPassword) {
                                    val newUnlock = AccountWipeManager.start24hBurnCooldown(context, pid)
                                    nonMasterUnlockAtMs = newUnlock
                                    nonMasterError = null
                                    return@Button
                                }

                                isBurningAccount = true
                                scope.launch {
                                    val pwRes = AccountWipeManager.verifyCloudPasswordForBurn(context, nonMasterPasswordInput)
                                    if (pwRes.isFailure) {
                                        isBurningAccount = false
                                        nonMasterError = dangerStrings.nonMasterPasswordError
                                        return@launch
                                    }
                                    val burnRes = AccountWipeManager.burnAccountForever(context, overrideSeedPhrase = phrase)
                                    isBurningAccount = false
                                    burnRes.onSuccess { showNonMasterBurnDialog = false }
                                        .onFailure { nonMasterError = it.message ?: dangerStrings.burnFailedPrefix }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = CrimsonKillSwitch,
                                contentColor = scheme.onAccent
                            ),
                            shape = RoundedCornerShape(22.dp)
                        ) {
                            Text(
                                text = when {
                                    canBurnByTimer || !nonMasterForgotPassword -> dangerStrings.burnConfirmAction
                                    unlockAt == null -> dangerStrings.nonMasterStartTimer
                                    else -> dangerStrings.nonMasterTimerActiveBtn
                                },
                                fontWeight = FontWeight.Bold
                            )
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = { showNonMasterBurnDialog = false },
                            shape = RoundedCornerShape(22.dp)
                        ) {
                            Text(text = strings.cancel, color = scheme.textPrimary)
                        }
                    }
                )
            }

            // Кастомное тематическое уведомление снизу
            AnimatedVisibility(
                visible = bannerText != null,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .safeNavigationBarPadding()
                    .padding(horizontal = 20.dp, vertical = 22.dp)
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(22.dp))
                        .background(scheme.card)
                        .border(0.9.dp, scheme.cardBorder, RoundedCornerShape(22.dp))
                        .padding(horizontal = 16.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CheckCircleOutline,
                        contentDescription = null,
                        tint = scheme.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = bannerText.orEmpty(),
                        color = scheme.textPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}

@Composable
private fun BorderlessAccountInput(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    singleLine: Boolean = true
) {
    val scheme = LocalAnonGramScheme.current
    Box(modifier = Modifier.fillMaxWidth()) {
        if (value.isEmpty()) {
            Text(
                text = placeholder,
                color = scheme.textMuted,
                fontSize = 15.5.sp
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = singleLine,
            cursorBrush = SolidColor(scheme.accent),
            textStyle = TextStyle(
                color = scheme.textPrimary,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Normal
            ),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun AccountInfoRow(
    icon: ImageVector,
    iconBg: Color,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(iconBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(18.dp)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = scheme.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = subtitle,
                color = scheme.textMuted,
                fontSize = 12.5.sp
            )
        }
    }
}

private data class AccountDangerStrings(
    val logoutAction: String,
    val logoutDialogTitle: String,
    val logoutDialogBody: String,
    val burnTitle: String,
    val burnSubtitleMaster: String,
    val burnSubtitleLinked: String,
    val burnStep1Title: String,
    val burnStep1Body: String,
    val burnContinue: String,
    val burnStep2Title: String,
    val burnStep2Body: String,
    val burnConfirmAction: String,
    val burnInProgress: String,
    val burnFailedPrefix: String,
    val nonMasterBurnTitle: String,
    val nonMasterBurnBody: String,
    val nonMasterSeedHint: String,
    val nonMasterPasswordHint: String,
    val nonMasterForgotPassword: String,
    val nonMasterStartTimer: String,
    val nonMasterTimerActiveBtn: String,
    val nonMasterTimerWaitingPrefix: String,
    val nonMasterTimerReady: String,
    val nonMasterSeedError: String,
    val nonMasterSeedMismatch: String,
    val nonMasterPasswordError: String
)

private object AccountDangerI18n {
    private val ru = AccountDangerStrings(
        logoutAction = "Выйти с устройства",
        logoutDialogTitle = "Выйти с устройства?",
        logoutDialogBody = "Локальная база данных и сеанс этого аккаунта на данном устройстве будут полностью удалены.",
        burnTitle = "Удалить аккаунт навсегда",
        burnSubtitleMaster = "Безвозвратно уничтожить аккаунт и данные на сервере",
        burnSubtitleLinked = "С этого устройства удаление только по 24 словам и паролю (или через 24 ч)",
        burnStep1Title = "Удалить аккаунт навсегда?",
        burnStep1Body = "Ваш профиль, контакты и зашифрованный Passport Blob будут безвозвратно удалены с сервера. Восстановить аккаунт даже по seed-фразе из 24 слов будет невозможно.",
        burnContinue = "Продолжить",
        burnStep2Title = "Окончательное подтверждение",
        burnStep2Body = "Это действие нельзя отменить. Нажмите «Уничтожить навсегда», чтобы полностью стереть аккаунт.",
        burnConfirmAction = "Уничтожить навсегда",
        burnInProgress = "Удаление аккаунта...",
        burnFailedPrefix = "Ошибка удаления: ",
        nonMasterBurnTitle = "Удаление с привязанного устройства",
        nonMasterBurnBody = "Введите 24-словную seed-фразу и облачный пароль. Если вы забыли облачный пароль, после проверки seed-фразы включится защитный таймер на 24 часа.",
        nonMasterSeedHint = "24 слова seed-фразы через пробел",
        nonMasterPasswordHint = "Облачный пароль восстановления",
        nonMasterForgotPassword = "Не помню облачный пароль",
        nonMasterStartTimer = "Запустить таймер 24 ч",
        nonMasterTimerActiveBtn = "Ожидание 24 ч",
        nonMasterTimerWaitingPrefix = "Подтверждение будет доступно через",
        nonMasterTimerReady = "24 часа прошли — введите 24 слова и подтвердите удаление",
        nonMasterSeedError = "Введите корректные 24 слова BIP-39",
        nonMasterSeedMismatch = "Эти 24 слова не принадлежат текущему аккаунту",
        nonMasterPasswordError = "Неверный облачный пароль. Если забыли — выберите опцию ниже для таймера 24 ч."
    )

    private val en = AccountDangerStrings(
        logoutAction = "Log out from this device",
        logoutDialogTitle = "Log out from this device?",
        logoutDialogBody = "The local database and session for this account on this device will be permanently cleared.",
        burnTitle = "Delete account forever",
        burnSubtitleMaster = "Permanently destroy account and server data",
        burnSubtitleLinked = "On linked device: requires 24-word seed + cloud password (or 24h cooldown)",
        burnStep1Title = "Delete account forever?",
        burnStep1Body = "Your profile, contacts, and encrypted Passport Blob will be permanently erased from the server. Recovery via your 24-word seed phrase will no longer be possible.",
        burnContinue = "Continue",
        burnStep2Title = "Final confirmation",
        burnStep2Body = "This action is irreversible. Tap \"Destroy forever\" to erase your account completely.",
        burnConfirmAction = "Destroy forever",
        burnInProgress = "Deleting account...",
        burnFailedPrefix = "Deletion failed: ",
        nonMasterBurnTitle = "Delete from linked device",
        nonMasterBurnBody = "Enter your 24-word seed phrase and cloud recovery password. If you forgot your password, a 24-hour security cooldown is required after seed verification.",
        nonMasterSeedHint = "24 seed words separated by spaces",
        nonMasterPasswordHint = "Cloud recovery password",
        nonMasterForgotPassword = "I forgot my cloud password",
        nonMasterStartTimer = "Start 24h timer",
        nonMasterTimerActiveBtn = "Waiting 24h",
        nonMasterTimerWaitingPrefix = "Confirmation unlocks in",
        nonMasterTimerReady = "24h elapsed — confirm your 24-word seed phrase to destroy",
        nonMasterSeedError = "Please enter valid 24 BIP-39 words",
        nonMasterSeedMismatch = "This seed phrase does not match the active account",
        nonMasterPasswordError = "Incorrect cloud password. Use the 24h cooldown option below if forgotten."
    )

    fun forLanguage(isRu: Boolean): AccountDangerStrings = if (isRu) ru else en
}
