import { i18nStore } from '../../core/i18n/i18nStore';

export interface AuthStrings {
  // Legacy / existing keys (kept for backward compatibility)
  tagline: string;
  feat1Title: string; feat1Sub: string;
  feat2Title: string; feat2Sub: string;
  feat3Title: string; feat3Sub: string;
  createCta: string;
  restoreCta: string;
  createTitle: string;
  step1: string; step2: string; step3: string; step4: string;
  generateKeys: string;
  generating: string;
  toBackup: string;
  namePlaceholder: string;
  backupTitle: string;
  backupWarning: string;
  copyWords: string;
  wordsCopied: string;
  confirmCta: string;
  quizTitle: string;
  quizDesc: string;
  quizWord: (n: number) => string;
  quizMismatch: string;
  cancel: string;
  confirm: string;
  restoreTitle: string;
  restoreDesc: string;
  wordPlaceholder: string;
  paste: string;
  pasted: string;
  pasteShort: string;
  pasteFail: string;
  restoreFillAll: string;
  restoreInvalidWord: (n: number) => string;
  restoreBadChecksum: string;
  restoreCta2: string;

  // Android-parity keys (AuthStringsRu.kt / AuthStringsEn.kt)
  backContentDescription: string;
  brandTitle: string;
  welcomeHeadline: string;
  welcomeSubtitle: string;
  welcomeStartButton: string;
  welcomeLoginButton: string;

  // Step 0: Handle
  handleStepTitle: string;
  handleStepInputPlaceholder: string;
  handleStepCaption: string;
  handleChecking: string;
  handleAvailable: string;
  handleAvailableOffline: string;
  handleTaken: string;
  handleErrTooShort: string;
  handleErrTooLong: string;
  handleErrWhitespace: string;
  handleErrAtSign: string;
  handleErrForbidden: string;
  handleErrInvalidChar: string;
  handleContinueButton: string;
  handleSkipButton: string;
  handleAlreadyHaveAccount: string;

  // Step 1: Account Password
  passwordStepTitle: string;
  passwordStepDesc: string;
  passwordInputPlaceholder: string;
  passwordConfirmPlaceholder: string;
  passwordShowDesc: string;
  passwordHideDesc: string;
  passwordTooShortError: string;
  passwordWhitespaceError: string;
  passwordMismatchError: string;
  passwordContinueButton: string;
  passwordSkipButton: string;

  // Step 2: Seed Export (24 words)
  seedExportTitle: string;
  seedExportWarning: string;
  seedExportPublicKeyLabel: string;
  seedExportPublicIdCaption: string;
  seedExportWordsHeader: string;
  seedExportDownloadSeed: string;
  seedExportDownloadKey: string;
  seedExportCopyAll: string;
  seedExportCopiedToast: string;
  seedExportSavedFileBadge: string;
  seedExportConfirmCheckbox: string;
  seedExportContinueButton: string;
  seedExportGateHint: string;
  seedExportDefaultFileName: string;
  keyExportDefaultFileName: string;

  // Step 3: 4-Word Quiz
  quizVerifyTitle: string;
  quizSubtitle: string;
  quizPromptPrefix: string;
  quizWrongReshuffled: string;
  quizContinueButton: string;

  // Step 4: App Lock PIN
  appPinStepTitle: string;
  appPinStepConfirmTitle: string;
  appPinStepDesc: string;
  appPinContinueButton: string;
  appPinSkipButton: string;
  appPinMismatchError: string;
  appPinEraseDesc: string;

  // Step 5: Stealth Orb + Offline Sheet
  orbPhaseEntropy: string;
  orbPhaseWords: string;
  orbPhaseKeys: string;
  orbPhasePublicId: string;
  orbPhaseRegister: string;
  orbPhaseComplete: string;
  orbOfflineSheetTitle: string;
  orbOfflineSheetDesc: string;
  orbContinueOfflineButton: string;
  orbRetryButton: string;
  orbServerErrorTitle: string;
  orbEditHandleButton: string;

