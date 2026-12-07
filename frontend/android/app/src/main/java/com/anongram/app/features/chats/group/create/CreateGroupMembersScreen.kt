package com.anongram.app.features.chats.group.create

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramGlassHeaderColumn
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.auth.data.remote.AuthRemoteApi
import com.anongram.app.features.chats.group.i18n.GroupI18n
import com.anongram.app.features.contacts.common.Contact
import com.anongram.app.features.profile.avatar.ProfileAvatar
import com.anongram.app.features.profile.avatar.ProfileAvatarView
import com.anongram.app.features.settings.animations.data.AnimationsSettingsStore
import com.anongram.app.features.settings.common.ui.settingsGlassPill
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.delay

private val DEMO_FIRST_NAMES = listOf(
    "Александр", "Мария", "Дмитрий", "Анна", "Максим",
    "Елена", "Артём", "София", "Иван", "Дарья",
    "Никита", "Виктория", "Кирилл", "Алиса", "Егор",
    "Полина", "Роман", "Ксения", "Тимур", "Екатерина"
)

private val DEMO_LAST_NAMES = listOf(
    "Соколов", "Волкова", "Орлов", "Морозова", "Новиков",
    "Лебедев", "Козлова", "Смирнов", "Петрова", "Кузнецов"
)

private fun buildDemoContacts100(): List<Contact> = List(100) { index ->
    val fn = DEMO_FIRST_NAMES[index % DEMO_FIRST_NAMES.size]
    val ln = DEMO_LAST_NAMES[(index / DEMO_FIRST_NAMES.size) % DEMO_LAST_NAMES.size]
    val num = (index + 1).toString().padStart(3, '0')
    Contact(
        id = "demo_contact_$num",
        name = "$fn $ln",
        fingerprint = "0xDEMO$num",
        isOnline = index % 3 == 0,
        handle = "@user_$num"
    )
}

/**
 * Шаг 1 создания группы:
 * - Шапка: кнопка выхода слева, надпись «Создать группу» и поле поиска «Кого бы Вы хотели пригласить?»;
 * - Список: контакты + 100 демо-контактов + глобальный поиск людей (без чатов);
 * - Справа от имени пометка статуса (в сети / не в сети) по цветам темы и чекбокс выбора.
 */
