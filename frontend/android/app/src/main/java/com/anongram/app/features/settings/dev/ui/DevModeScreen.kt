package com.anongram.app.features.settings.dev.ui

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Preview
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.KeystoreDbKeyProvider
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.devai.DevAiChatEngine
import com.anongram.app.features.devai.DevAiClient
import com.anongram.app.features.settings.common.ui.SettingsGlassScaffold
import com.anongram.app.features.settings.dev.data.DevModeStore
import com.anongram.app.features.settings.dev.i18n.DevModeI18n
import com.anongram.app.features.settings.security.data.PasscodeStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Экран временного режима разработчика (`features/settings/dev/`).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DevModeScreen(
    onBack: () -> Unit,
    onPreviewSeedExport: () -> Unit,
    onPreviewOrbCeremony: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = DevModeI18n.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        DevModeStore.ensureInitialized(context)
    }

    val devState by DevModeStore.state.collectAsState()
    var customUrl by remember(devState.customEndpointUrl) { mutableStateOf(devState.customEndpointUrl) }
    var customKey by remember(devState.customApiKey) { mutableStateOf(devState.customApiKey) }
    var selectedBotTab by remember { mutableStateOf("alice") }
    var isRefreshingModels by remember { mutableStateOf(false) }
    var isRunningTool by remember { mutableStateOf(false) }

    SettingsGlassScaffold(
        title = strings.screenTitle,
        onBack = onBack,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 1. Включение Dev Mode
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(scheme.card)
                    .border(1.dp, scheme.cardBorder, RoundedCornerShape(22.dp))
                    .padding(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Terminal,
                        contentDescription = null,
                        tint = scheme.accent,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = strings.toggleTitle,
                            color = scheme.textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Switch(
                        checked = devState.enabled,
                        onCheckedChange = { enabled ->
                            DevModeStore.setEnabled(context, enabled)
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = scheme.onAccent,
                            checkedTrackColor = scheme.accent,
                            uncheckedThumbColor = scheme.textSecondary,
                            uncheckedTrackColor = scheme.surface
                        )
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = strings.toggleDesc,
                    color = scheme.textSecondary,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp
                )
            }

            // 1.5. Временные инструменты разработки (Сеть/Сервер + Код-пароль)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(scheme.card)
                    .border(1.dp, scheme.cardBorder, RoundedCornerShape(22.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Wifi,
                        contentDescription = null,
                        tint = scheme.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = strings.devNetworkTitle,
                        color = scheme.accent,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                DevFeatureToggleRow(
                    title = strings.devNetworkToggleTitle,
                    subtitle = strings.devNetworkToggleDesc,
                    checked = devState.networkEnabled,
                    onCheckedChange = { enabled ->
                        DevModeStore.setNetworkEnabled(context, enabled)
                    }
                )

                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val appCtx = context.applicationContext
                            PasscodeStore.clearPasscode(appCtx)
                            PasscodeStore.setQrPinCheckEnabled(appCtx, false)
                            KeystoreDbKeyProvider.clearBioDbKey(appCtx)
                            appCtx.getSharedPreferences("anongram_security_settings", Context.MODE_PRIVATE)
                                .edit()
                                .putBoolean("key_biometrics_enabled", false)
                                .apply()
                            withContext(Dispatchers.IO) {
                                runCatching {
                                    val ksKey = KeystoreDbKeyProvider.getOrCreateKeyBytes(appCtx)
                                    try {
                                        AnonGramEncryptedDb.rekey(appCtx, ksKey)
                                    } finally {
                                        ksKey.fill(0)
                                    }
                                }
                            }
                            DevModeStore.setPasscodeRemovedInDev(appCtx, true)
                            Toast.makeText(context, strings.devPasscodeRemovedToast, Toast.LENGTH_SHORT).show()
                        }
                    },
                    shape = RoundedCornerShape(22.dp),
                    border = BorderStroke(1.dp, scheme.accent.copy(alpha = 0.6f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LockOpen,
                        contentDescription = null,
                        tint = scheme.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(strings.devRemovePasscodeButton, color = scheme.accent, fontWeight = FontWeight.SemiBold)
                }

                if (devState.passcodeRemovedInDev) {
                    TextButton(
                        onClick = { DevModeStore.setPasscodeRemovedInDev(context, false) },
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Text(strings.devRestorePasscodePromptButton, color = scheme.textSecondary, fontSize = 12.sp)
                    }
                }
            }

            // 2. Выбор AI-модели и маршрута
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(scheme.card)
                    .border(1.dp, scheme.cardBorder, RoundedCornerShape(22.dp))
                    .padding(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = scheme.accent,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = strings.aiModelsTitle,
                            color = scheme.accent,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    TextButton(
                        onClick = {
                            if (!isRefreshingModels) {
                                isRefreshingModels = true
                                scope.launch {
                                    DevAiClient.fetchModels(context)
                                    isRefreshingModels = false
                                }
                            }
                        }
                    ) {
                        if (isRefreshingModels) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = scheme.accent)
                        } else {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, tint = scheme.accent, modifier = Modifier.size(15.dp))
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(strings.aiRefreshModels, color = scheme.accent, fontSize = 12.sp)
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Переключатель бота: Алиса / Боб / Группа
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(
                        "alice" to strings.botAliceLabel,
                        "bob" to strings.botBobLabel,
                        "group" to strings.botGroupLabel
                    ).forEach { (key, label) ->
                        val isTabSelected = selectedBotTab == key
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = if (isTabSelected) scheme.accent.copy(alpha = 0.16f) else scheme.surface,
                            border = BorderStroke(1.dp, if (isTabSelected) scheme.accent else scheme.islandBorder),
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(20.dp))
                                .clickable { selectedBotTab = key }
                        ) {
                            Text(
                                text = label,
                                color = if (isTabSelected) scheme.accent else scheme.textSecondary,
                                fontSize = 12.5.sp,
                                fontWeight = if (isTabSelected) FontWeight.SemiBold else FontWeight.Medium,
                                modifier = Modifier.padding(vertical = 8.dp, horizontal = 10.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                val activeBotModel = when (selectedBotTab) {
                    "bob" -> devState.bobModel
                    "group" -> devState.groupModel
                    else -> devState.aliceModel
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    devState.availableModels.forEach { modelId ->
                        val selected = activeBotModel == modelId
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = if (selected) scheme.accent else scheme.surface,
                            border = BorderStroke(1.dp, if (selected) scheme.accent else scheme.islandBorder),
                            modifier = Modifier
                                .clip(RoundedCornerShape(20.dp))
                                .clickable { DevModeStore.setBotModel(context, selectedBotTab, modelId) }
                        ) {
                            Text(
                                text = modelId,
                                color = if (selected) scheme.onAccent else scheme.textPrimary,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Переключатели поведения ботов: SSE, случайные медиа, мульти-голос
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    DevFeatureToggleRow(
                        title = strings.streamingToggleTitle,
                        subtitle = strings.streamingToggleDesc,
                        checked = devState.streamingEnabled,
                        onCheckedChange = { DevModeStore.setStreamingEnabled(context, it) }
                    )
                    DevFeatureToggleRow(
                        title = strings.randomMediaToggleTitle,
                        subtitle = strings.randomMediaToggleDesc,
                        checked = devState.randomMediaEnabled,
                        onCheckedChange = { DevModeStore.setRandomMediaEnabled(context, it) }
                    )
                    DevFeatureToggleRow(
                        title = strings.multiVoiceTtsTitle,
                        subtitle = strings.multiVoiceTtsDesc,
                        checked = devState.multiVoiceTtsEnabled,
                        onCheckedChange = { DevModeStore.setMultiVoiceTtsEnabled(context, it) }
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                OutlinedTextField(
                    value = customUrl,
                    onValueChange = { customUrl = it },
                    label = { Text(strings.customEndpointLabel, fontSize = 12.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(20.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = scheme.accent,
                        unfocusedBorderColor = scheme.islandBorder,
                        focusedTextColor = scheme.textPrimary,
                        unfocusedTextColor = scheme.textPrimary
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = customKey,
                    onValueChange = { customKey = it },
                    label = { Text(strings.customApiKeyLabel, fontSize = 12.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(20.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = scheme.accent,
                        unfocusedBorderColor = scheme.islandBorder,
                        focusedTextColor = scheme.textPrimary,
                        unfocusedTextColor = scheme.textPrimary
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(10.dp))

                Button(
                    onClick = {
                        DevModeStore.setCustomEndpoint(context, customUrl, customKey)
                        Toast.makeText(context, strings.savedToast, Toast.LENGTH_SHORT).show()
                    },
                    shape = RoundedCornerShape(22.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = scheme.accent,
                        contentColor = scheme.onAccent
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(strings.saveEndpointButton, fontWeight = FontWeight.SemiBold)
                }
            }

            // 2.5 Инструменты AI-ботов и наполнение базы медиа для тестов переноса
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(scheme.card)
                    .border(1.dp, scheme.cardBorder, RoundedCornerShape(22.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = scheme.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = strings.aiActionsTitle,
                        color = scheme.accent,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                OutlinedButton(
                    enabled = !isRunningTool,
                    onClick = {
                        isRunningTool = true
                        scope.launch {
                            DevAiChatEngine.seedTransferStressPack(context)
                            isRunningTool = false
                            Toast.makeText(context, strings.seedPackDoneToast, Toast.LENGTH_SHORT).show()
                        }
                    },
                    shape = RoundedCornerShape(22.dp),
                    border = BorderStroke(1.dp, scheme.islandBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(strings.seedPackButton, color = scheme.textPrimary)
                }

                OutlinedButton(
                    enabled = !isRunningTool,
                    onClick = {
                        isRunningTool = true
                        scope.launch {
                            DevAiChatEngine.runAliceBobGroupDialog(context)
                            isRunningTool = false
                            Toast.makeText(context, strings.aliceBobDialogDoneToast, Toast.LENGTH_SHORT).show()
                        }
                    },
                    shape = RoundedCornerShape(22.dp),
                    border = BorderStroke(1.dp, scheme.islandBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(strings.aliceBobDialogButton, color = scheme.textPrimary)
                }
            }

            // 3. Панель предпросмотра UI регистрации
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(scheme.card)
                    .border(1.dp, scheme.cardBorder, RoundedCornerShape(22.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Preview,
                        contentDescription = null,
                        tint = scheme.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = strings.previewsTitle,
                        color = scheme.accent,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                OutlinedButton(
                    onClick = onPreviewSeedExport,
                    shape = RoundedCornerShape(22.dp),
                    border = BorderStroke(1.dp, scheme.islandBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(strings.previewSeedButton, color = scheme.textPrimary)
                }

                OutlinedButton(
                    onClick = onPreviewOrbCeremony,
                    shape = RoundedCornerShape(22.dp),
                    border = BorderStroke(1.dp, scheme.islandBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(strings.previewOrbButton, color = scheme.textPrimary)
                }
            }

            // 4. Подсказка по медиа-командам
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(scheme.islandBg)
                    .border(1.dp, scheme.islandBorder, RoundedCornerShape(20.dp))
                    .padding(14.dp)
            ) {
                Column {
                    Text(
                        text = strings.testCommandsTitle,
                        color = scheme.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = strings.testCommandsDesc,
                        color = scheme.textSecondary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun DevFeatureToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(scheme.surface)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = scheme.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = subtitle,
                color = scheme.textSecondary,
                fontSize = 11.5.sp,
                lineHeight = 15.sp
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = scheme.onAccent,
                checkedTrackColor = scheme.accent,
                uncheckedThumbColor = scheme.textSecondary,
                uncheckedTrackColor = scheme.card
            )
        )
    }
}
