package com.anongram.app.features.contacts.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.WifiTethering
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.settings.common.ui.settingsGlassPill
import com.anongram.app.core.ui.safeNavigationBarPadding
import com.anongram.app.core.ui.safeStatusBarPadding
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.contacts.common.Contact
import com.anongram.app.features.contacts.state.ContactsViewModel
import com.anongram.app.features.contacts.ui.components.AddContactCard
import com.anongram.app.features.contacts.ui.components.ContactListItem
import com.anongram.app.features.qr.domain.VerifiedContactProfile
import com.anongram.app.features.qr.i18n.QrCenterI18n
import com.anongram.app.features.qr.ui.QrContactPreviewSheet
import com.anongram.app.features.settings.qr.ui.MyQrCodeScreen

/**
 * Раздел «Контакты»:
 * - Поиск локально и по серверу (`GET /api/v1/search?q=...`) без выхода из раздела при возврате;
 * - Сверху создание контакта / поиск, снизу кнопка «Показать мой QR», открывающая MyQr плавно снизу вверх;
 * - Тап по найденному профилю открывает карточку [QrContactPreviewSheet].
 */
@Composable
fun ContactsScreen(
    viewModel: ContactsViewModel,
    onBack: () -> Unit,
    onContactClick: (Contact) -> Unit,
    onOpenChatDirect: (VerifiedContactProfile) -> Unit = { onContactClick(it.toContact()) },
    onOpenQr: () -> Unit = {},
    onOpenSearch: () -> Unit = {},
    onOpenScannerFromQr: () -> Unit = onOpenQr,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val qrCenterStrings = QrCenterI18n.current

    val contacts by viewModel.contacts.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val isSearchingServer by viewModel.isSearchingServer.collectAsState()
    val serverResults by viewModel.serverResults.collectAsState()

    var isSearchExpanded by remember { mutableStateOf(false) }
    var isMyQrOpen by remember { mutableStateOf(false) }
    var exchangeInitialTab by remember { mutableStateOf<ContactExchangeTab?>(null) }
    var previewServerProfile by remember { mutableStateOf<VerifiedContactProfile?>(null) }

    val vault = remember { KeystoreVault(context) }
    val identity = remember { vault.loadIdentity() }
    val myHandle = remember(identity) {
        (identity?.handle?.removePrefix("@")?.trim()
            ?.takeIf { it.isNotBlank() && !it.equals("ANONGRAM", true) && !it.equals("ANON", true) }
            ?: vault.loadHandle()?.removePrefix("@")?.trim()
                ?.takeIf { it.isNotBlank() && !it.equals("ANONGRAM", true) && !it.equals("ANON", true) })
            .orEmpty()
    }
    val myPublicKeyHex = identity?.publicId?.takeIf { it.isNotBlank() }
        ?: identity?.masterVkHex?.takeIf { it.isNotBlank() }
        ?: "8f91c2a0b47d12e8903fa12b94c8e391"

    BackHandler(enabled = isMyQrOpen || exchangeInitialTab != null || isSearchExpanded || previewServerProfile != null) {
        when {
            previewServerProfile != null -> previewServerProfile = null
            exchangeInitialTab != null -> exchangeInitialTab = null
            isMyQrOpen -> isMyQrOpen = false
            isSearchExpanded -> {
                viewModel.clearSearch()
                isSearchExpanded = false
            }
        }
    }

    val filteredLocalContacts = remember(contacts, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isBlank()) contacts
        else contacts.filter {
            it.name.lowercase().contains(q) ||
                it.handle.orEmpty().lowercase().contains(q) ||
                it.fingerprint.lowercase().contains(q)
        }
    }

    var selectedContactIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showDeleteContactsConfirm by remember { mutableStateOf(false) }
    var activeP2pContact by remember { mutableStateOf<Contact?>(null) }
    val contactsHazeState = remember { dev.chrisbanes.haze.HazeState() }

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(scheme.background)
                .safeStatusBarPadding()
        ) {
            if (selectedContactIds.isNotEmpty()) {
                // Панель выделения контактов с матовым блюром: слева скруглённый крестик, справа круглая корзина (без красного)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .settingsGlassPill(
                                hazeState = contactsHazeState,
                                shape = CircleShape
                            )
                            .clickable { selectedContactIds = emptySet() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Отмена",
                            tint = scheme.textPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = "${selectedContactIds.size}",
                        color = scheme.textPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )

                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .settingsGlassPill(
                                hazeState = contactsHazeState,
                                shape = CircleShape
                            )
                            .clickable { showDeleteContactsConfirm = true },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = "Удалить",
                            tint = scheme.textPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            } else {
            // Шапка с кнопкой «Назад» и встроенным поиском (возврат всегда обратно в Контакты)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(scheme.card)
                        .border(0.8.dp, scheme.cardBorder, CircleShape)
                        .clickable {
                            if (isSearchExpanded) {
                                viewModel.clearSearch()
                                isSearchExpanded = false
                            } else {
                                onBack()
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Назад",
                        tint = scheme.textPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }

                Spacer(modifier = Modifier.width(12.dp))

                if (isSearchExpanded) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .background(scheme.card)
                            .border(1.dp, scheme.accent.copy(alpha = 0.55f), RoundedCornerShape(22.dp))
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { viewModel.updateSearchQuery(context, it) },
                            singleLine = true,
                            textStyle = TextStyle(color = scheme.textPrimary, fontSize = 14.sp),
                            cursorBrush = SolidColor(scheme.accent),
                            decorationBox = { inner ->
                                if (searchQuery.isEmpty()) {
                                    Text(
                                        text = qrCenterStrings.contactsSearchPlaceholder,
                                        color = scheme.textMuted,
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                inner()
                            },
                            modifier = Modifier.weight(1f)
                        )
                        if (searchQuery.isNotEmpty()) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = null,
                                tint = scheme.textSecondary,
                                modifier = Modifier
                                    .size(18.dp)
                                    .clickable { viewModel.clearSearch() }
                            )
                        }
                    }
                } else {
                    Text(
                        text = qrCenterStrings.contactsLocalSection,
                        fontWeight = FontWeight.Bold,
                        color = scheme.textPrimary,
                        fontSize = 18.sp,
                        modifier = Modifier.weight(1f)
                    )

                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(scheme.card)
                            .border(0.8.dp, scheme.cardBorder, CircleShape)
                            .clickable { isSearchExpanded = true },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Search,
                            contentDescription = null,
                            tint = scheme.textPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 92.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (!isSearchExpanded) {
                    item(key = "add_contact") {
                        AddContactCard(
                            onOpenNearby = { exchangeInitialTab = ContactExchangeTab.NEARBY },
                            onOpenQrScanner = { exchangeInitialTab = ContactExchangeTab.SCANNER },
                            onOpenSearch = { isSearchExpanded = true }
                        )
                    }
                }

                if (isSearchExpanded && searchQuery.trim().length >= 2) {
                    item(key = "server_header") {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = qrCenterStrings.contactsServerSection,
                                color = scheme.accent,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (isSearchingServer) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                    color = scheme.accent
                                )
                            }
                        }
                    }

                    if (!isSearchingServer && serverResults.isEmpty()) {
                        item(key = "server_empty") {
                            Text(
                                text = qrCenterStrings.contactsNoResults,
                                color = scheme.textMuted,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                            )
                        }
                    } else {
                        items(serverResults, key = { "srv_${it.publicIdHex}" }) { profile ->
                            Surface(
                                shape = RoundedCornerShape(18.dp),
                                color = scheme.card,
                                border = BorderStroke(1.dp, scheme.cardBorder),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(18.dp))
                                    .clickable { previewServerProfile = profile }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(40.dp)
                                            .clip(CircleShape)
                                            .background(scheme.accent.copy(alpha = 0.16f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        com.anongram.app.features.profile.avatar.AnonPeerAvatarContent(
                                            title = profile.displayName,
                                            avatarUri = profile.avatarUri,
                                            monogram = profile.displayName.take(1).uppercase(),
                                            monogramFontSize = 15.sp,
                                            emojiFontSize = 20.sp,
                                            textColor = scheme.accent,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = profile.displayName,
                                                color = scheme.textPrimary,
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Icon(
                                                imageVector = Icons.Rounded.VerifiedUser,
                                                contentDescription = null,
                                                tint = scheme.accent,
                                                modifier = Modifier.size(14.dp)
                                            )
                                        }
                                        Text(
                                            text = listOfNotNull(profile.handle, profile.fingerprintHex).joinToString(" • "),
                                            color = scheme.textSecondary,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                items(filteredLocalContacts, key = { it.id }) { contact ->
                    val isSel = contact.id in selectedContactIds
                    ContactListItem(
                        contact = contact,
                        isSelected = isSel,
                        onClick = {
                            if (selectedContactIds.isNotEmpty()) {
                                selectedContactIds = if (isSel) selectedContactIds - contact.id else selectedContactIds + contact.id
                            } else {
                                onContactClick(contact)
                            }
                        },
                        onLongClick = {
                            selectedContactIds = if (isSel) selectedContactIds - contact.id else selectedContactIds + contact.id
                        }
                    )
                }
            }
        }

        // Нижняя базовая кнопка «Показать мой QR»
        Button(
            onClick = { isMyQrOpen = true },
            shape = RoundedCornerShape(24.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = scheme.accent,
                contentColor = scheme.onAccent
            ),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .safeNavigationBarPadding()
                .padding(horizontal = 20.dp, vertical = 14.dp)
                .height(50.dp)
        ) {
            Icon(Icons.Outlined.QrCode2, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text(qrCenterStrings.contactsShowMyQrButton, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        }

        // Показ моего QR (полноэкранный экран от Настроек QR, плавно снизу вверх, возврат в Контакты)
        AnimatedVisibility(
            visible = isMyQrOpen,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.zIndex(25f)
        ) {
            MyQrCodeScreen(
                handle = myHandle,
                publicKeyHex = myPublicKeyHex,
                onClose = { isMyQrOpen = false },
                onOpenScanner = {
                    isMyQrOpen = false
                    exchangeInitialTab = ContactExchangeTab.SCANNER
                }
            )
        }

        // Модульный хаб обмена контактами (QR / Галерея / Bluetooth + Wi-Fi Поблизости)
        val openTab = exchangeInitialTab
        if (openTab != null) {
            ContactExchangeHubSheet(
                initialTab = openTab,
                onDismiss = { exchangeInitialTab = null },
                onAddContact = { contact -> viewModel.saveContact(contact) },
                onOpenChatWithContact = { profile ->
                    exchangeInitialTab = null
                    onOpenChatDirect(profile)
                }
            )
        }

        // Карточка найденного контакта с сервера (Имя, Handle, Bio, Добавить, Написать без добавления)
        AnimatedVisibility(
            visible = previewServerProfile != null,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.zIndex(35f)
        ) {
            previewServerProfile?.let { profile ->
                QrContactPreviewSheet(
                    profile = profile,
                    onAddToContacts = { contact -> viewModel.saveContact(contact) },
                    onWriteMessage = { prof ->
                        previewServerProfile = null
                        onOpenChatDirect(prof)
                    },
                    onShowQrCode = {
                        previewServerProfile = null
                        isMyQrOpen = true
                    },
                    onDismiss = { previewServerProfile = null }
                )
            }
        }
        AnimatedVisibility(
            visible = activeP2pContact != null,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.zIndex(40f)
        ) {
            activeP2pContact?.let { contact ->
                com.anongram.app.features.chats.direct.p2p.ui.DirectP2pOverlayScreen(
                    peerPublicId = contact.publicIdHex.ifBlank { contact.id },
                    peerName = contact.name,
                    onClose = { activeP2pContact = null }
                )
            }
        }
    }

    if (showDeleteContactsConfirm && selectedContactIds.isNotEmpty()) {
        val count = selectedContactIds.size
        val singleName = if (count == 1) {
            filteredLocalContacts.firstOrNull { it.id in selectedContactIds }?.name
        } else null
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showDeleteContactsConfirm = false },
            containerColor = scheme.surface,
            title = {
                Text(
                    text = if (count == 1) "Удалить контакт?" else "Удалить контакты ($count)?",
                    color = scheme.textPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = if (singleName != null) {
                        "Контакт «$singleName» будет удалён из вашего списка контактов."
                    } else {
                        "Выбранные контакты ($count) будут удалены из вашего списка."
                    },
                    color = scheme.textSecondary,
                    fontSize = 14.sp
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        com.anongram.app.features.contacts.data.InMemoryContactRepository.deleteContacts(
                            ids = selectedContactIds,
                            context = context
                        )
                        selectedContactIds = emptySet()
                        showDeleteContactsConfirm = false
                    }
                ) {
                    Text("Удалить", color = scheme.accent, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { showDeleteContactsConfirm = false }) {
                    Text("Отмена", color = scheme.textSecondary)
                }
            }
        )
    }
}
