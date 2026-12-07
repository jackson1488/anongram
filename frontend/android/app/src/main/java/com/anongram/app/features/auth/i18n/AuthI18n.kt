package com.anongram.app.features.auth.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore

/**
 * Контракт локализации подмодуля регистрации AnonGram.
 */
interface RegistrationStrings {
    val handleStepTitle: String
    val handleStepInputPlaceholder: String
    val handleStepCaption: String
    val handleChecking: String
    val handleAvailable: String
    val handleAvailableOffline: String
    val handleTaken: String
    val handleErrTooShort: String
    val handleErrTooLong: String
    val handleErrWhitespace: String
    val handleErrAtSign: String
    val handleErrForbidden: String
    val handleErrInvalidChar: String
    val handleContinueButton: String
    val handleSkipButton: String
    val handleAlreadyHaveAccount: String

    val passwordStepTitle: String
    val passwordStepDesc: String
    val passwordInputPlaceholder: String
    val passwordConfirmPlaceholder: String
    val passwordShowDesc: String
    val passwordHideDesc: String
    val passwordTooShortError: String
    val passwordWhitespaceError: String
    val passwordMismatchError: String
    val passwordContinueButton: String
    val passwordSkipButton: String

    val seedExportTitle: String
    val seedExportWarning: String
    val seedExportPublicKeyLabel: String
    val seedExportPublicIdCaption: String
    val seedExportWordsHeader: String
    val devSkipCornerButton: String
    val seedExportDownloadSeed: String
    val seedExportDownloadKey: String
    val seedExportCopyAll: String
    val seedExportCopiedToast: String
    val seedExportSavedFileBadge: String
    val seedExportConfirmCheckbox: String
    val seedExportContinueButton: String
    val seedExportGateHint: String
    val seedExportDefaultFileName: String
    val keyExportDefaultFileName: String

    val quizTitle: String
    val quizSubtitle: String
    val quizPromptPrefix: String
    val quizWrongReshuffled: String
    val quizContinueButton: String

    val appPinStepTitle: String
    val appPinStepConfirmTitle: String
    val appPinStepDesc: String
    val appPinContinueButton: String
    val appPinSkipButton: String
    val appPinMismatchError: String
    val appPinEraseDesc: String

    val orbPhaseEntropy: String
    val orbPhaseWords: String
    val orbPhaseKeys: String
    val orbPhasePublicId: String
    val orbPhaseRegister: String
    val orbPhaseComplete: String
    val orbOfflineSheetTitle: String
    val orbOfflineSheetDesc: String
    val orbContinueOfflineButton: String
    val orbRetryButton: String
    val orbServerErrorTitle: String
    val orbEditHandleButton: String
}

/**
 * Контракт локализации подмодуля входа AnonGram.
 */
interface LoginStrings {
    val loginTitle: String
    val loginQrHoldPill: String
    val loginQrButtonDesc: String
    val loginIdentifierPlaceholder: String
    val loginLoadKeyButton: String
    val loginPasswordPlaceholder: String
    val loginLookupChecking: String
    val loginLookupFound: String
    val loginLookupNotFound: String
    val loginLookupBurned: String
    val loginLookupOffline: String
    val loginEnterButton: String
    val loginLiteNotice: String
    val loginLiteNotConfiguredError: String
    val loginLiteInvalidError: String
    val loginForgotCredentialsPrompt: String
    val loginRecoverViaSeedAction: String

    val loginSeedTitle: String
    val loginSeedHonestDesc: String
    val loginSeedPastePlaceholder: String
    val loginSeedPasteFromClipboard: String
    val loginSeedImportFile: String
    val loginSeedSlotPrefix: String
    val loginSeedInvalidError: String
    val loginSeedEnterButton: String

    val qrLoginScanCaption: String
    val qrLoginStageInit: String
    val qrLoginStageWaiting: String
    val qrLoginStageTransferring: String
    val qrLoginStageImporting: String
    val qrLoginStageDone: String
    val qrLoginStageRetrying: String
    val qrLoginCancelledTitle: String
    val qrLoginCancelledSubtitle: String
    val qrLoginFailedTitle: String
    val qrLoginFailedSubtitle: String
    val qrLoginRetryButton: String
    val qrLoginErrorOffline: String
}

/**
 * Единый фасад локализации auth-модуля, объединяющий [RegistrationStrings], [LoginStrings]
 * и общие строки приветствия / вайпа.
 */
interface AuthStrings : RegistrationStrings, LoginStrings {
    val backContentDescription: String
    val brandTitle: String
    val welcomeHeadline: String
    val welcomeSubtitle: String
    val welcomeStartButton: String
    val welcomeLoginButton: String
    val burnWarningTitle: String
    val burnWarningBody: String
}

object AuthI18n {
    val current: AuthStrings
        @Composable
        get() {
            val lang by LanguageSettingsStore.language.collectAsState()
            return forLanguage(lang)
        }

    fun forLanguage(lang: AppLanguage): AuthStrings = when (lang) {
        AppLanguage.RU -> AuthStringsRu
        AppLanguage.EN -> AuthStringsEn
    }
}
