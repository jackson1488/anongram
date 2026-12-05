package com.anongram.app.features.contacts.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.BluetoothSearching
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.nearby.i18n.NearbyI18n

/**
 * Карточка «Добавить контакт» (раздельные точки входа без смешения):
 * - «Люди рядом» (сугубо локальный обмен по Bluetooth + Wi-Fi без интернета);
 * - «Сканировать QR-код» (камера и оффлайн-QR из галереи);
 * - «Поиск по серверу» (по Public Key или @handle).
 */
@Composable
internal fun AddContactCard(
    onOpenNearby: () -> Unit = {},
    onOpenQrScanner: () -> Unit = {},
    onOpenSearch: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = LocalAnonGramScheme.current
    val nearbyStrings = NearbyI18n.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(scheme.card)
            .border(1.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        AddContactRow(
            icon = Icons.AutoMirrored.Outlined.BluetoothSearching,
            title = nearbyStrings.addByNearbyAction,
            subtitle = nearbyStrings.addByNearbySubtitle,
            accent = scheme.accent,
            onClick = onOpenNearby
        )
        AddContactRow(
            icon = Icons.Outlined.QrCodeScanner,
            title = nearbyStrings.addByQrScanAction,
            subtitle = nearbyStrings.addByQrScanSubtitle,
            accent = scheme.accent,
            onClick = onOpenQrScanner
        )
        AddContactRow(
            icon = Icons.Outlined.Search,
            title = "Поиск по серверу",
            subtitle = "Найти по Public Key или @handle",
            accent = scheme.accent,
            onClick = onOpenSearch
        )
    }
}

@Composable
private fun AddContactRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    accent: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit
) {
    val scheme = LocalAnonGramScheme.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(accent.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column {
            Text(text = title, color = scheme.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(text = subtitle, color = scheme.textSecondary, fontSize = 11.sp)
        }
    }
}
