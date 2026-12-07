package com.anongram.app.features.transfer.offline.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.core.ui.AnonToastController
import com.anongram.app.core.ui.SwipeDismissBottomSheetContainer
import com.anongram.app.features.transfer.offline.i18n.OfflineTransferI18n

/**
 * Возвращает список runtime-разрешений, нужных для локальной передачи Bluetooth / Wi-Fi Direct
 * (адаптивно под Android 10–11, 12, 13–15).
 */
fun requiredOfflineTransferPermissions(): Array<String> {
    val perms = mutableListOf<String>()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        perms += Manifest.permission.BLUETOOTH_CONNECT
        perms += Manifest.permission.BLUETOOTH_SCAN
        perms += Manifest.permission.BLUETOOTH_ADVERTISE
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        perms += Manifest.permission.NEARBY_WIFI_DEVICES
    } else {
        perms += Manifest.permission.ACCESS_FINE_LOCATION
    }
    return perms.toTypedArray()
}

fun hasOfflineTransferPermissions(context: Context): Boolean {
    return requiredOfflineTransferPermissions().all { perm ->
        ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }
}

/**
 * Карточка-шторка запроса разрешений Bluetooth и «Устройства поблизости» (Wi-Fi Direct),
 * показываемая ПЕРЕД генерацией оффлайн-QR-кода (как в SHAREit).
 */
@Composable
fun OfflineTransferPermissionSheet(
    onGranted: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val strings = OfflineTransferI18n.current

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val allGranted = result.values.all { it } || hasOfflineTransferPermissions(context)
        if (allGranted) {
            onGranted()
        } else {
            // Даже если часть разрешений не выдана (например, пользователь разрешил Wi-Fi, но не BT),
            // уведомляем и разрешаем войти на экран оффлайн-QR (LAN TCP всё равно сработает).
            AnonToastController.show(strings.permissionDeniedToast)
            onGranted()
        }
    }

    SwipeDismissBottomSheetContainer(
        onDismiss = onDismiss,
        maxHeight = 520.dp,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(62.dp)
                    .clip(CircleShape)
                    .background(scheme.accent.copy(alpha = 0.16f))
                    .border(1.2.dp, scheme.accent.copy(alpha = 0.45f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Bluetooth,
                    contentDescription = null,
                    tint = scheme.accent,
                    modifier = Modifier.size(30.dp)
                )
            }

            Text(
                text = strings.permissionSheetTitle,
                color = scheme.textPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )

            Text(
                text = strings.permissionSheetSubtitle,
                color = scheme.textSecondary,
                fontSize = 13.5.sp,
                lineHeight = 19.sp,
                textAlign = TextAlign.Center
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(scheme.card)
                    .border(1.dp, scheme.cardBorder, RoundedCornerShape(20.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                PermissionBulletRow(
                    icon = Icons.Rounded.Bluetooth,
                    text = strings.permissionBulletBluetooth
                )
                PermissionBulletRow(
                    icon = Icons.Rounded.WifiTethering,
                    text = strings.permissionBulletWifiDirect
                )
                PermissionBulletRow(
                    icon = Icons.Rounded.Lock,
                    text = strings.permissionBulletE2ee
                )
            }

            Spacer(modifier = Modifier.height(2.dp))

            Button(
                onClick = {
                    val req = requiredOfflineTransferPermissions()
                    if (req.isEmpty() || hasOfflineTransferPermissions(context)) {
                        onGranted()
                    } else {
                        launcher.launch(req)
                    }
                },
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = scheme.accent,
                    contentColor = scheme.onAccent
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
            ) {
                Text(
                    text = strings.permissionGrantButton,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
            }

            OutlinedButton(
                onClick = onDismiss,
                shape = RoundedCornerShape(24.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, scheme.islandBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp)
            ) {
                Text(
                    text = strings.permissionLaterButton,
                    color = scheme.textSecondary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.5.sp
                )
            }
        }
    }
}

@Composable
private fun PermissionBulletRow(
    icon: ImageVector,
    text: String
) {
    val scheme = LocalAnonGramScheme.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(scheme.accent.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = scheme.accent,
                modifier = Modifier.size(17.dp)
            )
        }
        Text(
            text = text,
            color = scheme.textPrimary,
            fontSize = 13.sp,
            lineHeight = 17.5.sp,
            modifier = Modifier.weight(1f)
        )
    }
}