@Composable
fun CreateGroupMembersScreen(
    contacts: List<Contact>,
    selectedContactsMap: Map<String, Contact>,
    onToggleMember: (Contact) -> Unit,
    onNext: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = GroupI18n.current
    val animState by AnimationsSettingsStore.state.collectAsState()
    val glassBlurEnabled = animState.glassBlurEnabled
    val hazeState = remember { HazeState() }
    val listState = rememberLazyListState()
    val headerScrollFraction by remember {
        androidx.compose.runtime.derivedStateOf {
            if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 8) 1f else 0f
        }
    }

    var query by remember { mutableStateOf("") }
    var isSearchingGlobal by remember { mutableStateOf(false) }
    var globalResults by remember { mutableStateOf<List<Contact>>(emptyList()) }

    val demoContacts = remember { buildDemoContacts100() }
    val allLocalContacts = remember(contacts, demoContacts) {
        val existingIds = contacts.map { it.id }.toSet()
        contacts + demoContacts.filter { it.id !in existingIds }
    }

    val filteredLocal = remember(allLocalContacts, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) allLocalContacts
        else allLocalContacts.filter {
            it.name.lowercase().contains(q) || (it.handle?.lowercase()?.contains(q) == true)
        }
    }

    // Глобальный поиск пользователей по серверу (только люди, без чатов)
    LaunchedEffect(query) {
        val trimmed = query.trim().removePrefix("@")
        if (trimmed.length < 2) {
            isSearchingGlobal = false
            globalResults = emptyList()
            return@LaunchedEffect
        }
        isSearchingGlobal = true
        delay(280)
        val hits = AuthRemoteApi.searchDirectory(context, trimmed).getOrNull()
        val parsed = buildList {
            if (hits != null) {
                for (i in 0 until hits.length()) {
                    val o = hits.optJSONObject(i) ?: continue
                    val pid = if (o.isNull("publicId")) "" else o.optString("publicId", "").trim()
                    if (pid.isBlank() || pid.equals("null", true)) continue
                    val rawHandle = if (o.isNull("handle")) "" else o.optString("handle", "").trim()
                        .takeUnless { it.equals("null", true) }.orEmpty()
                    val handle = rawHandle.takeIf { it.isNotBlank() }
                        ?.let { if (it.startsWith("@")) it else "@$it" }
                    val avatarSpec = if (o.isNull("avatarSpec")) null else o.optString("avatarSpec", "").trim()
                        .takeIf { it.isNotBlank() && !it.equals("null", true) }
                    val displayName = rawHandle.removePrefix("@")
                        .takeIf { it.isNotBlank() }
                        ?.replaceFirstChar { it.uppercase() }
                        ?: "Anon ${pid.take(6).uppercase()}"
                    add(
                        Contact(
                            id = pid,
                            name = displayName,
                            fingerprint = pid.take(10),
                            isOnline = false,
                            handle = handle,
                            publicIdHex = pid,
                            avatarUri = avatarSpec
                        )
                    )
                }
            }
        }
        globalResults = parsed
        isSearchingGlobal = false
    }

    val selectedList = remember(selectedContactsMap) { selectedContactsMap.values.toList() }

    AnonGramScreenSurface(applySystemBarsPadding = false, modifier = modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(hazeState),
                contentPadding = PaddingValues(
                    top = 136.dp,
                    bottom = 110.dp,
                    start = 14.dp,
                    end = 14.dp
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (selectedList.isNotEmpty()) {
                    item(key = "selected_chips") {
                        LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(selectedList, key = { it.id }) { c ->
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(20.dp))
                                        .background(scheme.accent.copy(alpha = 0.16f))
                                        .border(0.8.dp, scheme.accent.copy(alpha = 0.35f), RoundedCornerShape(20.dp))
                                        .clickable { onToggleMember(c) }
                                        .padding(start = 6.dp, end = 10.dp, top = 5.dp, bottom = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    SmallContactAvatar(contact = c, sizeDp = 24)
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = c.name,
                                        color = scheme.textPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = null,
                                        tint = scheme.textSecondary,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // Глобальный поиск пользователей
                if (query.trim().length >= 2 && (isSearchingGlobal || globalResults.isNotEmpty())) {
                    item(key = "global_search_card") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.card)
                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = strings.globalSearchSection,
                                    color = scheme.accent,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f)
                                )
                                if (isSearchingGlobal) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp,
                                        color = scheme.accent
                                    )
                                }
                            }

                            globalResults.forEachIndexed { idx, contact ->
                                ContactPickRow(
                                    contact = contact,
                                    isSelected = contact.id in selectedContactsMap,
                                    onClick = { onToggleMember(contact) }
                                )
                                if (idx < globalResults.lastIndex) {
                                    HorizontalDivider(
                                        color = scheme.divider,
                                        thickness = 0.5.dp,
                                        modifier = Modifier.padding(start = 68.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // Контакты + 100 демо-контактов
                if (filteredLocal.isEmpty()) {
                    item(key = "empty") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 48.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = strings.noContactsYet,
                                color = scheme.textSecondary,
                                fontSize = 14.sp
                            )
                        }
                    }
                } else {
                    item(key = "contacts_card") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(scheme.card)
                                .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                        ) {
                            filteredLocal.forEachIndexed { idx, contact ->
                                ContactPickRow(
                                    contact = contact,
                                    isSelected = contact.id in selectedContactsMap,
                                    onClick = { onToggleMember(contact) }
                                )
                                if (idx < filteredLocal.lastIndex) {
                                    HorizontalDivider(
                                        color = scheme.divider,
                                        thickness = 0.5.dp,
                                        modifier = Modifier.padding(start = 68.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Верхний стеклянный хедер: ← + «Создать группу» + поле «Кого бы Вы хотели пригласить?»
            AnonGramGlassHeaderColumn(
                hazeState = hazeState,
                glassBlurEnabled = glassBlurEnabled,
                scrollFraction = headerScrollFraction,
                modifier = Modifier.align(Alignment.TopCenter)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .safeStatusBarPadding()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .settingsGlassPill(hazeState, CircleShape, glassBlurEnabled)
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
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = strings.createGroupTitle,
                            color = scheme.textPrimary,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (selectedContactsMap.isEmpty()) strings.selectMembersSubtitle
                            else strings.membersCount(selectedContactsMap.size + 1),
                            color = scheme.textSecondary,
                            fontSize = 12.sp,
                            maxLines = 1
                        )
                    }
                }

                // Поле поиска с плейсхолдером «Кого бы Вы хотели пригласить?»
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, bottom = 10.dp)
                        .height(42.dp)
                        .clip(RoundedCornerShape(21.dp))
                        .background(scheme.surface.copy(alpha = 0.85f))
                        .border(0.6.dp, scheme.cardBorder, RoundedCornerShape(21.dp))
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = scheme.textMuted,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Box(modifier = Modifier.weight(1f)) {
                        if (query.isEmpty()) {
                            Text(
                                text = strings.whoWouldYouLikeToAdd,
                                color = scheme.textMuted,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = TextStyle(color = scheme.textPrimary, fontSize = 14.sp),
                            cursorBrush = SolidColor(scheme.accent),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (query.isNotEmpty()) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = null,
                            tint = scheme.textMuted,
                            modifier = Modifier
                                .size(18.dp)
                                .clickable { query = "" }
                        )
                    }
                }
            }

            // FAB «Далее ->»
            FloatingActionButton(
                onClick = onNext,
                shape = CircleShape,
                containerColor = scheme.accent,
                contentColor = scheme.onAccent,
                elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 6.dp),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .safeNavigationBarPadding()
                    .padding(end = 18.dp, bottom = 20.dp)
                    .size(56.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = strings.create,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
    }
}

@Composable
private fun ContactPickRow(
    contact: Contact,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val scheme = LocalAnonGramScheme.current
    val strings = GroupI18n.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SmallContactAvatar(contact = contact, sizeDp = 42)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = contact.name,
                    color = scheme.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                // Пометка статуса справа от имени по цветам темы
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (contact.isOnline) scheme.accent.copy(alpha = 0.16f)
                            else scheme.surface.copy(alpha = 0.7f)
                        )
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = if (contact.isOnline) strings.online else strings.offlineLabel,
                        color = if (contact.isOnline) scheme.accent else scheme.textMuted,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }
            Text(
                text = contact.handle ?: contact.fingerprint,
                color = scheme.textSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(10.dp))
        Box(
            modifier = Modifier
                .size(24.dp)
                .clip(CircleShape)
                .background(
                    if (isSelected) scheme.accent else scheme.surface.copy(alpha = 0.6f)
                )
                .border(
                    width = 1.4.dp,
                    color = if (isSelected) scheme.accent else scheme.divider,
                    shape = CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            if (isSelected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = scheme.onAccent,
                    modifier = Modifier.size(15.dp)
                )
            }
        }
    }
}

@Composable
internal fun SmallContactAvatar(
    contact: Contact,
    sizeDp: Int
) {
    val scheme = LocalAnonGramScheme.current
    Box(
        modifier = Modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .background(scheme.accent.copy(alpha = 0.22f)),
        contentAlignment = Alignment.Center
    ) {
        if (!contact.avatarUri.isNullOrBlank()) {
            ProfileAvatarView(
                avatar = ProfileAvatar.Photo(uriString = contact.avatarUri),
                displayName = contact.name,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Text(
                text = contact.monogram.ifEmpty { contact.name.take(1).uppercase() },
                color = scheme.accent,
                fontSize = (sizeDp * 0.38f).sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
