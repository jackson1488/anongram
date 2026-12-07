package com.anongram.app.features.auth.i18n

object AuthStringsRu : AuthStrings {
    override val backContentDescription = "Назад"
    override val brandTitle = "AnonGram"
    override val welcomeHeadline = "AnonGram"
    override val welcomeSubtitle = "Мессенджер нового уровня"
    override val welcomeStartButton = "Начать"
    override val welcomeLoginButton = "Войти"

    // Регистрация: Никнейм
    override val handleStepTitle = "Придумайте никнейм"
    override val handleStepInputPlaceholder = "@никнейм"
    override val handleStepCaption = "Необязательно — можно пропустить и общаться по публичному ключу"
    override val handleChecking = "Проверяем на сервере…"
    override val handleAvailable = "Никнейм свободен"
    override val handleAvailableOffline = "Проверим в сети при синхронизации"
    override val handleTaken = "Этот никнейм уже занят"
    override val handleErrTooShort = "Минимум 2 символа"
    override val handleErrTooLong = "Максимум 32 символа"
    override val handleErrWhitespace = "Пробелы и переносы строк запрещены"
    override val handleErrAtSign = "Символ @ допустим только в самом начале"
    override val handleErrForbidden = "Недопустимые невидимые символы"
    override val handleErrInvalidChar = "Допустимы буквы любого языка, цифры и _"
    override val handleContinueButton = "Продолжить"
    override val handleSkipButton = "Пропустить"
    override val handleAlreadyHaveAccount = "Уже есть аккаунт? Войти"

    // Регистрация: Пароль аккаунта (минимум 6 символов, любой язык, без пробелов)
    override val passwordStepTitle = "Пароль аккаунта"
    override val passwordStepDesc =
        "Позволит войти по нику или публичному ключу без 24 слов. Используйте цифры, символы или любой язык (без пробелов)."
    override val passwordInputPlaceholder = "Пароль (от 6 символов)"
    override val passwordConfirmPlaceholder = "Повторите пароль"
    override val passwordShowDesc = "Показать пароль"
    override val passwordHideDesc = "Скрыть пароль"
    override val passwordTooShortError = "Требуется минимум 6 символов"
    override val passwordWhitespaceError = "Пробелы запрещены"
    override val passwordMismatchError = "Пароли не совпадают"
    override val passwordContinueButton = "Продолжить"
    override val passwordSkipButton = "Пропустить"

    // Регистрация: Сид-фраза (всегда EN BIP-39)
    override val seedExportTitle = "Ваша секретная фраза"
    override val seedExportWarning =
        "Никому не показывайте эти 24 слова. Сохраните файлы или сделайте скриншот — без фразы полный доступ к чатам не восстановить."
    override val seedExportPublicKeyLabel = "Ваш Public ID"
    override val seedExportPublicIdCaption =
        "Публичный ID — ваш открытый адрес в сети AnonGram. Его можно безопасно передавать для поиска и переписки."
    override val seedExportWordsHeader = "24 секретных слова"
    override val devSkipCornerButton = "Пропустить (Dev)"
    override val seedExportDownloadSeed = "Скачать фразу (.txt)"
    override val seedExportDownloadKey = "Скачать ключ (.txt)"
    override val seedExportCopyAll = "Скопировать"
    override val seedExportCopiedToast = "Скопировано в буфер обмена"
    override val seedExportSavedFileBadge = "Сохранено"
    override val seedExportConfirmCheckbox = "Я сохранил / сделал скриншот"
    override val seedExportContinueButton = "Продолжить"
    override val seedExportGateHint = "Скачайте оба файла или отметьте подтверждение"
    override val seedExportDefaultFileName = "anongram-seed.anongram-seed.txt"
    override val keyExportDefaultFileName = "anongram-key.anongram-key.txt"

    // Регистрация: Проверка 4 слов
    override val quizTitle = "Проверка резервной копии"
    override val quizSubtitle = "Выберите 4 указанных слова из вашей фразы, чтобы двигаться дальше."
    override val quizPromptPrefix = "Слово №"
    override val quizWrongReshuffled = "Ошибка — выбраны новые позиции, сверьтесь со своей записью."
    override val quizContinueButton = "Продолжить"

    // Регистрация: ПИН-код защиты приложения перед Орбом
    override val appPinStepTitle = "ПИН-код приложения"
    override val appPinStepConfirmTitle = "Повторите ПИН-код"
    override val appPinStepDesc =
        "Защитит локальный вход в AnonGram на этом телефоне. Можно пропустить и настроить позже."
    override val appPinContinueButton = "Установить и создать"
    override val appPinSkipButton = "Пропустить"
    override val appPinMismatchError = "ПИН-коды не совпадают, попробуйте снова"
    override val appPinEraseDesc = "Удалить цифру"

