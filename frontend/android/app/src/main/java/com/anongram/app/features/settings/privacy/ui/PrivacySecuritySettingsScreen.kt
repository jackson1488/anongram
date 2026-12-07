package com.anongram.app.features.settings.privacy.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.navigation.AnonGramSubScreenTransitionHost
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.contacts.data.InMemoryContactRepository
import com.anongram.app.features.settings.common.ui.SettingsGlassScaffold
import com.anongram.app.features.settings.privacy.data.PrivacyAudience
import com.anongram.app.features.settings.privacy.data.PrivacyPolicyStore
import com.anongram.app.features.settings.privacy.data.PrivacyRuleKey
import com.anongram.app.features.settings.privacy.i18n.PrivacyI18n
import com.anongram.app.features.settings.privacy.i18n.PrivacyStrings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Экран «Конфиденциальность» (`features/settings/privacy/`):
 * - Бесшовная матовая шапка с прогрессивным Haze-блюром (`SettingsGlassScaffold`);
 * - Zero-Knowledge клиентская модель: сервер не знает контактов и исключений;
 *   при выборе «Никто» поля профиля удаляются с публичного паспорта на сервере;
 * - Раздельные настройки: Звонки (с P2P), Голосовые сообщения и Видеосообщения;
 * - Плавные переходы подэкранов через `AnonGramSubScreenTransitionHost`.
 */
