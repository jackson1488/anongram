# Журнал изменений модуля Auth (AnonGram)

Модуль авторизации и мультидевайсной привязки переведён на строгую 24-словную архитектуру BIP-39 (RU + EN), Unicode-никнеймы, облегчённый вход `(Public Key + Пароль)` и E2EE QR-перенос устройств.

## Ключевые файлы

### Domain (`features/auth/domain/`)
- `model/SeedPhrase.kt` — модель строго 24 слов BIP-39 (`SeedLanguage.RU` / `SeedLanguage.EN`).
- `model/UserIdentity.kt` — модель личности с поддержкой `DeviceRole` (`MASTER` / `LINKED`), `handle`, `deviceIdHex`, `mldsaVkBase64`.
- `model/AuthState.kt` — состояния `Loading`, `Unauthenticated`, `Authenticated`.
- `validation/UnicodeHandleValidator.kt` — валидатор Unicode-никнеймов (`2..32` code points, NFC + lowercase, запрет пробелов/zero-width/bidi).
- `repository/IAuthRepository.kt` — контракт регистрации, проверки handle, lite-восстановления, QR-логина и burn-удаления.

### Data (`features/auth/data/`)
- `crypto/Bip39DictionaryRuEn.kt` — словари 2048 EN + 2048 RU (`bip39_ru.txt`), 256-битная генерация и строгая проверка 8-битной SHA-256 контрольной суммы, случайная выборка 4 индексов квиза.
- `crypto/Bip39WordList.kt` — обратно-совместимый фасад поиска и проверки слов.
- `crypto/NativeAuthBridgeAdapter.kt` — безопасный адаптер к опциональным JNI-методам `NativeCryptoBridge`.
- `crypto/KeyGenerator.kt` — деривация PBKDF2-HMAC-SHA512, RFC 8032 Ed25519 (генерация, подпись, верификация), `deriveLiteRecoveryTokenHex` (PBKDF2-HMAC-SHA256, 60 000 итераций).
- `crypto/KeyExportManager.kt` — экспорт и разбор `.anongram-seed.txt` и `.anongram-key.txt`.
- `crypto/KeystoreVault.kt` — аппаратное AES-256-GCM хранилище (StrongBox -> TEE, без raw-Base64 отката).
- `remote/ServerConfigStore.kt` — конфигурация `https://api.anongram.kairat.engineer` и подписанная ротация с защитой от отката версий.
- `remote/AuthRemoteApi.kt` — HTTP-клиент REST API регистрации, проверки handle, lite-восстановления и device-link.
- `wipe/AccountWipeManager.kt` — локальная очистка (`wipeDeviceLocally`) и необратимое удаление (`burnAccountForever`).
- `transfer/DeviceTransferManager.kt` — `DeviceLinkCoordinator`, `DeviceTransferArchive` (`forwardedFrom = null`), `TransferCipher` и `MultiDeviceEnvelopeHelper` (`1x CEK + Nx wrappedCek`).
- `repository/AuthRepositoryImpl.kt` — реализация `IAuthRepository`.

### i18n (`features/auth/i18n/`)
- `AuthI18n.kt`, `AuthStringsRu.kt`, `AuthStringsEn.kt` — полная RU/EN локализация всех экранов.

### UI (`features/auth/ui/`)
- `components/AuthUiComponents.kt` — `KineticAnimatedText`, `WelcomeBrandLogo`, `QrCornerActionButton`, `CleanLoginQrCard` (ZXing QR без перекрытия центра), капсульные кнопки.
- `welcome/WelcomeScreen.kt` — экран приветствия с кинетической типографикой.
- `registration/` — `RegHandleStepScreen.kt`, `RegPasswordStepScreen.kt`, `RegSeedLangStepScreen.kt`, `RegOrbCreationScreen.kt` (10.5s `ShieldOrbView`), `RegSeedExportScreen.kt` (без `FLAG_SECURE`, экспорт `.txt`), `RegRandomConfirmScreen.kt` (4 случайных индекса).
- `login/` — `LoginScreen.kt` (24 слова RU/EN + Public Key + Пароль), `QrLoginScreen.kt`.
- `state/AuthViewModel.kt`, `navigation/AuthNavGraph.kt`.
