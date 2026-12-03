package com.anongram.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.fragment.app.FragmentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore
import com.anongram.app.core.theme.AnonGramTheme
import com.anongram.app.core.theme.SharedPrefsThemeRepository
import com.anongram.app.core.theme.ThemeController
import com.anongram.app.features.settings.data_storage.ui.DataStorageSettingsScreen
import com.anongram.app.features.settings.security.data.PasscodeStore
import com.anongram.app.features.settings.security.ui.components.PasscodeLockOverlay
import com.anongram.app.features.settings.security.ui.components.PasscodeScreenMode

/**
 * Изолированная Activity для системной кнопки «Управление местом / Очистить данные»
 * из настроек Android (android:manageSpaceActivity).
 *
 * При включённом код-пароле сначала требует его ввода и не открывает
 * экран «Данные и память» (и не читает размеры данных) до разблокировки.
 */
class ManageSpaceActivity : FragmentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        com.anongram.app.features.auth.data.MultiAccountStore.ensureInitialized(applicationContext)

        setContent {
            val isSystemDark = isSystemInDarkTheme()
            val themeController = remember {
                ThemeController(SharedPrefsThemeRepository(applicationContext), initialSystemDark = isSystemDark)
            }
            SideEffect {
                themeController.updateSystemDark(isSystemDark)
            }
            val collectedScheme by themeController.scheme.collectAsState()
            val scheme = if (themeController.isFollowingSystem()) {
                themeController.resolveEffectiveScheme(isSystemDark)
            } else {
                collectedScheme
            }
            val lang by LanguageSettingsStore.language.collectAsState()
            val isRu = lang == AppLanguage.RU

            val activeScope = remember {
                com.anongram.app.features.auth.data.MultiAccountStore.activeAccountId.value
            }
            val requiresPasscode = remember(activeScope) {
                (activeScope != null && PasscodeStore.isPasscodeEnabled(applicationContext, activeScope)) ||
                    PasscodeStore.isPasscodeEnabled(applicationContext)
            }
            var isUnlocked by remember { mutableStateOf(!requiresPasscode) }
            var isDbReady by remember { mutableStateOf(com.anongram.app.core.db.AnonGramEncryptedDb.isUnlocked()) }

            androidx.compose.runtime.LaunchedEffect(isUnlocked, requiresPasscode) {
                if (isUnlocked && !com.anongram.app.core.db.AnonGramEncryptedDb.isUnlocked()) {
                    if (!requiresPasscode) {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            runCatching {
                                com.anongram.app.core.db.AnonGramEncryptedDb.ensureOpenWithoutPasscode(applicationContext)
                            }
                        }
                    }
                    isDbReady = com.anongram.app.core.db.AnonGramEncryptedDb.isUnlocked()
                } else if (isUnlocked) {
                    isDbReady = true
                }
            }

            AnonGramTheme(scheme = scheme, controller = themeController) {
                if (!isUnlocked) {
                    PasscodeLockOverlay(
                        mode = PasscodeScreenMode.UNLOCK,
                        subtitleOverride = if (isRu) {
                            "Введите код-пароль, чтобы открыть «Использование памяти»"
                        } else {
                            "Enter passcode to open Storage Usage"
                        },
                        onSuccess = {
                            isDbReady = com.anongram.app.core.db.AnonGramEncryptedDb.isUnlocked()
                            isUnlocked = true
                        },
                        onBack = { finish() }
                    )
                } else if (isDbReady) {
                    DataStorageSettingsScreen(
                        onBack = { finish() },
                        allowClearAllLocalData = true,
                        startInStorageUsage = true,
                        onAllLocalDataCleared = {
                            val restartIntent = Intent(this@ManageSpaceActivity, MainActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                            }
                            startActivity(restartIntent)
                            finish()
                        }
                    )
                }
            }
        }
    }
}