  // Login screen
  loginTitle: string;
  loginQrHoldPill: string;
  loginQrButtonDesc: string;
  loginIdentifierPlaceholder: string;
  loginLoadKeyButton: string;
  loginPasswordPlaceholder: string;
  loginLookupChecking: string;
  loginLookupFound: string;
  loginLookupNotFound: string;
  loginLookupBurned: string;
  loginLookupOffline: string;
  loginEnterButton: string;
  loginLiteNotice: string;
  loginLiteNotConfiguredError: string;
  loginLiteInvalidError: string;
  loginForgotCredentialsPrompt: string;
  loginRecoverViaSeedAction: string;

  // Seed Recovery screen (24 words)
  loginSeedTitle: string;
  loginSeedHonestDesc: string;
  loginSeedPastePlaceholder: string;
  loginSeedPasteFromClipboard: string;
  loginSeedImportFile: string;
  loginSeedSlotPrefix: string;
  loginSeedInvalidError: string;
  loginSeedEnterButton: string;

  // QR Login
  qrLoginScanCaption: string;
  qrLoginStageInit: string;
  qrLoginStageWaiting: string;
  qrLoginStageTransferring: string;
  qrLoginStageImporting: string;
  qrLoginStageDone: string;
  qrLoginStageRetrying: string;
  qrLoginCancelledTitle: string;
  qrLoginCancelledSubtitle: string;
  qrLoginFailedTitle: string;
  qrLoginFailedSubtitle: string;
  qrLoginRetryButton: string;
  qrLoginErrorOffline: string;

  // Burn warning
  burnWarningTitle: string;
  burnWarningBody: string;

  // Companion screen aliases (WelcomeScreen, LoginScreen, RestoreAccountScreen)
  getStarted: string;
  signIn: string;
  loginErrLiteNotConfigured: string;
  loginErrBurned: string;
  loginErrOffline: string;
  loginErrInvalid: string;
  loginKeyInvalidFile: string;
  loginKeyLoaded: string;
  loginLoadKeyFile: string;
  loginShowPassword: string;
  loginHidePassword: string;
  loginSubmit: string;
  loginErrFill: string;
  loginSubmitting: string;
  loginIdentifierLabel: string;
  loginPasswordLabel: string;
  loginLiteNote: string;
  loginForgotPrompt: string;
  loginSeedCta: string;
  importFail: string;
  restoreRestoring: string;
  restoreBurned: string;
  importTxt: string;
  clearAll: string;
}

