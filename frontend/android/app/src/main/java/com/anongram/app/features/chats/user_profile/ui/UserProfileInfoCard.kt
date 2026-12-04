package com.anongram.app.features.chats.user_profile.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.chats.user_profile.i18n.UserProfileStrings

@Composable
internal fun UserProfileInfoCard(
    anonIdOrFingerprint: String,
    username: String?,
    bio: String?,
    contactNote: String? = null,
    canEditNote: Boolean = false,
    birthday: String?,
    securityLabel: String,
    strings: UserProfileStrings,
    onOpenQr: () -> Unit,
    onOpenEncryption: (() -> Unit)? = null,
    onEditNote: (() -> Unit)? = null,
    onShowBanner: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val context = LocalContext.current
    val shape = RoundedCornerShape(20.dp)

    fun copyText(value: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("AnonGram", value))
        if (onShowBanner != null) {
            onShowBanner(strings.copiedToast)
        } else {
            Toast.makeText(context, strings.copiedToast, Toast.LENGTH_SHORT).show()
        }
    }

    val cleanNote = contactNote?.trim()?.takeIf { it.isNotBlank() }

    data class InfoRow(
        val value: String,
        val label: String,
        val hasQr: Boolean = false,
        val isNote: Boolean = false,
        val isPlaceholder: Boolean = false
    )

    val rows = buildList {
        if (anonIdOrFingerprint.isNotBlank()) {
            add(InfoRow(anonIdOrFingerprint, strings.labelAnonId))
        }
        if (!bio.isNullOrBlank()) {
            add(InfoRow(bio, strings.labelBio))
        }
        if (cleanNote != null) {
            add(InfoRow(cleanNote, strings.labelContactNote, isNote = true))
        } else if (canEditNote && onEditNote != null) {
            add(InfoRow(strings.addContactNotePlaceholder, strings.labelContactNote, isNote = true, isPlaceholder = true))
        }
        if (!username.isNullOrBlank()) {
            val formatted = if (username.startsWith("@")) username else "@$username"
            add(InfoRow(formatted, strings.labelUsername, hasQr = true))
        }
        if (!birthday.isNullOrBlank()) {
            add(InfoRow(birthday, strings.labelBirthday))
        }
        if (securityLabel.isNotBlank()) {
            add(InfoRow(securityLabel, strings.labelEncryption))
        }
    }

    if (rows.isEmpty()) return

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .clip(shape)
            .background(scheme.card)
            .border(0.6.dp, scheme.islandBorder, shape)
    ) {
        rows.forEachIndexed { idx, row ->
            val isEncryptionRow = row.label == strings.labelEncryption && onOpenEncryption != null
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        when {
                            row.isNote && onEditNote != null -> onEditNote()
                            isEncryptionRow -> onOpenEncryption?.invoke()
                            else -> copyText(row.value)
                        }
                    }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = row.value,
                        color = if (row.isPlaceholder) scheme.textMuted else scheme.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = if (row.isPlaceholder) FontWeight.Normal else FontWeight.Medium,
                        maxLines = if (row.isNote) 3 else 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = row.label,
                        color = scheme.textSecondary,
                        fontSize = 12.sp
                    )
                }
                if (row.hasQr) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(onClick = onOpenQr),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.QrCode2,
                            contentDescription = "QR",
                            tint = scheme.textPrimary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                } else if (row.isNote && onEditNote != null) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(onClick = onEditNote),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Edit,
                            contentDescription = strings.editContactNoteTitle,
                            tint = scheme.accent,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun AddToContactsCard(
    strings: UserProfileStrings,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .clip(shape)
            .background(scheme.card)
            .border(0.6.dp, scheme.islandBorder, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Outlined.PersonAdd,
            contentDescription = strings.addToContacts,
            tint = scheme.textSecondary,
            modifier = Modifier.size(21.dp)
        )
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = strings.addToContacts,
            color = scheme.textPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium
        )
    }
}
