package com.anongram.app.features.chats.group.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.WavingHand
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonGramScreenSurface
import com.anongram.app.features.chats.group.domain.GroupDetailsUi
import com.anongram.app.features.chats.group.domain.GroupGreetingUi
import com.anongram.app.features.chats.group.i18n.GroupI18n
import com.anongram.app.features.profile.avatar.ProfileAvatar
import com.anongram.app.features.profile.avatar.ProfileAvatarStore
import com.anongram.app.features.profile.avatar.ProfileAvatarView
import com.anongram.app.features.wallpapers.ui.WallpaperBackground
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun GroupGreetingScreen(
    group: GroupDetailsUi,
    onSave: suspend (GroupGreetingUi) -> Result<Unit>,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = GroupI18n.current
    val scope = rememberCoroutineScope()
    val savedGreeting = group.greeting ?: GroupGreetingUi()
    var text by remember(group.groupId) { mutableStateOf(savedGreeting.text) }
    var photoSpec by remember(group.groupId) { mutableStateOf(savedGreeting.photoSpec) }
    var saving by remember { mutableStateOf(false) }
    var readingPhoto by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val choosePhoto = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            readingPhoto = true
            val spec = withContext(Dispatchers.IO) {
                ProfileAvatarStore.encodeContactAvatarSpec(ProfileAvatar.Photo(uri.toString()), context)
            }
            if (spec != null && spec.startsWith("img|") && spec.length <= 120_000) {
                photoSpec = spec
                error = null
            } else {
                error = strings.groupGreetingPhotoFailed
            }
            readingPhoto = false
        }
    }

    fun save(greeting: GroupGreetingUi) {
        if (saving || readingPhoto) return
        saving = true
        error = null
        scope.launch {
            val result = onSave(greeting)
            saving = false
            if (result.isSuccess) onBack() else error = strings.groupGreetingFailed
        }
    }

    val wallpaper = remember(group.appearance) { resolveGroupWallpaper(group.appearance) }
    AnonGramScreenSurface {
        WallpaperBackground(
            chatId = groupWallpaperChatId(group.groupId, group.appearance),
            previewWallpaper = wallpaper,
            blurOverride = group.appearance.wallpaperBlur,
            adaptWallpaperPolarity = false,
            modifier = Modifier.matchParentSize()
        )
        Column(Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().background(scheme.surface).padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, strings.back, tint = scheme.textPrimary)
                }
                Text(strings.greeting, color = scheme.textPrimary, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            }
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth()
                    .verticalScroll(rememberScrollState()).padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                GroupGreetingCard(
                    title = if (text.isNotBlank() || photoSpec.isNotBlank()) group.title else strings.groupGreetingEmpty,
                    text = text.trim(),
                    photoSpec = photoSpec
                )
            }
            Column(
                modifier = Modifier.fillMaxWidth().background(scheme.surface).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(strings.groupGreetingDetails, color = scheme.textSecondary, fontSize = 12.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { choosePhoto.launch("image/*") }, enabled = !saving && !readingPhoto) {
                        Icon(Icons.Outlined.AddPhotoAlternate, strings.groupGreetingPhoto, tint = scheme.accent)
                    }
                    OutlinedTextField(
                        value = text,
                        onValueChange = {
                            val end = if (it.codePointCount(0, it.length) > 1500) it.offsetByCodePoints(0, 1500) else it.length
                            text = it.substring(0, end)
                        },
                        enabled = !saving,
                        label = { Text(strings.groupGreetingPlaceholder) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(22.dp),
                        maxLines = 4
                    )
                    if (photoSpec.isNotBlank()) {
                        IconButton(onClick = { photoSpec = "" }, enabled = !saving && !readingPhoto) {
                            Icon(Icons.Outlined.DeleteOutline, strings.groupGreetingRemovePhoto, tint = scheme.textSecondary)
                        }
                    }
                }
                error?.let { Text(it, color = scheme.textPrimary) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    if (group.greetingEnabled) {
                        TextButton(onClick = { save(GroupGreetingUi()) }, enabled = !saving && !readingPhoto) {
                            Text(strings.groupGreetingDisable, color = scheme.textSecondary)
                        }
                    }
                    Button(
                        onClick = { save(GroupGreetingUi(text = text.trim(), photoSpec = photoSpec)) },
                        enabled = !saving && !readingPhoto &&
                            (text.trim() != savedGreeting.text || photoSpec != savedGreeting.photoSpec),
                        shape = RoundedCornerShape(24.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = scheme.accent, contentColor = scheme.onAccent)
                    ) {
                        Text(if (saving) strings.appearanceSaving else strings.save)
                    }
                }
            }
        }
    }
}

@Composable
internal fun GroupGreetingCard(title: String, text: String, photoSpec: String, modifier: Modifier = Modifier) {
    val scheme = LocalAnonGramScheme.current
    val shape = RoundedCornerShape(22.dp)
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier.widthIn(max = 320.dp).fillMaxWidth().clip(shape)
                .background(scheme.card).border(1.dp, scheme.cardBorder, shape).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.WavingHand, null, tint = scheme.accent)
                Text(title, color = scheme.accent, fontWeight = FontWeight.SemiBold)
            }
            if (photoSpec.startsWith("img|")) {
                ProfileAvatarView(
                    avatar = ProfileAvatar.Photo(photoSpec),
                    displayName = title,
                    modifier = Modifier.fillMaxWidth().height(180.dp).clip(RoundedCornerShape(14.dp)),
                    fitInside = true
                )
            }
            if (text.isNotBlank()) Text(text, color = scheme.textPrimary)
        }
    }
}