const RU: AuthStrings = {
  tagline: 'Zero-Knowledge Blind Relay Messenger',
  feat1Title: '100% анонимность', feat1Sub: 'Без привязки к SIM-картам, email или паспортам',
  feat2Title: 'Слепой релей', feat2Sub: 'Сервер видит только зашифрованные конверты',
  feat3Title: 'Квантовая защита', feat3Sub: '12 слов BIP-39 + криптография Ed25519 & ML-DSA',
  createCta: 'Создать анонимную личность',
  restoreCta: 'Войти по Seed-фразе (12 слов)',
  createTitle: 'Создание личности',
  step1: '1. Генерация 12 слов BIP-39 энтропии',
  step2: '2. Деривация мастер-ключа Ed25519',
  step3: '3. Пост-квантовый отпечаток ML-DSA-87',
  step4: '4. Анонимный ID сформирован локально',
  generateKeys: 'Сгенерировать ключи',
  generating: 'Генерация ключей...',
  toBackup: 'Перейти к резервной фразе',
  namePlaceholder: 'GhostWalker',
  backupTitle: 'Резервная копия (12 слов)',
  backupWarning: 'Никому не показывайте эти 12 слов. При потере фразы восстановить доступ к аккаунту невозможно.',
  copyWords: 'Скопировать 12 слов',
  wordsCopied: '12 слов скопированы в буфер обмена',
  confirmCta: 'Я записал, проверить и войти',
  quizTitle: 'Проверка памяти',
  quizDesc: 'Введите 3-е и 7-е слово вашей seed-фразы, чтобы подтвердить сохранение.',
  quizWord: (n) => `Слово #${n}`,
  quizMismatch: 'Слова не совпадают. Проверьте 3-е и 7-е слово.',
  cancel: 'Отмена',
  confirm: 'Подтвердить',
  restoreTitle: 'Восстановление (12 слов)',
  restoreDesc: 'Введите 12 слов мнемоники BIP-39 по порядку или вставьте всю фразу из буфера.',
  wordPlaceholder: 'слово',
  paste: 'Вставить фразу',
  pasted: 'Вставлено 12 слов мнемоники',
  pasteShort: 'В буфере меньше 12 слов',
  pasteFail: 'Вставьте фразу прямо в первый слот (Ctrl+V)',
  restoreFillAll: 'Заполните все 12 слов seed-фразы',
  restoreInvalidWord: (n) => `Слово #${n} не из словаря BIP-39`,
  restoreBadChecksum: 'Неверная контрольная сумма seed-фразы',
  restoreCta2: 'Восстановить доступ',

  // Android-parity strings
  backContentDescription: 'Назад',
  brandTitle: 'AnonGram',
  welcomeHeadline: 'AnonGram',
  welcomeSubtitle: 'Мессенджер нового уровня',
  welcomeStartButton: 'Начать',
  welcomeLoginButton: 'Войти',

  handleStepTitle: 'Придумайте никнейм',
  handleStepInputPlaceholder: '@никнейм',
  handleStepCaption: 'Необязательно — можно пропустить и общаться по публичному ключу',
  handleChecking: 'Проверяем на сервере…',
  handleAvailable: 'Никнейм свободен',
  handleAvailableOffline: 'Проверим в сети при синхронизации',
  handleTaken: 'Этот никнейм уже занят',
  handleErrTooShort: 'Минимум 2 символа',
  handleErrTooLong: 'Максимум 32 символа',
  handleErrWhitespace: 'Пробелы и переносы строк запрещены',
  handleErrAtSign: 'Символ @ допустим только в самом начале',
  handleErrForbidden: 'Недопустимые невидимые символы',
  handleErrInvalidChar: 'Допустимы буквы любого языка, цифры и _',
  handleContinueButton: 'Продолжить',
  handleSkipButton: 'Пропустить',
  handleAlreadyHaveAccount: 'Уже есть аккаунт? Войти',

  passwordStepTitle: 'Пароль аккаунта',
  passwordStepDesc:
    'Позволит войти по нику или публичному ключу без 24 слов. Используйте цифры, символы или любой язык (без пробелов).',
  passwordInputPlaceholder: 'Пароль (от 6 символов)',
  passwordConfirmPlaceholder: 'Повторите пароль',
  passwordShowDesc: 'Показать пароль',
  passwordHideDesc: 'Скрыть пароль',
  passwordTooShortError: 'Требуется минимум 6 символов',
  passwordWhitespaceError: 'Пробелы запрещены',
  passwordMismatchError: 'Пароли не совпадают',
  passwordContinueButton: 'Продолжить',
  passwordSkipButton: 'Пропустить',

  seedExportTitle: 'Ваша секретная фраза',
  seedExportWarning:
    'Никому не показывайте эти 24 слова. Сохраните файлы или сделайте скриншот — без фразы полный доступ к чатам не восстановить.',
  seedExportPublicKeyLabel: 'Ваш Public ID',
  seedExportPublicIdCaption:
    'Публичный ID — ваш открытый адрес в сети AnonGram. Его можно безопасно передавать для поиска и переписки.',
  seedExportWordsHeader: '24 секретных слова',
  seedExportDownloadSeed: 'Скачать фразу (.txt)',
  seedExportDownloadKey: 'Скачать ключ (.txt)',
  seedExportCopyAll: 'Скопировать',
  seedExportCopiedToast: 'Скопировано в буфер обмена',
  seedExportSavedFileBadge: 'Сохранено',
  seedExportConfirmCheckbox: 'Я сохранил / сделал скриншот',
  seedExportContinueButton: 'Продолжить',
  seedExportGateHint: 'Скачайте оба файла или отметьте подтверждение',
  seedExportDefaultFileName: 'anongram-seed.txt',
  keyExportDefaultFileName: 'anongram-key.txt',

  quizVerifyTitle: 'Проверка резервной копии',
  quizSubtitle: 'Выберите 4 указанных слова из вашей фразы, чтобы двигаться дальше.',
  quizPromptPrefix: 'Слово №',
  quizWrongReshuffled: 'Ошибка — выбраны новые позиции, сверьтесь со своей записью.',
  quizContinueButton: 'Продолжить',

  appPinStepTitle: 'ПИН-код приложения',
  appPinStepConfirmTitle: 'Повторите ПИН-код',
  appPinStepDesc:
    'Защитит локальный вход в AnonGram на этом устройстве. Можно пропустить и настроить позже.',
  appPinContinueButton: 'Установить и создать',
  appPinSkipButton: 'Пропустить',
  appPinMismatchError: 'ПИН-коды не совпадают, попробуйте снова',
  appPinEraseDesc: 'Удалить цифру',

  orbPhaseEntropy: 'Собираем энтропию…',
  orbPhaseWords: 'Запечатываем ключи доступа…',
  orbPhaseKeys: 'Вычисляем Ed25519 + ML-DSA-87…',
  orbPhasePublicId: 'Хэшируем уникальный Public ID…',
  orbPhaseRegister: 'Регистрация в сети…',
  orbPhaseComplete: 'Аккаунт создан',
  orbOfflineSheetTitle: 'Регистрация офлайн',
  orbOfflineSheetDesc:
    'Нет связи с сервером. Уникальный криптографический ключ уже готов — вы можете продолжить локально, а при появлении интернета аккаунт синхронизируется автоматически.',
  orbContinueOfflineButton: 'Продолжить локально',
  orbRetryButton: 'Попробовать снова',
  orbServerErrorTitle: 'Никнейм занят или отклонён',
  orbEditHandleButton: 'Изменить никнейм',

  loginTitle: 'Вход',
  loginQrHoldPill: 'Войти через QR',
  loginQrButtonDesc: 'Войти через QR с другого устройства',
  loginIdentifierPlaceholder: 'Никнейм или публичный ключ',
  loginLoadKeyButton: 'Загрузить',
  loginPasswordPlaceholder: 'Пароль',
  loginLookupChecking: 'Проверяем аккаунт на сервере…',
  loginLookupFound: 'Аккаунт найден в сети',
  loginLookupNotFound: 'Аккаунт с таким логином не найден',
  loginLookupBurned: 'Этот аккаунт был удалён навсегда',
  loginLookupOffline: 'Сервер недоступен — вход возможен по 24 словам',
  loginEnterButton: 'Войти',
  loginLiteNotice: 'Вход по паролю открывает пустой профиль без истории переписок.',
  loginLiteNotConfiguredError: 'Для этого аккаунта пароль не задавался — войдите по 24 словам или QR',
  loginLiteInvalidError: 'Неверный логин или пароль',
  loginForgotCredentialsPrompt: 'Забыли логин или пароль?',
  loginRecoverViaSeedAction: 'Войти по сид-фразе',

  loginSeedTitle: 'Восстановление по фразе',
  loginSeedHonestDesc:
    'Без 24 секретных слов восстановить аккаунт невозможно. Введите английскую сид-фразу или загрузите файл.',
  loginSeedPastePlaceholder: 'Введите или вставьте 24 слова…',
  loginSeedPasteFromClipboard: 'Вставить',
  loginSeedImportFile: 'Файл .txt',
  loginSeedSlotPrefix: '#',
  loginSeedInvalidError: 'Проверьте все 24 слова и контрольную сумму BIP-39',
  loginSeedEnterButton: 'Восстановить и войти',

  qrLoginScanCaption: 'Отсканируйте с мастер-устройства',
  qrLoginStageInit: 'Создаём защищённую сессию…',
  qrLoginStageWaiting: 'Ожидаем подтверждения…',
  qrLoginStageTransferring: 'Получаем зашифрованный архив…',
  qrLoginStageImporting: 'Расшифровываем профиль и чаты…',
  qrLoginStageDone: 'Готово',
  qrLoginStageRetrying: 'Повторяем передачу сессии…',
  qrLoginCancelledTitle: 'Сессия отменена',
  qrLoginCancelledSubtitle: 'Основное устройство отклонило вход или время сессии истекло.',
  qrLoginFailedTitle: 'Ошибка передачи сессии',
  qrLoginFailedSubtitle: 'Не удалось завершить перенос данных. Нажмите кнопку ниже для повторной попытки входа.',
  qrLoginRetryButton: 'Повторить попытку входа',
  qrLoginErrorOffline: 'Нет связи с сервером — проверьте интернет',

  burnWarningTitle: 'Удалить аккаунт навсегда',
  burnWarningBody:
    'Это действие необратимо удалит ключи, паспорт на сервере, никнейм и всю локальную базу чатов.',

  getStarted: 'Начать',
  signIn: 'Войти',
  loginErrLiteNotConfigured: 'Для этого аккаунта пароль не задавался — войдите по 24 словам или QR',
  loginErrBurned: 'Этот аккаунт был удалён навсегда',
  loginErrOffline: 'Сервер недоступен — вход возможен по 24 словам',
  loginErrInvalid: 'Неверный логин или пароль',
  loginKeyInvalidFile: 'Не удалось прочитать ключ из файла',
  loginKeyLoaded: 'Ключ загружен из файла',
  loginLoadKeyFile: 'Загрузить ключ (.txt)',
  loginShowPassword: 'Показать пароль',
  loginHidePassword: 'Скрыть пароль',
  loginSubmit: 'Войти',
  loginErrFill: 'Введите никнейм или публичный ключ и пароль',
  loginSubmitting: 'Вход…',
  loginIdentifierLabel: 'Никнейм или публичный ключ',
  loginPasswordLabel: 'Пароль',
  loginLiteNote: 'Вход по паролю открывает пустой профиль без истории переписок.',
  loginForgotPrompt: 'Забыли логин или пароль?',
  loginSeedCta: 'Войти по сид-фразе',
  importFail: 'Не удалось прочитать файл фразы',
  restoreRestoring: 'Восстановление…',
  restoreBurned: 'Этот аккаунт был удалён навсегда',
  importTxt: 'Файл .txt',
  clearAll: 'Очистить',
};

