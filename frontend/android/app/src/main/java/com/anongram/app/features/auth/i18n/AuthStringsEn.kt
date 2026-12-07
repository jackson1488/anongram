package com.anongram.app.features.auth.i18n

object AuthStringsEn : AuthStrings {
    override val backContentDescription = "Back"
    override val brandTitle = "AnonGram"
    override val welcomeHeadline = "AnonGram"
    override val welcomeSubtitle = "Next-generation messenger"
    override val welcomeStartButton = "Get Started"
    override val welcomeLoginButton = "Sign In"

    // Registration: Handle
    override val handleStepTitle = "Choose a handle"
    override val handleStepInputPlaceholder = "@handle"
    override val handleStepCaption = "Optional — you can skip this and use your public key instead"
    override val handleChecking = "Checking on server…"
    override val handleAvailable = "Handle is available"
    override val handleAvailableOffline = "Will verify online during sync"
    override val handleTaken = "This handle is already taken"
    override val handleErrTooShort = "Minimum 2 characters"
    override val handleErrTooLong = "Maximum 32 characters"
    override val handleErrWhitespace = "Spaces and line breaks are not allowed"
    override val handleErrAtSign = "The @ sign is only allowed at the beginning"
    override val handleErrForbidden = "Invisible or control characters are not allowed"
    override val handleErrInvalidChar = "Use letters from any script, digits, or _"
    override val handleContinueButton = "Continue"
    override val handleSkipButton = "Skip"
    override val handleAlreadyHaveAccount = "Already have an account? Sign In"

    // Registration: Account Password (min 6 chars, any language, no whitespace)
    override val passwordStepTitle = "Account password"
    override val passwordStepDesc =
        "Lets you sign in using your handle or public key without your 24 words. Any digits, symbols, or script (no spaces)."
    override val passwordInputPlaceholder = "Password (6+ chars)"
    override val passwordConfirmPlaceholder = "Confirm password"
    override val passwordShowDesc = "Show password"
    override val passwordHideDesc = "Hide password"
    override val passwordTooShortError = "Requires at least 6 characters"
    override val passwordWhitespaceError = "Spaces are not allowed"
    override val passwordMismatchError = "Passwords do not match"
    override val passwordContinueButton = "Continue"
    override val passwordSkipButton = "Skip"

    // Registration: Seed Export (always EN BIP-39)
    override val seedExportTitle = "Your secret phrase"
    override val seedExportWarning =
        "Never share these 24 words with anyone. Download both files or take a screenshot — full chat access cannot be restored without them."
    override val seedExportPublicKeyLabel = "Your Public ID"
    override val seedExportPublicIdCaption =
        "Public ID is your open network address in AnonGram. You can safely share it so others can find and message you."
    override val seedExportWordsHeader = "24 secret words"
    override val devSkipCornerButton = "Skip (Dev)"
    override val seedExportDownloadSeed = "Download phrase (.txt)"
    override val seedExportDownloadKey = "Download key (.txt)"
    override val seedExportCopyAll = "Copy"
    override val seedExportCopiedToast = "Copied to clipboard"
    override val seedExportSavedFileBadge = "Saved"
    override val seedExportConfirmCheckbox = "I saved it / took a screenshot"
    override val seedExportContinueButton = "Continue"
    override val seedExportGateHint = "Download both files or confirm above"
    override val seedExportDefaultFileName = "anongram-seed.anongram-seed.txt"
    override val keyExportDefaultFileName = "anongram-key.anongram-key.txt"

    // Registration: 4-Word Quiz
    override val quizTitle = "Verify your backup"
    override val quizSubtitle = "Pick the 4 matching words from your phrase to continue."
    override val quizPromptPrefix = "Word #"
    override val quizWrongReshuffled = "Incorrect word — new positions picked, please double check."
    override val quizContinueButton = "Continue"

