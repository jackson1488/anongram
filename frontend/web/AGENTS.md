# AnonGram Web Client Rules & Guidelines

Правила только для `frontend/web/`. Корневой [`AGENTS.md`](../../AGENTS.md) остаётся общим для репозитория. Оригинальный Android-клиент (`frontend/android/`) не менять, если пользователь явно об этом не просил. Android — источник истины: его можно читать как эталон UX, модулей и протокола.

## 1. Зеркало Android: структура файлов и модулей
- **Структура файлов и папок веба обязана повторять Android.**
- Корень Android: `frontend/android/app/src/main/java/com/anongram/app/`
- Корень веба: `frontend/web/src/`
- Одинаковые модули лежат по одинаковым относительным путям:
  - `core/crypto`, `core/i18n`, `core/navigation`, `core/permissions`, `core/theme`, `core/ui`
  - `features/auth`, `features/chats`, `features/contacts`, `features/drafts`, `features/navigation`, `features/player`, `features/profile`, `features/qr`, `features/services`, `features/settings`, `features/wallpapers`, `features/camera`
  - внутри чатов: `chats/ui`, `chats/ui/components`, `chats/input/voice`, `chats/input/video`, `chats/mainmenu`, `chats/mainmenu/components`, `chats/user_profile/{api,data,i18n,model,ui}`, `chats/tools/translate`, `chats/archive`, `chats/search`, `chats/viewer`, `chats/direct`, `chats/group`, `chats/otp`
  - внутри настроек: `settings/main`, `settings/account`, `settings/devices`, `settings/security`, `settings/privacy`, `settings/notifications`, `settings/language`, `settings/animations`, `settings/modules`, `settings/qr` и остальные подпапки как в Android `features/settings/`
- Имена файлов тоже зеркалить: Android `ChatScreen.kt` → веб `ChatScreen.ts`, `VoiceRecordingBar.kt` → `VoiceRecordingBar.ts`, `DevicesSettingsScreen.kt` → `DevicesSettingsScreen.ts`. Подмодули класть в те же `ui/`, `data/`, `i18n/`, `api/`, `components/`.
- **Запрещено** плодить параллельную «свою» раскладку веба (`utils/`, `pages/`, `lib/chat-stuff/` и т.п.), если в Android уже есть соответствующий модуль или папка. Новый экран или сервис сначала ищется в Android-дереве и создаётся в вебе по тому же пути.
- Если в Android модуль уже есть, а в вебе его нет — при реализации создавать недостающие папки по Android-карте, а не складывать код в ближайший существующий файл.

## 2. Одно ядро с Android
- Веб использует **то же Rust-ядро**, что и Android: `frontend/core/`.
- Крипта, Double Ratchet, signed prekeys, passport, device-link, hybrid KEM — только через ядро (WASM-мост), по тому же контракту, что Android `NativeCryptoBridge`.
- **Запрещено** держать отдельную самописную криптографию в TypeScript как основной путь.
- Протокол сообщений совместим с Android: `multi_envelope`, `wrappedCekB64` / DR1, `shieldLevel: "dr_v1"`, payload `chat_msg_upsert`.

## 3. Паритет с оригинальным клиентом
- Мобильная веб-версия (`<840px`) повторяет Android один в один: остров навигации, полноэкранный чат, анимированные переходы, свайп «Назад» по жесту, вложенный back stack.
- Реальная отправка и приём сообщений, соединение с relay, устройства и линковка — рабочие, без демо-заглушек на основном пути.
- Запись голосовых (ГС) и видеокружков — настоящая запись с микрофона/камеры и отправка собеседнику, не пустой таймер.
- Новые экраны и подэкраны переключать только через общий navigation/animation engine (аналог Android `AnonGramSubScreenTransitionHost` / `AnimationEngine`), с учётом выбранного пользователем стиля перехода. Голый мгновенный swap без анимации запрещён.

## 4. Темы, i18n, анонимность
- Цвета в UI только через CSS-токены темы (`var(--ag-*)` / scheme tokens). Хардкод `#...`, `Color.White` и сырых палитр в компонентах запрещён.
- Любой пользовательский текст (кнопки, заголовки, меню, диалоги, тосты, плейсхолдеры) сразу добавлять в словари **RU + EN**: `core/i18n/` и модульные `i18n/` / `*I18n`.
- Кнопки действий, чипы и поиск — капсульные / сильно скруглённые.
- Пересылка сообщений всегда анонимна (`forwardedFrom = null`). Плашек «Переслано от ...» нет.

## 5. Сборка
- Локально **запрещено** запускать `./gradlew`, `gradle` и тяжёлый `cargo`.
- Веб собирается в GitHub Actions: [`.github/workflows/build-web.yml`](../../.github/workflows/build-web.yml). Существующие workflow не удалять.
- После пуша в `main` сайт выкладывается на GitHub Pages: `https://jackson1488.github.io/anongram/`.
- Для проверки UI допустим локальный `npm run dev` / `npm run typecheck` в `frontend/web/`. Тяжёлую WASM/Rust-сборку ядра делать в CI.

## 6. Git
- Не использовать `git add -A` или `git add .`. Индексировать только свои файлы.
- Не коммитить файлы вне `frontend/web/`, если пользователь явно не просил трогать другие части репозитория.