@Composable
fun PrivacySecuritySettingsScreen(
    publicKeyHex: String,
    onBack: () -> Unit,
    onInnerScreenActiveChange: (Boolean) -> Unit = {}
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = PrivacyI18n.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        PrivacyPolicyStore.load(context)
        com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.ensureInitialized(context)
    }

    val policy by PrivacyPolicyStore.state.collectAsState()
    val blockedIds by com.anongram.app.features.chats.user_profile.data.BlockedUsersStore.blockedIds.collectAsState()
    val devicePerms by com.anongram.app.features.settings.devices.remote.data.LocalDevicePermissionsStore.state.collectAsState()
    val remoteStrings = com.anongram.app.features.settings.devices.remote.i18n.RemoteControlI18n.current
    var activeRule by remember { mutableStateOf<PrivacyRuleKey?>(null) }
    var showBlockedUsersScreen by remember { mutableStateOf(false) }
    var showInactivityDialog by remember { mutableStateOf(false) }

    LaunchedEffect(devicePerms.canEditPrivacy) {
        if (!devicePerms.canEditPrivacy) {
            activeRule = null
            showInactivityDialog = false
        }
    }

    LaunchedEffect(activeRule, showBlockedUsersScreen) {
        onInnerScreenActiveChange(activeRule != null || showBlockedUsersScreen)
    }
    DisposableEffect(Unit) {
        onDispose { onInnerScreenActiveChange(false) }
    }

    fun audienceLabel(audience: PrivacyAudience): String = when (audience) {
        PrivacyAudience.EVERYBODY -> strings.audienceEverybody
        PrivacyAudience.CONTACTS -> strings.audienceContacts
        PrivacyAudience.NOBODY -> strings.audienceNobody
    }

    fun syncZeroKnowledgePassportIfNeeded(key: PrivacyRuleKey, audience: PrivacyAudience) {
        if (audience != PrivacyAudience.NOBODY) return
        if (key == PrivacyRuleKey.BIO) {
            com.anongram.app.features.profile.data.ProfileMetaStore.saveFields(context, bio = "")
            return
        }
        if (key == PrivacyRuleKey.BIRTHDAY) {
            com.anongram.app.features.profile.data.ProfileMetaStore.saveFields(context, birthday = "")
            return
        }
        if (key != PrivacyRuleKey.PROFILE_PHOTOS) return
        scope.launch(Dispatchers.IO) {
            runCatching {
                val vault = KeystoreVault(context)
                val identity = vault.loadIdentity() ?: return@runCatching
                val publicId = identity.publicId.trim().lowercase()
                if (publicId.isBlank()) return@runCatching
                val deviceIdHex = vault.loadDeviceIdHex()?.trim()?.lowercase().orEmpty()
                val nonce = AuthRemoteApi.fetchChallenge(context, publicId, "set_avatar").getOrNull() ?: return@runCatching
                val isMaster = vault.loadSeedPhrase() != null
                val actorTag = if (isMaster || deviceIdHex.isBlank()) "master" else deviceIdHex
                val payload = com.anongram.app.features.auth.data.crypto.KeyGenerator.buildAuthSigningMessage(
                    action = "set_avatar",
                    publicId = publicId,
                    nonce = nonce,
                    extra = "$actorTag:0"
                )
                var edHex = ""
                var mlB64 = ""
                if (isMaster) {
                    val phrase = vault.loadSeedPhrase() ?: return@runCatching
                    val hybrid = com.anongram.app.features.auth.data.crypto.KeyGenerator.signHybridWithSeedPhrase(phrase, payload)
                    edHex = hybrid.ed25519Hex
                    mlB64 = hybrid.mldsaBase64
                } else {
                    val seedHex = vault.loadDeviceSeedHex() ?: return@runCatching
                    val bytes = com.anongram.app.features.auth.data.crypto.KeyGenerator.hexToBytes(seedHex)
                    edHex = com.anongram.app.features.auth.data.crypto.KeyGenerator.bytesToHex(
                        com.anongram.app.features.auth.data.crypto.KeyGenerator.signEd25519(bytes, payload)
                    )
                }
                AuthRemoteApi.publishAccountAvatar(
                    context = context,
                    publicId = publicId,
                    deviceIdHex = deviceIdHex,
                    avatarSpec = "",
                    nonce = nonce,
                    ed25519Hex = edHex,
                    mldsaBase64 = mlB64,
                    avatarsJson = "[]"
                )
            }
        }
    }

    val currentSubRoute: Any = when {
        showBlockedUsersScreen -> "blocked_users"
        activeRule != null -> activeRule!!
        else -> "root"
    }
    AnonGramSubScreenTransitionHost(
        targetState = currentSubRoute,
        depthOf = { if (it == "root") 0 else 1 },
        canGoBack = currentSubRoute != "root",
        previousState = if (currentSubRoute != "root") "root" else null,
        onBack = {
            activeRule = null
            showBlockedUsersScreen = false
        }
    ) { route ->
        if (route == "blocked_users") {
            BlockedUsersScreen(
                strings = strings,
                canEditPrivacy = devicePerms.canEditPrivacy,
                onBack = { showBlockedUsersScreen = false }
            )
        } else if (route !is PrivacyRuleKey) {
            SettingsGlassScaffold(
                title = strings.title,
                backContentDescription = strings.back,
                onBack = onBack
            ) {
                val canEditPrivacy = devicePerms.canEditPrivacy
                fun openPrivacyRule(rule: PrivacyRuleKey) {
                    if (canEditPrivacy) activeRule = rule
                }
                if (!canEditPrivacy) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(scheme.card)
                            .border(1.dp, scheme.cardBorder, RoundedCornerShape(18.dp))
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Lock,
                            contentDescription = null,
                            tint = scheme.accent,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = remoteStrings.restrictedPrivacyBanner,
                            color = scheme.textSecondary,
                            fontSize = 12.5.sp,
                            lineHeight = 16.sp
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                }

                // Карточка «Чёрный список» (локальное SQLCipher-хранение + E2EE синк)
                PrivacySectionCard(header = null) {
                    PrivacyItemRow(
                        label = strings.blockedUsersTitle,
                        value = strings.blockedUsersCount(blockedIds.size),
                        onClick = { showBlockedUsersScreen = true }
                    )
                }
                Spacer(modifier = Modifier.height(14.dp))

                // Основная карточка правил конфиденциальности
                PrivacySectionCard(header = strings.sectionPrivacy) {
                    PrivacyItemRow(
                        label = strings.lastSeen,
                        value = audienceLabel(policy.ruleOf(PrivacyRuleKey.LAST_SEEN).audience),
                        onClick = { openPrivacyRule(PrivacyRuleKey.LAST_SEEN) }
                    )
                    PrivacyDivider()
                    PrivacyItemRow(
                        label = strings.typingStatus,
                        value = audienceLabel(policy.ruleOf(PrivacyRuleKey.TYPING).audience),
                        onClick = { openPrivacyRule(PrivacyRuleKey.TYPING) }
                    )
                    PrivacyDivider()
                    PrivacyItemRow(
                        label = strings.profilePhotos,
                        value = audienceLabel(policy.ruleOf(PrivacyRuleKey.PROFILE_PHOTOS).audience),
                        onClick = { openPrivacyRule(PrivacyRuleKey.PROFILE_PHOTOS) }
                    )
                    PrivacyDivider()
                    PrivacyItemRow(
                        label = strings.forwarding,
                        value = strings.forwardingAlwaysAnonymous,
                        onClick = {
                            com.anongram.app.core.ui.AnonToastController.show(strings.forwardingAlwaysAnonymous)
                        }
                    )
                    PrivacyDivider()
                    PrivacyItemRow(
                        label = strings.calls,
                        value = audienceLabel(policy.ruleOf(PrivacyRuleKey.CALLS).audience),
                        onClick = { openPrivacyRule(PrivacyRuleKey.CALLS) }
                    )
                    PrivacyDivider()
                    PrivacyItemRow(
                        label = strings.voiceMessages,
                        value = audienceLabel(policy.ruleOf(PrivacyRuleKey.VOICE_MESSAGES).audience),
                        onClick = { openPrivacyRule(PrivacyRuleKey.VOICE_MESSAGES) }
                    )
                    PrivacyDivider()
                    PrivacyItemRow(
                        label = strings.videoMessages,
                        value = audienceLabel(policy.ruleOf(PrivacyRuleKey.VIDEO_MESSAGES).audience),
                        onClick = { openPrivacyRule(PrivacyRuleKey.VIDEO_MESSAGES) }
                    )
                    PrivacyDivider()
                    PrivacyItemRow(
                        label = strings.birthday,
                        value = audienceLabel(policy.ruleOf(PrivacyRuleKey.BIRTHDAY).audience),
                        onClick = { openPrivacyRule(PrivacyRuleKey.BIRTHDAY) }
                    )
                    PrivacyDivider()
                    PrivacyItemRow(
                        label = strings.bio,
                        value = audienceLabel(policy.ruleOf(PrivacyRuleKey.BIO).audience),
                        onClick = { openPrivacyRule(PrivacyRuleKey.BIO) }
                    )
                    PrivacyDivider()
                    PrivacyItemRow(
                        label = strings.invites,
                        value = audienceLabel(policy.ruleOf(PrivacyRuleKey.INVITES).audience),
                        onClick = { openPrivacyRule(PrivacyRuleKey.INVITES) }
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = strings.zeroKnowledgeFooter,
                    color = scheme.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(horizontal = 8.dp)
                )

                Spacer(modifier = Modifier.height(16.dp))

                // Отдельный блок «Статус прочтения» (взаимный, применяется ко всем)
                PrivacySectionCard(header = null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = canEditPrivacy) {
                                PrivacyPolicyStore.updateReadReceiptsEnabled(context, !policy.readReceiptsEnabled)
                            }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = strings.readStatusTitle,
                            color = scheme.textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = policy.readReceiptsEnabled,
                            enabled = canEditPrivacy,
                            onCheckedChange = {
                                PrivacyPolicyStore.updateReadReceiptsEnabled(context, it)
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = scheme.onAccent,
                                checkedTrackColor = scheme.accent,
                                uncheckedThumbColor = scheme.textSecondary,
                                uncheckedTrackColor = scheme.surface
                            )
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = strings.readStatusSubtitle,
                    color = scheme.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(horizontal = 8.dp)
                )

                Spacer(modifier = Modifier.height(18.dp))

                // Блок автоудаления аккаунта
                PrivacySectionCard(header = strings.sectionDeleteAccount) {
                    PrivacyItemRow(
                        label = strings.ifAwayFor,
                        value = strings.monthsFormat(policy.inactivityMonths),
                        onClick = { showInactivityDialog = true }
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = strings.deleteAccountFooter,
                    color = scheme.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(horizontal = 8.dp)
                )
            }
        } else {
            val ruleKey = route
            PrivacyRuleDetailScreen(
                ruleKey = ruleKey,
                strings = strings,
                onBack = { activeRule = null },
                onSave = { audience, allow, deny, hideRead, callsP2p ->
                    PrivacyPolicyStore.updateRule(
                        context = context,
                        key = ruleKey,
                        audience = audience,
                        alwaysAllow = allow,
                        alwaysDeny = deny,
                        hideReadTime = hideRead,
                        callsP2pAudience = callsP2p
                    )
                    com.anongram.app.features.transfer.MultiDeviceChatSyncManager.publishPrivacySync(context)
                    com.anongram.app.features.transfer.MultiDeviceChatSyncManager.publishFullProfileSync(context)
                    com.anongram.app.features.transfer.MultiDeviceChatSyncManager.publishPeerAclForKnownPeers(context)
                    com.anongram.app.core.ui.AnonToastController.show(strings.savedBanner)
                    activeRule = null
                }
            )
        }
    }

    if (showInactivityDialog) {
        val options = listOf(1, 3, 6, 12)
        AlertDialog(
            onDismissRequest = { showInactivityDialog = false },
            containerColor = scheme.surface,
            title = {
                Text(
                    text = strings.ifAwayFor,
                    color = scheme.textPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column {
                    options.forEach { months ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable {
                                    PrivacyPolicyStore.updateInactivityMonths(context, months)
                                    com.anongram.app.features.transfer.MultiDeviceChatSyncManager.publishPrivacySync(context)
                                    showInactivityDialog = false
                                    scope.launch(Dispatchers.IO) {
                                        runCatching {
                                            val vault = KeystoreVault(context)
                                            val identity = vault.loadIdentity() ?: return@runCatching
                                            val publicId = identity.publicId.trim().lowercase()
                                            if (publicId.isBlank()) return@runCatching
                                            val deviceIdHex = vault.loadDeviceIdHex()?.trim()?.lowercase().orEmpty()
                                            val ttlSecs = months.toLong() * 30L * 86400L
                                            val nonce = AuthRemoteApi.fetchChallenge(context, publicId, "set_inactivity_ttl").getOrNull() ?: return@runCatching
                                            val isMaster = vault.loadSeedPhrase() != null
                                            val actorTag = if (isMaster || deviceIdHex.isBlank()) "master" else deviceIdHex
                                            val payload = com.anongram.app.features.auth.data.crypto.KeyGenerator.buildAuthSigningMessage(
                                                action = "set_inactivity_ttl",
                                                publicId = publicId,
                                                nonce = nonce,
                                                extra = "$actorTag:$ttlSecs"
                                            )
                                            var edHex = ""
                                            var mlB64 = ""
                                            if (isMaster) {
                                                val phrase = vault.loadSeedPhrase() ?: return@runCatching
                                                val hybrid = com.anongram.app.features.auth.data.crypto.KeyGenerator.signHybridWithSeedPhrase(phrase, payload)
                                                edHex = hybrid.ed25519Hex
                                                mlB64 = hybrid.mldsaBase64
                                            } else {
                                                val seedHex = vault.loadDeviceSeedHex() ?: return@runCatching
                                                val bytes = com.anongram.app.features.auth.data.crypto.KeyGenerator.hexToBytes(seedHex)
                                                edHex = com.anongram.app.features.auth.data.crypto.KeyGenerator.bytesToHex(
                                                    com.anongram.app.features.auth.data.crypto.KeyGenerator.signEd25519(bytes, payload)
                                                )
                                            }
                                            AuthRemoteApi.setInactivityTtl(
                                                context = context,
                                                publicId = publicId,
                                                deviceIdHex = deviceIdHex,
                                                inactivityTtlSecs = ttlSecs,
                                                nonce = nonce,
                                                ed25519Hex = edHex,
                                                mldsaBase64 = mlB64
                                            )
                                        }
                                    }
                                }
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = policy.inactivityMonths == months,
                                onClick = {
                                    PrivacyPolicyStore.updateInactivityMonths(context, months)
                                    com.anongram.app.features.transfer.MultiDeviceChatSyncManager.publishPrivacySync(context)
                                    showInactivityDialog = false
                                },
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = scheme.accent,
                                    unselectedColor = scheme.textSecondary
                                )
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = strings.monthsFormat(months),
                                color = scheme.textPrimary,
                                fontSize = 15.sp
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showInactivityDialog = false }) {
                    Text(strings.done, color = scheme.accent)
                }
            }
        )
    }
}

