package com.anongram.app.features.settings.main.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.profile.avatar.ProfileAvatar
import com.anongram.app.features.profile.avatar.ProfileAvatarStore
import com.anongram.app.features.profile.avatar.ProfileAvatarView

/**
 * Модель добавленного аккаунта в списке «Аккаунты» в Настройках.
 */
data class ConnectedAccountItem(
    val id: String,
    val name: String,
    val subtitle: String = "",
    val avatarColorStart: Color,
    val avatarColorEnd: Color,
    val avatarSpec: String? = null,
    val unreadCount: Int = 0,
    val isCurrent: Boolean = true
)

/**
 * Выдвижная мульти-аккаунт карточка в Главном меню Настроек:
 * - Показывает активный аккаунт и счётчик;
 * - По нажатию плавно выдвигается вниз со списком аккаунтов (A <-> B) и кнопкой «Добавить аккаунт».
 */
@Composable
fun AccountsSectionCard(
    accounts: List<ConnectedAccountItem>,
    onAccountClick: (ConnectedAccountItem) -> Unit = {},
    onAddAccount: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val lang by LanguageSettingsStore.language.collectAsState()
    val isRu = lang == AppLanguage.RU
    val activeAvatar by ProfileAvatarStore.avatar.collectAsState()

    var expanded by remember(accounts.size) { mutableStateOf(accounts.size > 1) }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        label = "accountsExpandArrow"
    )

    val currentAccount = accounts.firstOrNull { it.isCurrent } ?: accounts.firstOrNull()
    val displayedAccounts = if (expanded) accounts else listOfNotNull(currentAccount)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize()
            .clip(RoundedCornerShape(20.dp))
            .background(scheme.card)
            .border(1.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
            .padding(vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 18.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = if (isRu) "Аккаунты" else "Accounts",
                    color = scheme.accent,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                )
                if (accounts.size > 1) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(scheme.accentSoft)
                            .padding(horizontal = 7.dp, vertical = 1.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = accounts.size.toString(),
                            color = scheme.accent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
            Icon(
                imageVector = Icons.Default.KeyboardArrowDown,
                contentDescription = null,
                tint = scheme.textSecondary,
                modifier = Modifier
                    .size(20.dp)
                    .rotate(chevronRotation)
            )
        }

        Spacer(modifier = Modifier.height(2.dp))

        displayedAccounts.forEach { acc ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        if (acc.isCurrent) {
                            expanded = !expanded
                        } else {
                            onAccountClick(acc)
                        }
                    }
                    .padding(horizontal = 18.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.linearGradient(
                                    colors = listOf(acc.avatarColorStart, acc.avatarColorEnd)
                                )
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        val avatarModel = when {
                            acc.isCurrent && activeAvatar !is ProfileAvatar.None -> activeAvatar
                            !acc.avatarSpec.isNullOrBlank() -> ProfileAvatarStore.parseContactAvatarSpec(acc.avatarSpec)
                            else -> ProfileAvatar.None
                        }
                        if (avatarModel !is ProfileAvatar.None) {
                            ProfileAvatarView(
                                avatar = avatarModel,
                                displayName = acc.name,
                                monogramFontSize = 15.sp,
                                emojiFontSize = 18.sp,
                                playVideo = false,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Text(
                                text = acc.name.trim().firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "A",
                                color = scheme.onAccent,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = acc.name,
                            color = scheme.textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (acc.subtitle.isNotBlank()) {
                            Text(
                                text = acc.subtitle,
                                color = scheme.textSecondary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                if (acc.isCurrent) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        tint = scheme.accent,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                HorizontalDivider(
                    color = scheme.divider,
                    thickness = 0.5.dp,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onAddAccount)
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(scheme.accentSoft),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = null,
                            tint = scheme.accent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(14.dp))
                    Text(
                        text = if (isRu) "Добавить аккаунт" else "Add Account",
                        color = scheme.accent,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}