    // Регистрация: Финальный Стелс-Орб + Офлайн шторка
    override val orbPhaseEntropy = "Собираем энтропию…"
    override val orbPhaseWords = "Запечатываем ключи доступа…"
    override val orbPhaseKeys = "Вычисляем Ed25519 + ML-DSA-87…"
    override val orbPhasePublicId = "Хэшируем уникальный Public ID…"
    override val orbPhaseRegister = "Регистрация в сети…"
    override val orbPhaseComplete = "Аккаунт создан"
    override val orbOfflineSheetTitle = "Регистрация офлайн"
    override val orbOfflineSheetDesc =
        "Нет связи с сервером. Уникальный криптографический ключ уже готов — вы можете продолжить локально, а при появлении интернета аккаунт синхронизируется автоматически."
    override val orbContinueOfflineButton = "Продолжить локально"
    override val orbRetryButton = "Попробовать снова"
    override val orbServerErrorTitle = "Никнейм занят или отклонён"
    override val orbEditHandleButton = "Изменить никнейм"

    // Вход в аккаунт
    override val loginTitle = "Вход"
    override val loginQrHoldPill = "Войти через QR"
    override val loginQrButtonDesc = "Войти через QR с другого устройства"
    override val loginIdentifierPlaceholder = "Никнейм или публичный ключ"
    override val loginLoadKeyButton = "Загрузить"
    override val loginPasswordPlaceholder = "Пароль"
    override val loginLookupChecking = "Проверяем аккаунт на сервере…"
    override val loginLookupFound = "Аккаунт найден в сети"
    override val loginLookupNotFound = "Аккаунт с таким логином не найден"
    override val loginLookupBurned = "Этот аккаунт был удалён навсегда"
    override val loginLookupOffline = "Сервер недоступен — вход возможен по 24 словам"
    override val loginEnterButton = "Войти"
    override val loginLiteNotice = "Вход по паролю открывает пустой профиль без истории переписок."
    override val loginLiteNotConfiguredError = "Для этого аккаунта пароль не задавался — войдите по 24 словам или QR"
    override val loginLiteInvalidError = "Неверный логин или пароль"
    override val loginForgotCredentialsPrompt = "Забыли логин или пароль?"
    override val loginRecoverViaSeedAction = "Войти по сид-фразе"

    // Вход по 24 словам
    override val loginSeedTitle = "Восстановление по фразе"
    override val loginSeedHonestDesc =
        "Без 24 секретных слов восстановить аккаунт невозможно. Введите английскую сид-фразу или загрузите файл."
    override val loginSeedPastePlaceholder = "Введите или вставьте 24 слова…"
    override val loginSeedPasteFromClipboard = "Вставить"
    override val loginSeedImportFile = "Файл .txt"
    override val loginSeedSlotPrefix = "#"
    override val loginSeedInvalidError = "Проверьте все 24 слова и контрольную сумму BIP-39"
    override val loginSeedEnterButton = "Восстановить и войти"

    // Вход через QR
    override val qrLoginScanCaption = "Отсканируйте с мастер-устройства"
    override val qrLoginStageInit = "Создаём защищённую сессию…"
    override val qrLoginStageWaiting = "Ожидаем подтверждения…"
    override val qrLoginStageTransferring = "Получаем зашифрованный архив…"
    override val qrLoginStageImporting = "Расшифровываем профиль и чаты…"
    override val qrLoginStageDone = "Готово"
    override val qrLoginStageRetrying = "Повторяем передачу сессии…"
    override val qrLoginCancelledTitle = "Сессия отменена"
    override val qrLoginCancelledSubtitle = "Основное устройство отклонило вход или время сессии истекло."
    override val qrLoginFailedTitle = "Ошибка передачи сессии"
    override val qrLoginFailedSubtitle = "Не удалось завершить перенос данных. Нажмите кнопку ниже для повторной попытки входа."
    override val qrLoginRetryButton = "Повторить попытку входа"
    override val qrLoginErrorOffline = "Нет связи с сервером — проверьте интернет"

    override val burnWarningTitle = "Удалить аккаунт навсегда"
    override val burnWarningBody =
        "Это действие необратимо удалит ключи, паспорт на сервере, никнейм и всю локальную базу чатов."
}
