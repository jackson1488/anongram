# Project AnonGram Rules & Guidelines

## 1. Сборка (Build & CI)
- **Строго запрещено запускать локальную сборку (`./gradlew`, `gradle`, тяжёлый `cargo`) на компьютере пользователя**.
- Не удалять существующие `.github/workflows/*.yml` — они всегда остаются резервом и основным целевым CI.

- Сборки и тесты выполнять только в GitHub Actions. После коммита и push в main проверить запуск через API.
- После успешной Android-сборки скачать подписанный APK во временный каталог, проверить подпись и версию, затем атомарно заменить `AnonGram.apk` в корне проекта.
- Хранить в рабочем дереве один готовый APK AnonGram — `AnonGram.apk` в корне. После успешной замены удалять прежние APK и временные копии сборки. Не создавать резервные `AnonGram-before-*.apk` и копии с номером версии. Предыдущие сборки доступны в артефактах GitHub Actions, пока действует срок хранения.
- Для release-подписи брать keystore и пароли только из секретов CI, никогда не выводить их в журнал.

### API / Relay
- Поддержка динамической смены адреса сервера в клиенте через подписанный Push (`RotateServerEndpoint`).

## 2. Установка на телефон (Device Deployment via ADB)
- **Если устройство не отображается в `adb devices -l`**:
  - Перезапустить ADB-сервер и проверить mDNS: `adb kill-server && adb start-server && adb mdns services`
  - При обнаружении `_adb-tls-connect._tcp` подключиться напрямую: `adb connect <ip:port>`
- **Никогда не открывать и не запускать приложение автоматически после установки**:
  - Выполнять ТОЛЬКО тихую установку обновления: `adb -s <device> install -r <apk>`
  - **ЗАПРЕЩЕНО** запускать приложение командами `monkey`, `am start` и т.д.
  - Пользователь откроет приложение сам, когда ему будет удобно, чтобы не прерывать текущую работу на телефоне.

## 3. Анонимность (AnonGram Core Protocol)
- Пересылка сообщений ВСЕГДА на 100% анонимна (`forwardedFrom = null`).
- Никаких плашек «Переслано от ...».

## 4. Темы, палитры и обязательная локализация (i18n)
- **Запрещено** хардкодить цвета (`Color(0xFF...)`, `Color.White`, `ObsidianBlack`, `CardDark`, `TextPrimary`, `TextSecondary`, `IslandBackground`, `SurfaceDark`, `Attach*`) в UI-компонентах.
- Для всех экранов, оверлеев, меню (`⋮`), диалогов, плеера и меню вложений всегда использовать [`AnonGramScreenSurface`](file:///home/jackson/anongram/frontend/android/app/src/main/java/com/anongram/app/core/ui/AnonGramScreenSurface.kt) и токены `LocalAnonGramScheme.current.*` (`scheme.background`, `scheme.surface`, `scheme.card`, `scheme.islandBg`, `scheme.islandBorder`, `scheme.textPrimary`, `scheme.textSecondary`, `scheme.textMuted`, `scheme.accent`, `scheme.onAccent`, `scheme.outgoingText`, `scheme.incomingText`, `scheme.divider`), чтобы тема автоматически применялась ко всем тёмным, светлым, Ч/Б и кастомным палитрам.
- **Правило i18n (строго обязательно)**: при **каждом** изменении или добавлении пользовательского текста в интерфейсе (кнопки, заголовки, пункты меню, диалоги, тосты, плейсхолдеры) обязательно сразу обновлять соответствующие словари локализации (RU + EN через `core/i18n/` и модульные `i18n/`-контракты, например `LocalInputStrings.current` / `InputI18n.current`), не оставляя захардкоженных строк в UI.
- **Стиль кнопок и поиска**: все кнопки действий, чипы категорий и поля поиска делать чистыми и закруглёнными/капсульными (`RoundedCornerShape(20.dp–24.dp)` / `CircleShape`).

## 5. Git-дисциплина и изоляция параллельной работы
- Коммиты в этом репозитории оформлять с автором и коммитером `keneshevkairat07 <keneshevkairat07@gmail.com>`. Перед коммитом проверять обе записи. В сообщениях коммитов и в трейлерах не указывать помощников как авторов или соавторов.
- **Строго запрещено** использовать `git add -A` или `git add .` — всегда индексировать (`git add <file1> <file2> ...`) **только свои** изменённые или созданные файлы.
- Над `frontend/web/` ведётся параллельная работа другим агентом: **запрещено** изменять, удалять или добавлять в коммит любые файлы из `frontend/web/`, если пользователь явно об этом не просил.

## 6. Целевая архитектура (ABI)
- Собирать APK **только под `arm64-v8a`** (`abiFilters += listOf("arm64-v8a")` в `frontend/android/app/build.gradle.kts`), не включать `armeabi-v7a`, `x86`, `x86_64` без явного запроса.

## 7. Анимации переходов между экранами (обязательно для всех новых экранов)
- **Запрещено** переключать новые экраны и подэкраны голым `when (route)` без анимаций перехода.
- Для всех новых подэкранов обязательно использовать переиспользуемый контейнер [`AnonGramSubScreenTransitionHost`](file:///home/jackson/anongram/frontend/android/app/src/main/java/com/anongram/app/core/navigation/AnonGramSubScreenTransitionHost.kt) (или единый движок `SettingsNavHost`), который автоматически подключает `PredictiveBackHandler` и все выбранные пользователем стили переходов из `AnimationsSettingsStore` (Spring Swipe, Cupertino Parallax, Scale/Fade, Instant).
- Если подэкран имеет собственный вложенный экран (например, `SecuritySettingsScreen -> PASSCODE_SETTINGS`), обязательно пробрасывать `onInnerScreenActiveChange: (Boolean) -> Unit` в родительский `NavHost`, чтобы жест «Назад» возвращал на предыдущий подэкран, а не в корень настроек.

## 8. Веб-клиент
- Правила веб-клиента живут отдельно: [`frontend/web/AGENTS.md`](frontend/web/AGENTS.md). При работе над `frontend/web/` читать и соблюдать этот файл.
