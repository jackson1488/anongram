package com.anongram.app.features.contacts.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.theme.NeonEmerald
import com.anongram.app.features.contacts.common.Contact

/** Строка контакта: реальный аватар/монограмма, имя, отпечаток, заметка и SAS-бейдж. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ContactListItem(
    contact: Contact,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    isSelected: Boolean = false,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val deletedIds by com.anongram.app.features.chats.direct.DeletedAccountsStore.deletedIds.collectAsState()
    val appLang by com.anongram.app.core.i18n.LanguageSettingsStore.language.collectAsState()
    val isRu = appLang == com.anongram.app.core.i18n.AppLanguage.RU
    val isPeerDeleted = com.anongram.app.features.chats.direct.DeletedAccountsStore.normalize(contact.publicIdHex) in deletedIds ||
        com.anongram.app.features.chats.direct.DeletedAccountsStore.normalize(contact.fingerprint) in deletedIds ||
        com.anongram.app.features.chats.direct.DeletedAccountsStore.normalize(contact.id) in deletedIds

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(if (isSelected) scheme.accent.copy(alpha = 0.14f) else scheme.card)
            .border(
                width = if (isSelected) 1.4.dp else 1.dp,
                color = if (isSelected) scheme.accent else scheme.cardBorder,
                shape = RoundedCornerShape(20.dp)
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isPeerDeleted) {
            com.anongram.app.features.chats.direct.DeletedAccountGhostAvatar(
                modifier = Modifier.size(46.dp)
            )
        } else {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(scheme.accent.copy(alpha = 0.16f))
                    .border(1.dp, scheme.accent.copy(alpha = 0.75f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                if (!contact.avatarUri.isNullOrBlank()) {
                    val parsedAvatar = com.anongram.app.features.profile.avatar.ProfileAvatarStore
                        .parseContactAvatarSpec(contact.avatarUri)
                    com.anongram.app.features.profile.avatar.ProfileAvatarView(
                        avatar = parsedAvatar,
                        displayName = contact.name,
                        monogramFontSize = 15.sp,
                        emojiFontSize = 20.sp,
                        playVideo = false,
                        modifier = Modifier.fillMaxSize()
                    )
                } else if (contact.avatarResId != null) {
                    Image(
                        painter = painterResource(id = contact.avatarResId),
                        contentDescription = contact.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Text(
                        text = contact.monogram,
                        fontWeight = FontWeight.Bold,
                        color = scheme.textPrimary,
                        fontSize = 15.sp
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(14.dp))

        val displayName = if (isPeerDeleted) com.anongram.app.features.chats.direct.DeletedAccountI18n.deletedAccountLabel else contact.name
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = displayName,
                    fontWeight = FontWeight.Bold,
                    color = if (isPeerDeleted) scheme.textSecondary else scheme.textPrimary,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!isPeerDeleted && contact.isSasVerified) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        imageVector = Icons.Outlined.Verified,
                        contentDescription = "SAS-верифицирован",
                        tint = if (scheme.isDark) NeonEmerald else Color(0xFF059669),
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
            if (!isPeerDeleted && contact.note.isNotBlank()) {
                Spacer(modifier = Modifier.size(2.dp))
                Text(
                    text = contact.note,
                    color = scheme.accent,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.size(3.dp))
            val subtitleText = if (isPeerDeleted) {
                listOf(
                    if (isRu) "был(а) давно" else "last seen a long time ago",
                    contact.fingerprint.takeIf { it.isNotBlank() }
                ).filterNotNull().joinToString(" • ")
            } else {
                listOfNotNull(
                    contact.handle?.takeIf { it.isNotBlank() },
                    contact.fingerprint.takeIf { it.isNotBlank() }
                ).joinToString(" • ").ifBlank { contact.fingerprint }
            }
            Text(
                text = subtitleText,
                color = scheme.textSecondary,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
