package com.anongram.app.features.chats.group.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.features.chats.group.data.DbGroupRepository
import com.anongram.app.features.chats.group.data.GroupRemoteApi
import com.anongram.app.features.chats.group.crypto.GroupRosterTrust
import com.anongram.app.features.chats.group.domain.GroupDetailsUi
import com.anongram.app.features.chats.group.i18n.GroupI18n
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun GroupEncryptionScreen(group: GroupDetailsUi, viewerIsOwner: Boolean, onBack: () -> Unit) {
    val strings = GroupI18n.current
    val scheme = LocalAnonGramScheme.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current.applicationContext
    val canUsePairwise = group.members.size <= 20
    var mode by remember(group.groupId, group.encryptionMode) { mutableStateOf(group.encryptionMode) }
    var devices by remember(group.groupId, group.deliveryDevices) {
        mutableStateOf(group.deliveryDevices.takeUnless { it == "LEGACY" } ?: "ALL")
    }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var review by remember(group.groupId, group.epoch, devices) { mutableStateOf<GroupRosterTrust.Review?>(null) }
    var code by remember(group.groupId) { mutableStateOf("") }
    var codeAccepted by remember(group.groupId, group.epoch) { mutableStateOf(false) }
    val roster = GroupRosterTrust.current(group)

    AnonGramScreenSurface {
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, enabled = !saving) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = strings.back, tint = scheme.textPrimary)
                }
                Text(if (viewerIsOwner) strings.encryptionSettings else strings.rosterVerification,
                    color = scheme.textPrimary, fontWeight = FontWeight.Bold, fontSize = 19.sp)
            }
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(if (roster != null || codeAccepted) strings.rosterVerified else strings.rosterReadOnly, color = scheme.textPrimary)
                if (viewerIsOwner && roster != null) {
                    Text(strings.rosterCode, color = scheme.textSecondary)
                    SelectionContainer { Text(roster.digest, color = scheme.textPrimary) }
                }
                if (!viewerIsOwner && roster == null && !codeAccepted) {
                    OutlinedTextField(
                        value = code, onValueChange = { code = it.take(64) }, singleLine = true,
                        label = { Text(strings.rosterCode) }, modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = scheme.textPrimary, unfocusedTextColor = scheme.textPrimary,
                            focusedBorderColor = scheme.accent, unfocusedBorderColor = scheme.islandBorder
                        )
                    )
                    Button(enabled = !saving && code.trim().length == 64, shape = RoundedCornerShape(24.dp),
                        onClick = {
                            codeAccepted = GroupRosterTrust.accept(group, code)
                            if (codeAccepted) onBack() else error = strings.rosterVerificationFailed
                        }
                    ) { Text(strings.rosterConfirm) }
                }
                if (viewerIsOwner && roster == null) {
                    val candidate = review
                    if (candidate != null) {
                        val members = candidate.body.getJSONArray("members")
                        SelectionContainer {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                for (index in 0 until members.length()) {
                                    val member = members.getJSONObject(index)
                                    val id = member.getString("publicId")
                                    Text(group.members.firstOrNull { it.id == id }?.name ?: id, color = scheme.textPrimary)
                                    Text(id, color = scheme.textSecondary)
                                    val records = member.getJSONArray("devices")
                                    for (deviceIndex in 0 until records.length()) {
                                        val record = records.getJSONObject(deviceIndex)
                                        Text(record.getString("deviceId"), color = scheme.textPrimary)
                                        Text(record.getString("key"), color = scheme.textSecondary)
                                    }
                                }
                            }
                        }
                    }
                    Button(
                        enabled = !saving, shape = RoundedCornerShape(24.dp),
                        onClick = {
                            error = null
                            saving = true
                            scope.launch {
                                try {
                                    if (candidate == null) {
                                        review = withContext(Dispatchers.IO) {
                                            GroupRosterTrust.prepare(context, group, group.deliveryDevices.takeUnless { it == "LEGACY" } ?: devices)
                                        }
                                        if (review == null) error = strings.rosterVerificationFailed
                                    } else {
                                        val confirmed = withContext(Dispatchers.IO) {
                                            val proof = GroupRosterTrust.sign(context, candidate) ?: return@withContext false
                                            val signed = GroupRemoteApi.confirmRoster(context, group.groupId, proof).getOrThrow()
                                            if (!GroupRosterTrust.accept(signed, candidate.digest)) return@withContext false
                                            DbGroupRepository.upsertFromServerSnapshot(signed)
                                            true
                                        }
                                        if (confirmed) review = null else error = strings.rosterVerificationFailed
                                    }
                                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    error = strings.rosterVerificationFailed
                                } finally {
                                    saving = false
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = scheme.accent, contentColor = scheme.onAccent)
                    ) { Text(if (candidate == null) strings.rosterReview else strings.rosterConfirm) }
                }
                error?.let { Text(it, color = scheme.textSecondary) }
                if (viewerIsOwner) {
                Column(Modifier.selectableGroup()) {
                    EncryptionOption(strings.pairwiseMode, mode == "PAIRWISE", canUsePairwise && !saving) { mode = "PAIRWISE" }
                    EncryptionOption(strings.senderKeysMode, mode == "SENDER_KEYS", !saving) { mode = "SENDER_KEYS" }
                }
                Text(strings.pairwiseMemberLimit, color = scheme.textSecondary)
                Text(strings.groupDeliveryDevices, color = scheme.textPrimary, fontWeight = FontWeight.SemiBold)
                Column(Modifier.selectableGroup()) {
                    EncryptionOption(strings.groupMasterOnly, devices == "MASTER_ONLY", !saving) { devices = "MASTER_ONLY" }
                    EncryptionOption(strings.groupAllDevices, devices == "ALL", !saving) { devices = "ALL" }
                }
                Button(
                    enabled = !saving && (mode != "PAIRWISE" || canUsePairwise) &&
                        (mode != group.encryptionMode || devices != group.deliveryDevices),
                    onClick = {
                        saving = true
                        error = null
                        scope.launch {
                            try {
                                DbGroupRepository.updateGroupEncryption(group.groupId, mode, devices)
                                    .onSuccess { onBack() }
                                    .onFailure { failure ->
                                        error = if (failure.message.orEmpty().contains("group_pairwise_limit")) {
                                            strings.pairwiseMemberLimit
                                        } else strings.groupEncryptionSaveFailed
                                    }
                            } finally {
                                saving = false
                            }
                        }
                    },
                    shape = RoundedCornerShape(24.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = scheme.accent, contentColor = scheme.onAccent)
                ) { Text(strings.save) }
                }
            }
        }
    }
}

@Composable
private fun EncryptionOption(title: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val scheme = LocalAnonGramScheme.current
    Row(
        Modifier.fillMaxWidth().selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected, onClick = null, enabled = enabled,
            colors = RadioButtonDefaults.colors(selectedColor = scheme.accent, unselectedColor = scheme.textSecondary))
        Text(title, color = if (enabled) scheme.textPrimary else scheme.textMuted)
    }
}