    // Registration: App Lock PIN before Orb
    override val appPinStepTitle = "App lock PIN"
    override val appPinStepConfirmTitle = "Confirm PIN"
    override val appPinStepDesc =
        "Protects local access to AnonGram on this device. You can skip and enable it later in Settings."
    override val appPinContinueButton = "Set PIN & Create"
    override val appPinSkipButton = "Skip"
    override val appPinMismatchError = "PINs do not match, please try again"
    override val appPinEraseDesc = "Delete digit"

    // Registration: Final Stealth Orb + Offline floating sheet
    override val orbPhaseEntropy = "Gathering entropy…"
    override val orbPhaseWords = "Sealing master keys…"
    override val orbPhaseKeys = "Computing Ed25519 + ML-DSA-87…"
    override val orbPhasePublicId = "Hashing unique Public ID…"
    override val orbPhaseRegister = "Registering on network…"
    override val orbPhaseComplete = "Account ready"
    override val orbOfflineSheetTitle = "Offline registration"
    override val orbOfflineSheetDesc =
        "Unable to reach the server right now. Your cryptographic identity is ready locally and will sync automatically when you are back online."
    override val orbContinueOfflineButton = "Continue locally"
    override val orbRetryButton = "Try again"
    override val orbServerErrorTitle = "Handle conflict or rejected"
    override val orbEditHandleButton = "Change handle"

    // Login
    override val loginTitle = "Sign In"
    override val loginQrHoldPill = "Sign in with QR"
    override val loginQrButtonDesc = "Sign in with QR from another device"
    override val loginIdentifierPlaceholder = "Handle or Public Key"
    override val loginLoadKeyButton = "Load"
    override val loginPasswordPlaceholder = "Password"
    override val loginLookupChecking = "Checking account on server…"
    override val loginLookupFound = "Account found on network"
    override val loginLookupNotFound = "No account found for this login"
    override val loginLookupBurned = "This account was permanently deleted"
    override val loginLookupOffline = "Server unreachable — sign in with 24 words instead"
    override val loginEnterButton = "Sign In"
    override val loginLiteNotice = "Password login opens an empty profile without chat history."
    override val loginLiteNotConfiguredError = "No password set on this account — sign in using 24 words or QR"
    override val loginLiteInvalidError = "Invalid login or password"
    override val loginForgotCredentialsPrompt = "Forgot login or password?"
    override val loginRecoverViaSeedAction = "Sign in with seed phrase"

    // Seed Recovery
    override val loginSeedTitle = "Seed recovery"
    override val loginSeedHonestDesc =
        "Account recovery without your 24 secret words is impossible. Enter your English phrase or import your key file."
    override val loginSeedPastePlaceholder = "Enter or paste 24 words…"
    override val loginSeedPasteFromClipboard = "Paste"
    override val loginSeedImportFile = "Import .txt"
    override val loginSeedSlotPrefix = "#"
    override val loginSeedInvalidError = "Check all 24 words and BIP-39 checksum"
    override val loginSeedEnterButton = "Restore & Sign In"

    // QR Login
    override val qrLoginScanCaption = "Scan from your master device"
    override val qrLoginStageInit = "Creating secure link session…"
    override val qrLoginStageWaiting = "Waiting for approval…"
    override val qrLoginStageTransferring = "Receiving encrypted archive…"
    override val qrLoginStageImporting = "Decrypting profile and chats…"
    override val qrLoginStageDone = "Done"
    override val qrLoginStageRetrying = "Retrying session transfer…"
    override val qrLoginCancelledTitle = "Session Cancelled"
    override val qrLoginCancelledSubtitle = "The primary device rejected the login or the session expired."
    override val qrLoginFailedTitle = "Session Transfer Failed"
    override val qrLoginFailedSubtitle = "Could not complete account transfer. Tap below to try signing in again."
    override val qrLoginRetryButton = "Retry Sign-In"
    override val qrLoginErrorOffline = "Server unreachable — check your connection"

    override val burnWarningTitle = "Delete account forever"
    override val burnWarningBody =
        "This permanently erases your keys, server passport, handle, and local encrypted database."
}
