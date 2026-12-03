# Project AnonGram Rules & Guidelines

## 1. Сборка (Build & CI)
- **Строго запрещено запускать локальную сборку (`./gradlew`, `gradle`, тяжёлый `cargo`) на компьютере пользователя**.
- Не удалять существующие `.github/workflows/*.yml` — они всегда остаются резервом и основным целевым CI.

### 1.1 Временный сборочный сервер (ТОЛЬКО до 23 декабря 2026 включительно)
> **Календарное правило самоочистки:**
> - **Пока дата ≤ 23 декабря 2026**: все сборки Android APK, Rust (`cargo test`, `cargo-ndk`, серверные бинарники) и `gradle testDebugUnitTest` выполняются на выделенном сборочном сервере **`45.76.82.121`** (Ubuntu 24.04, 6 vCPU, 58 GiB RAM) вместо ожидания GitHub Actions.
> - **Как только календарная дата > 23 декабря 2026 (с 24 декабря 2026 и далее)**: сервер `45.76.82.121` считается отключённым! Агент ОБЯЗАН **удалить весь этот подраздел `1.1`** из `AGENTS.md` и полностью вернуться на **родной GitHub Actions Cloud CI**:
>   1. `git commit` и `git push origin main`
>   2. Мониторинг запуска через GitHub Actions API
>   3. Скачивание артефакта APK из Cloud CI

- **Подключение по SSH (до 23.12.2026):**
  `ssh -i /home/jackson/anixsart/server-access/id_ed25519 -o IdentitiesOnly=yes root@45.76.82.121`
- **Синхронизация кода (`rsync`):**
  `rsync -avz --exclude='.git' --exclude='target' --exclude='node_modules' --exclude='.gradle' --exclude='build' --exclude='frontend/android/local.properties' --exclude='AnonGram.apk' -e "ssh -i /home/jackson/anixsart/server-access/id_ed25519 -o IdentitiesOnly=yes" /home/jackson/anongram/ root@45.76.82.121:/root/builds/anongram/`
- **Перед тяжёлыми сборками (`Gradle`, `Rust`, `NDK/C++`)** освобождать RAM от загруженных моделей Ollama:
  `for m in $(ollama ps 2>/dev/null | awk 'NR>1{print $1}'); do ollama stop "$m" || true; done`
- Использовать живой `Gradle daemon` (НЕ передавать `--no-daemon`), затем скачивать готовый `.apk` в `/home/jackson/anongram/AnonGram.apk` по `scp`.
- НЕ удалять и НЕ ломать сервисы на `45.76.82.121` (`ollama`, `ollama-openai-proxy`, `opencode-web`, `caddy`) и правила UFW.
- Для release-подписи брать keystore/пароли только из секретов (никогда не выводить пароли в stdout).

### 1.2 Постоянный боевой сервер API / Relay (НЕ временный, после 23.12 сохраняется)
- **Адрес API / WebSocket:** `https://api.anongram.kairat.engineer` / `wss://api.anongram.kairat.engineer/ws` (VPS `92.5.68.189`, Caddy TLS -> `127.0.0.1:8080`, `ubuntu@92.5.68.189`, ключ `server_access/anongram_server_access/ssh-key-2026-11-21.key`).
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
- **Строго запрещено** использовать `git add -A` или `git add .` — всегда индексировать (`git add <file1> <file2> ...`) **только свои** изменённые или созданные файлы.
- Над `frontend/web/` ведётся параллельная работа другим агентом: **запрещено** изменять, удалять или добавлять в коммит любые файлы из `frontend/web/`, если пользователь явно об этом не просил.

## 6. Целевая архитектура (ABI)
- Собирать APK **только под `arm64-v8a`** (`abiFilters += listOf("arm64-v8a")` в `frontend/android/app/build.gradle.kts`), не включать `armeabi-v7a`, `x86`, `x86_64` без явного запроса.

## 7. Анимации переходов между экранами (обязательно для всех новых экранов)
- **Запрещено** переключать новые экраны и подэкраны голым `when (route)` без анимаций перехода.
- Для всех новых подэкранов обязательно использовать переиспользуемый контейнер [`AnonGramSubScreenTransitionHost`](file:///home/jackson/anongram/frontend/android/app/src/main/java/com/anongram/app/core/navigation/AnonGramSubScreenTransitionHost.kt) (или единый движок `SettingsNavHost`), который автоматически подключает `PredictiveBackHandler` и все выбранные пользователем стили переходов из `AnimationsSettingsStore` (Spring Swipe, Cupertino Parallax, Scale/Fade, Instant).
- Если подэкран имеет собственный вложенный экран (например, `SecuritySettingsScreen -> PASSCODE_SETTINGS`), обязательно пробрасывать `onInnerScreenActiveChange: (Boolean) -> Unit` в родительский `NavHost`, чтобы жест «Назад» возвращал на предыдущий подэкран, а не в корень настроек.
