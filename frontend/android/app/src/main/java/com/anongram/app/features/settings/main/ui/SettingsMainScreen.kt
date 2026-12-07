package com.anongram.app.features.settings.main.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import com.anongram.app.core.ui.AnonGramGlassHeaderColumn
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import com.anongram.app.features.settings.common.ui.settingsGlassPill
import com.anongram.app.features.settings.dev.i18n.DevModeI18n
import com.anongram.app.features.settings.modules.i18n.ModulesI18n
import dev.chrisbanes.haze.HazeProgressive
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.settings.common.ui.settingsGlassPill
import com.anongram.app.features.settings.main.ui.components.AccountsSectionCard
import com.anongram.app.features.settings.main.ui.components.ConnectedAccountItem
import com.anongram.app.features.settings.main.ui.components.SettingsItemRow
import com.anongram.app.features.settings.main.ui.components.SettingsOverflowMenu
import com.anongram.app.features.settings.main.ui.components.SettingsProfileHeader
import com.anongram.app.features.settings.navigation.SettingsRoute
import com.anongram.app.features.settings.qr.i18n.QrI18n

/**
 * Главный экран раздела «Настройки» (Макеты 1 и 2).
 *
 * Включает:
 * - Закреплённую сверху полупрозрачную шапку с эффектом матового стекла (блюр-вуаль),
 *   круглой кнопкой QR слева и островком «Поиск + 3 точки» справа, которая остаётся на месте при прокрутке;
 * - Шапку профиля с крупным аватаром, бейджем камеры, именем и хэндлом;
 * - Карточку мульти-аккаунтов («Аккаунты»);
 * - Сгруппированный список из 9 подразделов настроек с цветными иконками;
 * - Всплывающее меню «Выход» по нажатию на три точки.
 */