const EN: AuthStrings = {
  tagline: 'Zero-Knowledge Blind Relay Messenger',
  feat1Title: '100% anonymity', feat1Sub: 'No SIM cards, email or passports required',
  feat2Title: 'Blind relay', feat2Sub: 'The server only sees encrypted envelopes',
  feat3Title: 'Quantum protection', feat3Sub: '12 BIP-39 words + Ed25519 & ML-DSA cryptography',
  createCta: 'Create anonymous identity',
  restoreCta: 'Sign in with Seed phrase (12 words)',
  createTitle: 'Create identity',
  step1: '1. Generating 12 BIP-39 entropy words',
  step2: '2. Deriving Ed25519 master key',
  step3: '3. Post-quantum ML-DSA-87 fingerprint',
  step4: '4. Anonymous ID generated locally',
  generateKeys: 'Generate keys',
  generating: 'Generating keys...',
  toBackup: 'Go to backup phrase',
  namePlaceholder: 'GhostWalker',
  backupTitle: 'Backup (12 words)',
  backupWarning: 'Never show these 12 words to anyone. If the phrase is lost, the account cannot be recovered.',
  copyWords: 'Copy 12 words',
  wordsCopied: '12 words copied to clipboard',
  confirmCta: 'I wrote it down, verify and sign in',
  quizTitle: 'Memory check',
  quizDesc: 'Enter the 3rd and 7th word of your seed phrase to confirm you saved it.',
  quizWord: (n) => `Word #${n}`,
  quizMismatch: 'Words do not match. Check the 3rd and 7th word.',
  cancel: 'Cancel',
  confirm: 'Confirm',
  restoreTitle: 'Restore (12 words)',
  restoreDesc: 'Enter the 12 BIP-39 mnemonic words in order or paste the whole phrase from the clipboard.',
  wordPlaceholder: 'word',
  paste: 'Paste phrase',
  pasted: '12 mnemonic words pasted',
  pasteShort: 'Clipboard has fewer than 12 words',
  pasteFail: 'Paste the phrase directly into the first slot (Ctrl+V)',
  restoreFillAll: 'Fill in all 12 seed phrase words',
  restoreInvalidWord: (n) => `Word #${n} is not in the BIP-39 wordlist`,
  restoreBadChecksum: 'Invalid seed phrase checksum',
  restoreCta2: 'Restore access',

  // Android-parity strings
  backContentDescription: 'Back',
  brandTitle: 'AnonGram',
  welcomeHeadline: 'AnonGram',
  welcomeSubtitle: 'Next-generation messenger',
  welcomeStartButton: 'Get Started',
  welcomeLoginButton: 'Sign In',

  handleStepTitle: 'Choose a handle',
  handleStepInputPlaceholder: '@handle',
  handleStepCaption: 'Optional — you can skip this and use your public key instead',
  handleChecking: 'Checking on server…',
  handleAvailable: 'Handle is available',
  handleAvailableOffline: 'Will verify online during sync',
  handleTaken: 'This handle is already taken',
  handleErrTooShort: 'Minimum 2 characters',
  handleErrTooLong: 'Maximum 32 characters',
  handleErrWhitespace: 'Spaces and line breaks are not allowed',
  handleErrAtSign: 'The @ sign is only allowed at the beginning',
  handleErrForbidden: 'Invisible or control characters are not allowed',
  handleErrInvalidChar: 'Use letters from any script, digits, or _',
  handleContinueButton: 'Continue',
  handleSkipButton: 'Skip',
  handleAlreadyHaveAccount: 'Already have an account? Sign In',

  passwordStepTitle: 'Account password',
  passwordStepDesc:
    'Lets you sign in using your handle or public key without your 24 words. Any digits, symbols, or script (no spaces).',
  passwordInputPlaceholder: 'Password (6+ chars)',
  passwordConfirmPlaceholder: 'Confirm password',
  passwordShowDesc: 'Show password',
  passwordHideDesc: 'Hide password',
  passwordTooShortError: 'Requires at least 6 characters',
  passwordWhitespaceError: 'Spaces are not allowed',
  passwordMismatchError: 'Passwords do not match',
  passwordContinueButton: 'Continue',
  passwordSkipButton: 'Skip',

  seedExportTitle: 'Your secret phrase',
  seedExportWarning:
    'Never share these 24 words with anyone. Download both files or take a screenshot — full chat access cannot be restored without them.',
  seedExportPublicKeyLabel: 'Your Public ID',
  seedExportPublicIdCaption:
    'Public ID is your open network address in AnonGram. You can safely share it so others can find and message you.',
  seedExportWordsHeader: '24 secret words',
  seedExportDownloadSeed: 'Download phrase (.txt)',
  seedExportDownloadKey: 'Download key (.txt)',
  seedExportCopyAll: 'Copy',
  seedExportCopiedToast: 'Copied to clipboard',
  seedExportSavedFileBadge: 'Saved',
  seedExportConfirmCheckbox: 'I saved it / took a screenshot',
  seedExportContinueButton: 'Continue',
  seedExportGateHint: 'Download both files or confirm above',
  seedExportDefaultFileName: 'anongram-seed.txt',
  keyExportDefaultFileName: 'anongram-key.txt',

  quizVerifyTitle: 'Verify your backup',
  quizSubtitle: 'Pick the 4 matching words from your phrase to continue.',
  quizPromptPrefix: 'Word #',
  quizWrongReshuffled: 'Incorrect word — new positions picked, please double check.',
  quizContinueButton: 'Continue',

  appPinStepTitle: 'App lock PIN',
  appPinStepConfirmTitle: 'Confirm PIN',
  appPinStepDesc:
    'Protects local access to AnonGram on this device. You can skip and enable it later in Settings.',
  appPinContinueButton: 'Set PIN & Create',
  appPinSkipButton: 'Skip',
  appPinMismatchError: 'PINs do not match, please try again',
  appPinEraseDesc: 'Delete digit',

  orbPhaseEntropy: 'Gathering entropy…',
  orbPhaseWords: 'Sealing master keys…',
  orbPhaseKeys: 'Computing Ed25519 + ML-DSA-87…',
  orbPhasePublicId: 'Hashing unique Public ID…',
  orbPhaseRegister: 'Registering on network…',
  orbPhaseComplete: 'Account ready',
  orbOfflineSheetTitle: 'Offline registration',
  orbOfflineSheetDesc:
    'Unable to reach the server right now. Your cryptographic identity is ready locally and will sync automatically when you are back online.',
  orbContinueOfflineButton: 'Continue locally',
  orbRetryButton: 'Try again',
  orbServerErrorTitle: 'Handle conflict or rejected',
  orbEditHandleButton: 'Change handle',

  loginTitle: 'Sign In',
  loginQrHoldPill: 'Sign in with QR',
  loginQrButtonDesc: 'Sign in with QR from another device',
  loginIdentifierPlaceholder: 'Handle or Public Key',
  loginLoadKeyButton: 'Load',
  loginPasswordPlaceholder: 'Password',
  loginLookupChecking: 'Checking account on server…',
  loginLookupFound: 'Account found on network',
  loginLookupNotFound: 'No account found for this login',
  loginLookupBurned: 'This account was permanently deleted',
  loginLookupOffline: 'Server unreachable — sign in with 24 words instead',
  loginEnterButton: 'Sign In',
  loginLiteNotice: 'Password login opens an empty profile without chat history.',
  loginLiteNotConfiguredError: 'No password set on this account — sign in using 24 words or QR',
  loginLiteInvalidError: 'Invalid login or password',
  loginForgotCredentialsPrompt: 'Forgot login or password?',
  loginRecoverViaSeedAction: 'Sign in with seed phrase',

  loginSeedTitle: 'Seed recovery',
  loginSeedHonestDesc:
    'Account recovery without your 24 secret words is impossible. Enter your English phrase or import your key file.',
  loginSeedPastePlaceholder: 'Enter or paste 24 words…',
  loginSeedPasteFromClipboard: 'Paste',
  loginSeedImportFile: 'Import .txt',
  loginSeedSlotPrefix: '#',
  loginSeedInvalidError: 'Check all 24 words and BIP-39 checksum',
  loginSeedEnterButton: 'Restore & Sign In',

  qrLoginScanCaption: 'Scan from your master device',
  qrLoginStageInit: 'Creating secure link session…',
  qrLoginStageWaiting: 'Waiting for approval…',
  qrLoginStageTransferring: 'Receiving encrypted archive…',
  qrLoginStageImporting: 'Decrypting profile and chats…',
  qrLoginStageDone: 'Done',
  qrLoginStageRetrying: 'Retrying session transfer…',
  qrLoginCancelledTitle: 'Session Cancelled',
  qrLoginCancelledSubtitle: 'The primary device rejected the login or the session expired.',
  qrLoginFailedTitle: 'Session Transfer Failed',
  qrLoginFailedSubtitle: 'Could not complete account transfer. Tap below to try signing in again.',
  qrLoginRetryButton: 'Retry Sign-In',
  qrLoginErrorOffline: 'Server unreachable — check your connection',

  burnWarningTitle: 'Delete account forever',
  burnWarningBody:
    'This permanently erases your keys, server passport, handle, and local encrypted database.',

  getStarted: 'Get Started',
  signIn: 'Sign In',
  loginErrLiteNotConfigured: 'No password set on this account — sign in using 24 words or QR',
  loginErrBurned: 'This account was permanently deleted',
  loginErrOffline: 'Server unreachable — sign in with 24 words instead',
  loginErrInvalid: 'Invalid login or password',
  loginKeyInvalidFile: 'Could not read key from file',
  loginKeyLoaded: 'Key loaded from file',
  loginLoadKeyFile: 'Load key (.txt)',
  loginShowPassword: 'Show password',
  loginHidePassword: 'Hide password',
  loginSubmit: 'Sign In',
  loginErrFill: 'Enter handle or public key and password',
  loginSubmitting: 'Signing in…',
  loginIdentifierLabel: 'Handle or Public Key',
  loginPasswordLabel: 'Password',
  loginLiteNote: 'Password login opens an empty profile without chat history.',
  loginForgotPrompt: 'Forgot login or password?',
  loginSeedCta: 'Sign in with seed phrase',
  importFail: 'Failed to read phrase file',
  restoreRestoring: 'Restoring…',
  restoreBurned: 'This account was permanently deleted',
  importTxt: 'Import .txt',
  clearAll: 'Clear',
};

export function authT(): AuthStrings {
  return i18nStore.language === 'ru' ? RU : EN;
}
