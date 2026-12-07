package com.anongram.app.features.qr.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.GppMaybe
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.theme.CrimsonKillSwitch
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.SwipeDismissBottomSheetContainer
import com.anongram.app.features.contacts.common.Contact
import com.anongram.app.features.contacts.data.InMemoryContactRepository
import com.anongram.app.features.qr.domain.MitmStatus
import com.anongram.app.features.qr.domain.VerifiedContactProfile
import com.anongram.app.features.qr.i18n.QrCenterI18n

/**
 * Непрозрачная шторка контакта, открываемая после сканирования QR-кода / выбора из поиска:
 * - Шапка с аватаром, именем, `@handle` и статусом локальной анти-MITM сверки ключа;
 * - Блок Bio / Инфо и Public ID;
 * - Кнопка «Добавить в контакты»;
 * - Внизу панель действий: «Написать» + кнопка QR.
 */
@Composable
fun QrContactPreviewSheet(
    profile: VerifiedContactProfile,
    initiallyInContacts: Boolean = false,
    onAddToContacts: (Contact) -> Unit,
    onWriteMessage: (VerifiedContactProfile) -> Unit,
    onShowQrCode: (VerifiedContactProfile) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val strings = QrCenterI18n.current
    val lang by LanguageSettingsStore.language.collectAsState()
    val isRu = lang == AppLanguage.RU
    val existingContact = remember(profile.publicIdHex, profile.fingerprintHex) {
        InMemoryContactRepository.findByKeyOrId(profile.publicIdHex)
            ?: InMemoryContactRepository.findByKeyOrId(profile.fingerprintHex)
    }
    var added by remember(profile.publicIdHex, existingContact) {
        mutableStateOf(initiallyInContacts || existingContact != null)
    }
    var noteText by remember(profile.publicIdHex, existingContact) {
        mutableStateOf(
            com.anongram.app.features.contacts.data.ContactNotesStore.resolveNote(
                primaryId = profile.publicIdHex,
                fallbackId = profile.fingerprintHex,
                savedContactNote = existingContact?.note ?: profile.note
            )
        )
    }
    val effectiveAvatarResId = existingContact?.avatarResId ?: profile.avatarResId

    val monogram = remember(profile.displayName) {
        profile.displayName
            .split(" ")
            .filter { it.isNotBlank() }
            .take(2)
            .joinToString("") { it.first().uppercase() }
            .ifBlank { "A" }
    }

    SwipeDismissBottomSheetContainer(
        onDismiss = onDismiss,
        maxHeight = 560.dp,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Компактная шапка: аватарка строго по центру сверху + имя + опциональный @handle
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val effectiveAvatarUri = existingContact?.avatarUri ?: profile.avatarUri
                val gradientColors = remember(profile.publicIdHex, profile.displayName) {
                    val palette = listOf(
                        listOf(Color(0xFF7C3AED), Color(0xFFEC4899)),
                        listOf(Color(0xFF06B6D4), Color(0xFF3B82F6)),
                        listOf(Color(0xFF10B981), Color(0xFF14B8A6)),
                        listOf(Color(0xFFF59E0B), Color(0xFFEF4444))
                    )
                    val hash = (profile.publicIdHex.ifBlank { profile.displayName }).hashCode()
                    palette[((hash % palette.size) + palette.size) % palette.size]
                }
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(Brush.linearGradient(gradientColors))
                        .border(2.dp, scheme.accent, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    when {
                        !effectiveAvatarUri.isNullOrBlank() -> {
                            val parsedAvatar = com.anongram.app.features.profile.avatar.ProfileAvatarStore
                                .parseContactAvatarSpec(effectiveAvatarUri)
                            com.anongram.app.features.profile.avatar.ProfileAvatarView(
                                avatar = parsedAvatar,
                                displayName = profile.displayName,
                                monogramFontSize = 24.sp,
                                emojiFontSize = 30.sp,
                                playVideo = false,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        effectiveAvatarResId != null -> {
                            Image(
                                painter = painterResource(id = effectiveAvatarResId),
                                contentDescription = profile.displayName,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        else -> {
                            Text(
                                text = monogram,
                                color = Color.White,
                                fontSize = 24.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
                Text(
                    text = profile.displayName,
                    color = scheme.textPrimary,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!profile.handle.isNullOrBlank()) {
                    Text(
                        text = profile.handle,
                        color = scheme.accent,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            // Статус защиты от MITM-атаки сразу под аватаркой, именем и @username
            val mitmColor = when (profile.mitmStatus) {
                MitmStatus.VERIFIED, MitmStatus.VERIFIED_OFFLINE -> scheme.accent
                MitmStatus.MISMATCH -> CrimsonKillSwitch
                MitmStatus.UNVERIFIED_OFFLINE -> scheme.textSecondary
            }
            val mitmText = when (profile.mitmStatus) {
                MitmStatus.VERIFIED -> strings.mitmVerifiedBadge
                MitmStatus.VERIFIED_OFFLINE -> strings.mitmVerifiedOfflineBadge
                MitmStatus.MISMATCH -> strings.mitmMismatchWarning
                MitmStatus.UNVERIFIED_OFFLINE -> strings.mitmOfflineUnverified
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(mitmColor.copy(alpha = 0.12f))
                    .border(1.dp, mitmColor.copy(alpha = 0.42f), RoundedCornerShape(20.dp))
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = if (profile.mitmStatus == MitmStatus.MISMATCH) Icons.Rounded.GppMaybe else Icons.Rounded.VerifiedUser,
                    contentDescription = null,
                    tint = mitmColor,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = mitmText,
                    color = mitmColor,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            // Карточка Bio + Public ID / Fingerprint
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(scheme.card)
                    .border(1.dp, scheme.cardBorder, RoundedCornerShape(18.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column {
                    Text(strings.bioLabel, color = scheme.textMuted, fontSize = 11.sp)
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = profile.bio?.takeIf { it.isNotBlank() } ?: strings.noBioPlaceholder,
                        color = scheme.textPrimary,
                        fontSize = 13.sp,
                        lineHeight = 17.sp
                    )
                }
                if (!profile.birthday.isNullOrBlank()) {
                    Column {
                        Text(strings.birthdayLabel, color = scheme.textMuted, fontSize = 11.sp)
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = profile.birthday,
                            color = scheme.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
                if (profile.publicIdHex.isNotBlank()) {
                    Column {
                        Text(strings.publicIdLabel, color = scheme.textMuted, fontSize = 11.sp)
                        Text(
                            text = profile.publicIdHex,
                            color = scheme.textSecondary,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Column {
                    Text(strings.fingerprintLabel, color = scheme.textMuted, fontSize = 11.sp)
                    Text(
                        text = profile.fingerprintHex.ifBlank { "—" },
                        color = scheme.accent,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            // Приватная заметка о контакте (локально, до 99 символов)
            val maxNoteLen = com.anongram.app.features.contacts.data.ContactNotesStore.MAX_NOTE_LENGTH
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(scheme.card)
                    .border(1.dp, scheme.cardBorder, RoundedCornerShape(18.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isRu) "Заметка (видите только вы)" else "Private note",
                        color = scheme.textMuted,
                        fontSize = 11.sp
                    )
                    Text(
                        text = "${noteText.length} / $maxNoteLen",
                        color = if (noteText.length >= maxNoteLen) scheme.accent else scheme.textMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Box(modifier = Modifier.fillMaxWidth()) {
                    if (noteText.isEmpty()) {
                        Text(
                            text = if (isRu) "Добавить заметку о контакте..." else "Add a note about this contact...",
                            color = scheme.textMuted,
                            fontSize = 13.5.sp
                        )
                    }
                    BasicTextField(
                        value = noteText,
                        onValueChange = { noteText = it.take(maxNoteLen) },
                        textStyle = TextStyle(color = scheme.textPrimary, fontSize = 13.5.sp),
                        cursorBrush = SolidColor(scheme.accent),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // Кнопка Добавить / Обновить контакт (опциональна — можно писать без добавления!)
            OutlinedButton(
                onClick = {
                    val savedNote = com.anongram.app.features.contacts.data.ContactNotesStore.saveNote(
                        context = context,
                        primaryId = profile.publicIdHex,
                        fallbackId = profile.fingerprintHex,
                        rawNote = noteText
                    )
                    val contact = profile.toContact(overrideNote = savedNote).copy(
                        avatarResId = effectiveAvatarResId
                    )
                    InMemoryContactRepository.upsertSavedContact(contact)
                    onAddToContacts(contact)
                    added = true
                },
                shape = RoundedCornerShape(22.dp),
                border = BorderStroke(1.dp, if (added) scheme.accent else scheme.islandBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
            ) {
                Icon(
                    imageVector = if (added) Icons.Rounded.CheckCircle else Icons.Outlined.PersonAdd,
                    contentDescription = null,
                    tint = scheme.accent,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (added) strings.inContactsBadge else strings.addToContactsButton,
                    color = scheme.textPrimary,
                    fontWeight = FontWeight.SemiBold
                )
            }

            // Нижняя строка действий: прямой переход в чат («Написать») БЕЗ обязательного добавления + кнопка QR
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = { onWriteMessage(profile) },
                    shape = RoundedCornerShape(24.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = scheme.accent,
                        contentColor = scheme.onAccent
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ChatBubbleOutline,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(strings.writeMessageButton, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }

                Surface(
                    shape = CircleShape,
                    color = scheme.card,
                    border = BorderStroke(1.dp, scheme.islandBorder),
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable { onShowQrCode(profile) }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.QrCode2,
                            contentDescription = strings.myQrButton,
                            tint = scheme.textPrimary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        }
    }
}