@Composable
fun SettingsMainScreen(
    onNavigate: (SettingsRoute) -> Unit,
    onLogout: () -> Unit = {},
    onAddAccount: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val vault = remember { KeystoreVault(context) }
    val activeAccountId by com.anongram.app.features.auth.data.MultiAccountStore.activeAccountId.collectAsState()
    val storedAccounts by com.anongram.app.features.auth.data.MultiAccountStore.accounts.collectAsState()
    val profileMeta by com.anongram.app.features.profile.data.ProfileMetaStore.profileFlow.collectAsState()
    val identity = remember(activeAccountId) { vault.loadIdentity() }
    val currentLanguage by LanguageSettingsStore.language.collectAsState()
    val animState by AnimationsSettingsStore.state.collectAsState()
    val hazeState = remember { HazeState() }
    val switchScope = androidx.compose.runtime.rememberCoroutineScope()

    androidx.compose.runtime.LaunchedEffect(Unit) {
        com.anongram.app.features.auth.data.MultiAccountStore.ensureInitialized(context)
        com.anongram.app.features.profile.data.ProfileMetaStore.ensureLoaded(context)
    }

    val displayName = profileMeta?.displayName?.takeIf { it.isNotBlank() && !it.equals("null", true) }
        ?: identity?.nickname?.takeIf { it.isNotBlank() && !it.equals("null", true) }
        ?: "Anon"
    val cleanHandle = (identity?.handle ?: profileMeta?.username)
        ?.removePrefix("@")?.trim()
        ?.takeIf { it.isNotBlank() && !it.equals("null", true) }
    val publicShort = identity?.publicId?.take(8)?.let { "0x$it" } ?: "Anon"
    val subtitleInfo = if (cleanHandle != null) "$publicShort • @$cleanHandle" else publicShort

    var overflowExpanded by remember { mutableStateOf(false) }
    val scrollState = rememberScrollState()

    // Плавное проявление матовой полупрозрачной шапки при прокрутке вниз
    val headerScrollFraction by remember {
        derivedStateOf { (scrollState.value / 180f).coerceIn(0f, 1f) }
    }
    val animatedHeaderAlpha by animateFloatAsState(
        targetValue = headerScrollFraction,
        label = "settingsStickyHeaderAlpha"
    )
    val showCollapsedTitle by remember {
        derivedStateOf { scrollState.value > 60 }
    }

    val scheme = LocalAnonGramScheme.current

    val connectedAccounts = remember(storedAccounts, activeAccountId, displayName, identity?.publicId, cleanHandle, scheme.accent) {
        val currentId = activeAccountId ?: identity?.publicId?.take(16)?.lowercase()
        if (storedAccounts.isNotEmpty()) {
            storedAccounts.map { acc ->
                val isCurrent = acc.id == currentId
                ConnectedAccountItem(
                    id = acc.id,
                    name = if (isCurrent) displayName else acc.displayName,
                    subtitle = acc.handle ?: if (isCurrent && cleanHandle != null) "@$cleanHandle" else "0x${acc.id.take(8)}",
                    avatarColorStart = scheme.accent,
                    avatarColorEnd = scheme.accentDim,
                    avatarSpec = acc.avatarSpec,
                    unreadCount = 0,
                    isCurrent = isCurrent
                )
            }
        } else {
            listOf(
                ConnectedAccountItem(
                    id = identity?.publicId ?: "current",
                    name = displayName,
                    subtitle = cleanHandle?.let { "@$it" } ?: publicShort,
                    avatarColorStart = scheme.accent,
                    avatarColorEnd = scheme.accentDim,
                    unreadCount = 0,
                    isCurrent = true
                )
            )
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(scheme.background)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                if (overflowExpanded) overflowExpanded = false
            }
    ) {
        // 1. Прокручиваемый контент настроек (проходит под полупрозрачной закреплённой шапкой)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(state = hazeState)
                .background(scheme.background)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .safeStatusBarPadding()
                    .padding(top = 46.dp)
                    .padding(horizontal = 14.dp)
                    .padding(bottom = 115.dp)
            ) {
            // Шапка профиля (Аватар с камерой + Имя + Хэндл)
            SettingsProfileHeader(
                displayName = displayName,
                subtitleText = subtitleInfo,
                onAvatarClick = { onNavigate(SettingsRoute.ProfileAvatar) }
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Карточка «Аккаунты» (выдвижной переключатель между A и B + «Добавить аккаунт»)
            AccountsSectionCard(
                accounts = connectedAccounts,
                onAccountClick = { item ->
                    if (!item.isCurrent) {
                        val appCtx = context.applicationContext
                        switchScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                            val ok = com.anongram.app.features.auth.data.MultiAccountStore.switchAccount(appCtx, item.id)
                            if (!ok) {
                                // Зависший/отозванный аккаунт без валидного слота или БД -> очищаем из списка и диска
                                com.anongram.app.features.auth.data.MultiAccountStore.purgeInactiveAccount(appCtx, item.id)
                                com.anongram.app.features.auth.data.wipe.AccountWipeManager
                                    .shredSingleAccountArtifacts(appCtx, item.id, item.id)
                                val msg = if (currentLanguage == AppLanguage.RU) {
                                    "Сеанс аккаунта завершён, локальные данные очищены"
                                } else {
                                    "Account session ended, local data wiped"
                                }
                                com.anongram.app.core.ui.AnonToastController.show(msg)
                            }
                        }
                    } else {
                        onNavigate(SettingsRoute.Account)
                    }
                },
                onAddAccount = onAddAccount
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Основная карточка подразделов настроек (9 разделов)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(scheme.card)
                    .border(1.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                    .padding(vertical = 6.dp)
            ) {
                SettingsItemRow(
                    icon = Icons.Default.AccountCircle,
                    iconBackgroundColor = Color(0xFF29B6F6),
                    title = "Аккаунт",
                    subtitle = "Номер, имя пользователя, «О себе»",
                    onClick = { onNavigate(SettingsRoute.Account) }
                )

                SettingsItemRow(
                    icon = Icons.Default.ChatBubble,
                    iconBackgroundColor = Color(0xFFFFA726),
                    title = "Настройки чатов",
                    subtitle = "Размер текста, тема чата, ссылки",
                    onClick = { onNavigate(SettingsRoute.ChatSettings) }
                )

                SettingsItemRow(
                    icon = Icons.Default.Key,
                    iconBackgroundColor = Color(0xFF66BB6A),
                    title = "Конфиденциальность",
                    subtitle = "Время захода, устройства, ключи доступа",
                    onClick = { onNavigate(SettingsRoute.Privacy) }
                )

                SettingsItemRow(
                    icon = Icons.Default.Security,
                    iconBackgroundColor = Color(0xFF43A047),
                    title = "Безопасность",
                    subtitle = "Код-пароль, биометрия, квантовая защита",
                    onClick = { onNavigate(SettingsRoute.Security) }
                )

                SettingsItemRow(
                    icon = Icons.AutoMirrored.Filled.VolumeUp,
                    iconBackgroundColor = Color(0xFFEF5350),
                    title = "Уведомления",
                    subtitle = "Звуки, звонки, счётчик сообщений",
                    onClick = { onNavigate(SettingsRoute.Notifications) }
                )

                SettingsItemRow(
                    icon = Icons.Default.PieChart,
                    iconBackgroundColor = Color(0xFF5C6BC0),
                    title = "Данные и память",
                    subtitle = "Настройки загрузки медиафайлов",
                    onClick = { onNavigate(SettingsRoute.DataStorage) }
                )

                SettingsItemRow(
                    icon = Icons.Default.AutoAwesome,
                    iconBackgroundColor = Color(0xFFEC407A),
                    title = "Анимации",
                    subtitle = "Плавные переходы, размытие Glass, эффекты",
                    onClick = { onNavigate(SettingsRoute.Animations) }
                )

                SettingsItemRow(
                    icon = Icons.Default.Devices,
                    iconBackgroundColor = Color(0xFF26A69A),
                    title = "Устройства",
                    subtitle = "Управление активными сеансами",
                    onClick = { onNavigate(SettingsRoute.Devices) }
                )

                SettingsItemRow(
                    icon = Icons.Default.BatteryChargingFull,
                    iconBackgroundColor = Color(0xFFFB8C00),
                    title = "Энергосбережение",
                    subtitle = "Экономия энергии при низком заряде",
                    onClick = { onNavigate(SettingsRoute.Battery) }
                )

                SettingsItemRow(
                    icon = Icons.Default.Language,
                    iconBackgroundColor = Color(0xFFAB47BC),
                    title = "Язык",
                    subtitle = currentLanguage.displayName,
                    onClick = { onNavigate(SettingsRoute.Language) }
                )

                val modulesStrings = ModulesI18n.current
                SettingsItemRow(
                    icon = Icons.Default.Extension,
                    iconBackgroundColor = Color(0xFF00ACC1),
                    title = modulesStrings.modulesTitle,
                    subtitle = modulesStrings.modulesMenuSubtitle,
                    onClick = { onNavigate(SettingsRoute.Modules) }
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Дополнительный блок крипто-возможностей AnonGram
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(scheme.card)
                    .border(1.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                    .padding(vertical = 6.dp)
            ) {
                SettingsItemRow(
                    icon = Icons.Default.Star,
                    iconBackgroundColor = scheme.accent,
                    iconTint = scheme.onAccent,
                    title = "AnonGram Quantum Core",
                    subtitle = "Пост-квантовое шифрование ML-DSA-87",
                    onClick = { onNavigate(SettingsRoute.Privacy) }
                )

                val devStrings = DevModeI18n.current
                SettingsItemRow(
                    icon = Icons.Default.Terminal,
                    iconBackgroundColor = scheme.surface,
                    iconTint = scheme.accent,
                    title = devStrings.menuTitle,
                    subtitle = devStrings.menuSubtitle,
                    onClick = { onNavigate(SettingsRoute.DevMode) }
                )
            }
        }
        }

        // 2. Закреплённая сверху полупрозрачная шапка с прогрессивным матовым стеклом (Telegram Progressive Blur):
        // Блюр плавно растворяется к нижнему краю до 0%, поэтому граница шапки абсолютно незаметна.
        AnonGramGlassHeaderColumn(
            hazeState = hazeState,
            glassBlurEnabled = animState.glassBlurEnabled,
            scrollFraction = animatedHeaderAlpha,
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .safeStatusBarPadding()
                    .padding(horizontal = 14.dp, vertical = 4.dp)
                    .height(44.dp)
            ) {
                // Круглая кнопка QR слева
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .size(38.dp)
                        .settingsGlassPill(
                            hazeState = hazeState,
                            shape = CircleShape,
                            glassBlurEnabled = animState.glassBlurEnabled
                        )
                        .clickable { onNavigate(SettingsRoute.MyQr) },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.QrCode2,
                        contentDescription = QrI18n.forLanguage(currentLanguage).myQrCode,
                        tint = scheme.textPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }

                // Заголовок строго по центру всего экрана (адаптивно для любых размеров)
                Text(
                    text = if (currentLanguage == AppLanguage.RU) "Настройки" else "Settings",
                    color = scheme.textPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center)
                )

                // Островок Поиск + Меню 3 точки справа
                Row(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .settingsGlassPill(
                            hazeState = hazeState,
                            shape = RoundedCornerShape(22.dp),
                            glassBlurEnabled = animState.glassBlurEnabled
                        )
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .clickable { onNavigate(SettingsRoute.Search) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = if (currentLanguage == AppLanguage.RU) "Поиск настроек" else "Search settings",
                            tint = scheme.textPrimary,
                            modifier = Modifier.size(19.dp)
                        )
                    }

                    Spacer(modifier = Modifier.width(2.dp))

                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .clickable { overflowExpanded = !overflowExpanded },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = if (currentLanguage == AppLanguage.RU) "Меню" else "Menu",
                            tint = scheme.textPrimary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }

            // Плавный хвост прогрессивного блюра, чтобы низ шапки растворялся полностью без шва
            Spacer(modifier = Modifier.height(16.dp))
        }

        // 3. Выпадающее меню «Выход» (Макет 2) с чистым подтверждением
        var showQuickLogoutDialog by remember { mutableStateOf(false) }
        SettingsOverflowMenu(
            expanded = overflowExpanded,
            onLogoutClick = {
                overflowExpanded = false
                showQuickLogoutDialog = true
            },
            modifier = Modifier
                .align(Alignment.TopEnd)
                .safeStatusBarPadding()
                .padding(top = 46.dp, end = 16.dp)
        )

        if (showQuickLogoutDialog) {
            val isRu = currentLanguage == AppLanguage.RU
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { showQuickLogoutDialog = false },
                containerColor = scheme.card,
                shape = RoundedCornerShape(24.dp),
                title = {
                    Text(
                        text = if (isRu) "Выйти из аккаунта?" else "Log out of account?",
                        color = scheme.textPrimary,
                        fontWeight = FontWeight.Bold
                    )
                },
                text = {
                    Text(
                        text = if (isRu) {
                            "Текущая сессия будет завершена, а локальная зашифрованная база данных этого аккаунта удалена с устройства."
                        } else {
                            "This session will be terminated and the local encrypted database for this account will be wiped from the device."
                        },
                        color = scheme.textSecondary,
                        fontSize = 13.5.sp
                    )
                },
                confirmButton = {
                    androidx.compose.material3.Button(
                        onClick = {
                            showQuickLogoutDialog = false
                            onLogout()
                        },
                        shape = RoundedCornerShape(22.dp),
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                            containerColor = com.anongram.app.core.theme.CrimsonKillSwitch,
                            contentColor = scheme.onAccent
                        )
                    ) {
                        Text(if (isRu) "Выйти" else "Log out", fontWeight = FontWeight.SemiBold)
                    }
                },
                dismissButton = {
                    androidx.compose.material3.TextButton(onClick = { showQuickLogoutDialog = false }) {
                        Text(if (isRu) "Отмена" else "Cancel", color = scheme.textPrimary)
                    }
                }
            )
        }
    }
}