@Composable
private fun PrivacyRuleDetailScreen(
    ruleKey: PrivacyRuleKey,
    strings: PrivacyStrings,
    onBack: () -> Unit,
    onSave: (
        audience: PrivacyAudience,
        alwaysAllow: Set<String>,
        alwaysDeny: Set<String>,
        hideReadTime: Boolean?,
        callsP2p: PrivacyAudience?
    ) -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val policy by PrivacyPolicyStore.state.collectAsState()
    val initialCfg = remember(ruleKey) { policy.ruleOf(ruleKey) }

    var selectedAudience by remember(ruleKey) { mutableStateOf(initialCfg.audience) }
    var alwaysAllow by remember(ruleKey) { mutableStateOf(initialCfg.alwaysAllow) }
    var alwaysDeny by remember(ruleKey) { mutableStateOf(initialCfg.alwaysDeny) }
    var hideReadTime by remember(ruleKey) { mutableStateOf(policy.hideReadTime) }
    var callsP2p by remember(ruleKey) { mutableStateOf(policy.callsP2pAudience) }

    var pickingMode by remember { mutableStateOf<String?>(null) } // "ALLOW" | "DENY" | null
    var showCallsP2pDialog by remember { mutableStateOf(false) }

    val title = when (ruleKey) {
        PrivacyRuleKey.LAST_SEEN -> strings.lastSeen
        PrivacyRuleKey.TYPING -> strings.typingStatus
        PrivacyRuleKey.PROFILE_PHOTOS -> strings.profilePhotos
        PrivacyRuleKey.CALLS -> strings.calls
        PrivacyRuleKey.VOICE_MESSAGES -> strings.voiceMessages
        PrivacyRuleKey.VIDEO_MESSAGES -> strings.videoMessages
        PrivacyRuleKey.BIRTHDAY -> strings.birthday
        PrivacyRuleKey.BIO -> strings.bio
        PrivacyRuleKey.INVITES -> strings.invites
    }

    val question = when (ruleKey) {
        PrivacyRuleKey.LAST_SEEN -> strings.questionLastSeen
        PrivacyRuleKey.TYPING -> strings.questionTyping
        PrivacyRuleKey.PROFILE_PHOTOS -> strings.questionProfilePhotos
        PrivacyRuleKey.CALLS -> strings.questionCalls
        PrivacyRuleKey.VOICE_MESSAGES -> strings.questionVoiceMessages
        PrivacyRuleKey.VIDEO_MESSAGES -> strings.questionVideoMessages
        PrivacyRuleKey.BIRTHDAY -> strings.questionBirthday
        PrivacyRuleKey.BIO -> strings.questionBio
        PrivacyRuleKey.INVITES -> strings.questionInvites
    }

    val description = when (ruleKey) {
        PrivacyRuleKey.LAST_SEEN -> strings.descLastSeen
        PrivacyRuleKey.TYPING -> strings.descTyping
        PrivacyRuleKey.PROFILE_PHOTOS -> strings.descProfilePhotos
        PrivacyRuleKey.CALLS -> strings.descCalls
        PrivacyRuleKey.VOICE_MESSAGES -> strings.descVoiceMessages
        PrivacyRuleKey.VIDEO_MESSAGES -> strings.descVideoMessages
        PrivacyRuleKey.BIRTHDAY -> strings.descBirthday
        PrivacyRuleKey.BIO -> strings.descBio
        PrivacyRuleKey.INVITES -> strings.descInvites
    }

    fun audienceText(aud: PrivacyAudience): String = when (aud) {
        PrivacyAudience.EVERYBODY -> strings.audienceEverybody
        PrivacyAudience.CONTACTS -> strings.audienceContacts
        PrivacyAudience.NOBODY -> strings.audienceNobody
    }

    val isVisibilityRule = ruleKey in setOf(
        PrivacyRuleKey.LAST_SEEN,
        PrivacyRuleKey.TYPING,
        PrivacyRuleKey.PROFILE_PHOTOS,
        PrivacyRuleKey.BIRTHDAY,
        PrivacyRuleKey.BIO
    )

    SettingsGlassScaffold(
        title = title,
        backContentDescription = strings.back,
        onBack = onBack,
        trailingAction = {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(22.dp))
                    .background(scheme.accent)
                    .clickable {
                        onSave(
                            selectedAudience,
                            alwaysAllow,
                            alwaysDeny,
                            if (ruleKey == PrivacyRuleKey.LAST_SEEN) hideReadTime else null,
                            if (ruleKey == PrivacyRuleKey.CALLS) callsP2p else null
                        )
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
    ) {
        // Выбор аудитории: Все / Контакты / Никто
        PrivacySectionCard(header = question) {
            PrivacyAudience.entries.forEachIndexed { idx, aud ->
                if (idx > 0) PrivacyDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { selectedAudience = aud }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = audienceText(aud),
                        color = scheme.textPrimary,
                        fontSize = 15.sp,
                        modifier = Modifier.weight(1f)
                    )
                    RadioButton(
                        selected = selectedAudience == aud,
                        onClick = { selectedAudience = aud },
                        colors = RadioButtonDefaults.colors(
                            selectedColor = scheme.accent,
                            unselectedColor = scheme.textSecondary
                        )
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = description,
            color = scheme.textSecondary,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            modifier = Modifier.padding(horizontal = 8.dp)
        )

        Spacer(modifier = Modifier.height(16.dp))

        // Исключения (локальные Zero-Knowledge)
        PrivacySectionCard(header = strings.addExceptions) {
            if (selectedAudience != PrivacyAudience.EVERYBODY) {
                val allowLabel = if (isVisibilityRule) strings.alwaysShow else strings.alwaysAllow
                PrivacyItemRow(
                    label = allowLabel,
                    value = if (alwaysAllow.isEmpty()) strings.addAction else strings.exceptionsCount(alwaysAllow.size),
                    onClick = { pickingMode = "ALLOW" }
                )
            }
            if (selectedAudience == PrivacyAudience.CONTACTS) {
                PrivacyDivider()
            }
            if (selectedAudience != PrivacyAudience.NOBODY) {
                val denyLabel = if (isVisibilityRule) strings.alwaysHide else strings.alwaysDeny
                PrivacyItemRow(
                    label = denyLabel,
                    value = if (alwaysDeny.isEmpty()) strings.addAction else strings.exceptionsCount(alwaysDeny.size),
                    onClick = { pickingMode = "DENY" }
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = strings.descExceptions,
            color = scheme.textSecondary,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            modifier = Modifier.padding(horizontal = 8.dp)
        )

        // Дополнительный блок: Скрывать время прочтения (для «Время захода»)
        if (ruleKey == PrivacyRuleKey.LAST_SEEN) {
            Spacer(modifier = Modifier.height(16.dp))
            PrivacySectionCard(header = null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { hideReadTime = !hideReadTime }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = strings.hideReadTimeTitle,
                        color = scheme.textPrimary,
                        fontSize = 15.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = hideReadTime,
                        onCheckedChange = { hideReadTime = it },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = scheme.onAccent,
                            checkedTrackColor = scheme.accent,
                            uncheckedThumbColor = scheme.textSecondary,
                            uncheckedTrackColor = scheme.surface
                        )
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = strings.hideReadTimeSubtitle,
                color = scheme.textSecondary,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                modifier = Modifier.padding(horizontal = 8.dp)
            )
        }

        // Дополнительный блок: Использовать Peer-to-Peer (для «Звонки»)
        if (ruleKey == PrivacyRuleKey.CALLS) {
            Spacer(modifier = Modifier.height(16.dp))
            PrivacySectionCard(header = strings.callsP2pSection) {
                PrivacyItemRow(
                    label = strings.usePeerToPeer,
                    value = audienceText(callsP2p),
                    onClick = { showCallsP2pDialog = true }
                )
            }
        }
    }

    if (showCallsP2pDialog) {
        AlertDialog(
            onDismissRequest = { showCallsP2pDialog = false },
            containerColor = scheme.surface,
            title = {
                Text(strings.usePeerToPeer, color = scheme.textPrimary, fontWeight = FontWeight.Bold)
            },
            text = {
                Column {
                    PrivacyAudience.entries.forEach { aud ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable {
                                    callsP2p = aud
                                    showCallsP2pDialog = false
                                }
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = callsP2p == aud,
                                onClick = {
                                    callsP2p = aud
                                    showCallsP2pDialog = false
                                },
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = scheme.accent,
                                    unselectedColor = scheme.textSecondary
                                )
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(audienceText(aud), color = scheme.textPrimary, fontSize = 15.sp)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showCallsP2pDialog = false }) {
                    Text(strings.done, color = scheme.accent)
                }
            }
        )
    }

    val activePickMode = pickingMode
    if (activePickMode != null) {
        val contacts by InMemoryContactRepository.contactsFlow.collectAsState()
        val currentSet = if (activePickMode == "ALLOW") alwaysAllow else alwaysDeny
        AlertDialog(
            onDismissRequest = { pickingMode = null },
            containerColor = scheme.surface,
            title = {
                Text(strings.pickContactsTitle, color = scheme.textPrimary, fontWeight = FontWeight.Bold)
            },
            text = {
                if (contacts.isEmpty()) {
                    Text(strings.noContactsHint, color = scheme.textSecondary, fontSize = 14.sp)
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        contacts.forEach { c ->
                            val pid = c.publicIdHex.ifBlank { c.id }.trim().lowercase()
                            val checked = pid in currentSet
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        if (activePickMode == "ALLOW") {
                                            alwaysAllow = if (checked) alwaysAllow - pid else alwaysAllow + pid
                                            alwaysDeny = alwaysDeny - pid
                                        } else {
                                            alwaysDeny = if (checked) alwaysDeny - pid else alwaysDeny + pid
                                            alwaysAllow = alwaysAllow - pid
                                        }
                                    }
                                    .padding(horizontal = 6.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = null,
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = scheme.accent,
                                        checkmarkColor = scheme.onAccent,
                                        uncheckedColor = scheme.textSecondary
                                    )
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = c.name,
                                    color = scheme.textPrimary,
                                    fontSize = 15.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { pickingMode = null }) {
                    Text(strings.done, color = scheme.accent)
                }
            }
        )
    }
}

@Composable
private fun PrivacySectionCard(
    header: String?,
    content: @Composable () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(scheme.card)
            .border(0.6.dp, scheme.islandBorder, shape)
    ) {
        if (!header.isNullOrBlank()) {
            Text(
                text = header,
                color = scheme.accent,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp)
            )
        }
        content()
    }
}

@Composable
private fun PrivacyItemRow(
    label: String,
    value: String,
    onClick: () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = scheme.textPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            color = scheme.accent,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun PrivacyDivider() {
    val scheme = LocalAnonGramScheme.current
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        thickness = 0.5.dp,
        color = scheme.divider
    )
}
