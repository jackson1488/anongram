package com.anongram.app.features.settings.data_storage.ui

import android.widget.Toast
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.anongram.app.core.theme.CrimsonKillSwitch
import com.anongram.app.core.theme.LocalAnonGramScheme
import com.anongram.app.features.settings.data_storage.data.StorageStats
import com.anongram.app.features.settings.data_storage.data.StorageUsageManager
import com.anongram.app.features.settings.data_storage.i18n.DataStorageI18n
import com.anongram.app.features.settings.data_storage.ui.components.StorageUsageCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Экран «Данные и память» (`features/settings/data_storage/`).
 */
@Composable
fun DataStorageSettingsScreen(
    onBack: () -> Unit,
    allowClearAllLocalData: Boolean = false,
    onAllLocalDataCleared: () -> Unit = {}
) {
    val context = LocalContext.current
    val scheme = LocalAnonGramScheme.current
    val scope = rememberCoroutineScope()
    val strings = DataStorageI18n.current

    var stats by remember { mutableStateOf(StorageStats(cacheBytes = 0L, dataBytes = 0L)) }
    var isConfirmClearAllOpen by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        stats = withContext(Dispatchers.IO) {
            StorageUsageManager.calculateUsage(context)
        }
    }

    com.anongram.app.features.settings.common.ui.SettingsGlassScaffold(
        title = strings.title,
        onBack = onBack
    ) {
        StorageUsageCard(
            stats = stats,
            onClearCache = {
                scope.launch {
                    stats = withContext(Dispatchers.IO) {
                        StorageUsageManager.clearCache(context)
                    }
                    Toast.makeText(
                        context,
                        strings.cacheClearedToast,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            },
            onClearAllData = if (allowClearAllLocalData) {
                { isConfirmClearAllOpen = true }
            } else null
        )
    }

    if (isConfirmClearAllOpen) {
        AlertDialog(
            onDismissRequest = { isConfirmClearAllOpen = false },
            containerColor = scheme.card,
            titleContentColor = scheme.textPrimary,
            textContentColor = scheme.textSecondary,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    text = strings.confirmClearTitle,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(text = strings.confirmClearBody)
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        isConfirmClearAllOpen = false
                        scope.launch {
                            stats = withContext(Dispatchers.IO) {
                                StorageUsageManager.clearAllLocalData(context)
                            }
                            Toast.makeText(
                                context,
                                strings.localDataClearedToast,
                                Toast.LENGTH_SHORT
                            ).show()
                            onAllLocalDataCleared()
                        }
                    },
                    shape = RoundedCornerShape(20.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = CrimsonKillSwitch)
                ) {
                    Text(strings.confirmClearButton, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { isConfirmClearAllOpen = false },
                    shape = RoundedCornerShape(20.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = scheme.textPrimary)
                ) {
                    Text(strings.cancelButton)
                }
            }
        )
    }
}
