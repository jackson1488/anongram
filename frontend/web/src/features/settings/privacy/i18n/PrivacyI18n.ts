import { i18nStore } from '../../../../core/i18n/i18nStore';
import type { PrivacyAudience, PrivacyRuleKey } from '../data/PrivacyPolicyStore';

export interface PrivacyStrings {
  title: string;
  back: string;
  save: string;
  sectionPrivacy: string;
  sectionDeleteAccount: string;
  lastSeen: string;
  typingStatus: string;
  profilePhotos: string;
  forwarding: string;
  forwardingAlwaysAnonymous: string;
  calls: string;
  voiceMessages: string;
  videoMessages: string;
  birthday: string;
  bio: string;
  invites: string;
  ifAwayFor: string;
  audienceEverybody: string;
  audienceContacts: string;
  audienceNobody: string;
  addExceptions: string;
  alwaysAllow: string;
  alwaysDeny: string;
  alwaysShow: string;
  alwaysHide: string;
  addAction: string;
  hideReadTimeTitle: string;
  hideReadTimeSubtitle: string;
  readStatusTitle: string;
  readStatusSubtitle: string;
  callsP2pSection: string;
  usePeerToPeer: string;
  zeroKnowledgeFooter: string;
  deleteAccountFooter: string;
  questionLastSeen: string;
  questionTyping: string;
  questionProfilePhotos: string;
  questionCalls: string;
  questionVoiceMessages: string;
  questionVideoMessages: string;
  questionBirthday: string;
  questionBio: string;
  questionInvites: string;
  descLastSeen: string;
  descTyping: string;
  descProfilePhotos: string;
  descCalls: string;
  descVoiceMessages: string;
  descVideoMessages: string;
  descBirthday: string;
  descBio: string;
  descInvites: string;
  descExceptions: string;
  pickContactsTitle: string;
  noContactsHint: string;
  done: string;
  savedBanner: string;
  blockedUsersTitle: string;
  blockedUsersEmptyTitle: string;
  blockedUsersEmptySubtitle: string;
  blockedUsersFooter: string;
  blockUserAction: string;
  unblockAction: string;
  pickUserToBlockTitle: string;
  searchUsersPlaceholder: string;
  noUsersToBlockHint: string;
  userBlockedToast: string;
  userUnblockedToast: string;
  restrictedBanner: string;
  blockedUsersCount: (n: number) => string;
  monthsFormat: (m: number) => string;
  exceptionsCount: (n: number) => string;
}

const RU: PrivacyStrings = {
  title: 'Конфиденциальность',
  back: 'Назад',
  save: 'Сохранить',
  sectionPrivacy: 'Конфиденциальность',
  sectionDeleteAccount: 'Удалить мой аккаунт',
  lastSeen: 'Время захода',
  typingStatus: 'Статус печатания',
  profilePhotos: 'Фотографии профиля',
  forwarding: 'Пересылка сообщений',
  forwardingAlwaysAnonymous: 'Всегда анонимно',
  calls: 'Звонки',
  voiceMessages: 'Голосовые сообщения',
  videoMessages: 'Видеосообщения',
  birthday: 'День рождения',
  bio: 'О себе',
  invites: 'Приглашения',
  ifAwayFor: 'Если я не захожу',
  audienceEverybody: 'Все',
  audienceContacts: 'Контакты',
  audienceNobody: 'Никто',
  addExceptions: 'Добавить исключения',
  alwaysAllow: 'Всегда разрешать',
  alwaysDeny: 'Всегда запрещать',
  alwaysShow: 'Всегда показывать',
  alwaysHide: 'Всегда скрывать',
  addAction: 'Добавить',
  hideReadTimeTitle: 'Скрывать время прочтения',
  hideReadTimeSubtitle: 'Клиент не будет отправлять отметки прочтения тем, от кого скрыто время захода.',
  readStatusTitle: 'Статус прочтения',
  readStatusSubtitle:
    'Если отключить, собеседники не увидят вторую галочку прочтения — останется одна галочка. Взаимно вы тоже не будете видеть прочтения у других.',
  callsP2pSection: 'Peer-to-Peer',
  usePeerToPeer: 'Использовать peer-to-peer',
  zeroKnowledgeFooter:
    'Zero-Knowledge приватность: сервер не знает ваш список контактов. При выборе «Никто» поле удаляется с публичного паспорта на сервере, а запрещённые звонки, ГС и видеосообщения отклоняются вашим клиентом локально.',
  deleteAccountFooter:
    'Если вы ни разу не зайдёте в AnonGram за этот срок, аккаунт и ключи на сервере будут автоматически удалены.',
  questionLastSeen: 'Кто видит время моего последнего захода?',
  questionTyping: 'Кто видит, когда я печатаю?',
  questionProfilePhotos: 'Кто видит фото в моём профиле?',
  questionCalls: 'Кто может мне звонить?',
  questionVoiceMessages: 'Кто может отправлять мне голосовые сообщения?',
  questionVideoMessages: 'Кто может отправлять мне видеосообщения?',
  questionBirthday: 'Кто видит мой день рождения?',
  questionBio: 'Кто видит мой раздел «О себе»?',
  questionInvites: 'Кто может приглашать меня?',
  descLastSeen: 'При выборе «Никто» клиент перестаёт отправлять статус активности на сервер.',
  descTyping: 'Управляйте тем, кто видит статус «печатает…» в чатах. Можно настроить исключения для отдельных контактов.',
  descProfilePhotos: 'При выборе «Никто» публичный аватар удаляется с сервера. Для контактов доступ контролируется на стороне клиента.',
  descCalls: 'Если звонящий не проходит по правилу, ваш клиент тихо отклоняет вызов локально без раскрытия контактов серверу.',
  descVoiceMessages: 'Если отправитель не проходит по правилу, клиент автоматически отклоняет входящие голосовые сообщения.',
  descVideoMessages: 'Если отправитель не проходит по правилу, клиент автоматически отклоняет входящие видеокружочки.',
  descBirthday: 'При выборе «Никто» дата рождения не публикуется и удаляется с сервера.',
  descBio: 'При выборе «Никто» описание профиля удаляется с публичного паспорта на сервере.',
  descInvites: 'Вы можете выбрать, кому ваш клиент разрешает приглашать вас в группы и каналы.',
  descExceptions: 'Эти правила хранятся только в вашей зашифрованной БД и применяются клиентом локально.',
  pickContactsTitle: 'Выберите контакты',
  noContactsHint: 'Список контактов пока пуст',
  done: 'Готово',
  savedBanner: 'Настройка сохранена',
  blockedUsersTitle: 'Чёрный список',
  blockedUsersEmptyTitle: 'Чёрный список пуст',
  blockedUsersEmptySubtitle:
    'Заблокированные пользователи не смогут писать вам, звонить и видеть ваш профиль или статус в сети.',
  blockedUsersFooter:
    'Список хранится локально в вашей зашифрованной БД (SQLCipher) и синхронизируется между вашими устройствами по E2EE. Сообщения и сигналы от заблокированных пользователей тихо отбрасываются.',
  blockUserAction: 'Заблокировать пользователя',
  unblockAction: 'Разблокировать',
  pickUserToBlockTitle: 'Выберите пользователя',
  searchUsersPlaceholder: 'Поиск по имени или ID',
  noUsersToBlockHint: 'Нет доступных контактов или чатов для блокировки',
  userBlockedToast: 'Пользователь добавлен в чёрный список',
  userUnblockedToast: 'Пользователь разблокирован',
  restrictedBanner: 'Изменение конфиденциальности запрещено на этом устройстве',
  blockedUsersCount: (n) => (n === 0 ? 'Пусто' : String(n)),
  monthsFormat: (m) => (m === 1 ? '1 месяц' : m === 3 ? '3 месяца' : m === 6 ? '6 месяцев' : `${m} месяцев`),
  exceptionsCount: (n) => `${n} контактов`,
};

const EN: PrivacyStrings = {
  title: 'Privacy',
  back: 'Back',
  save: 'Save',
  sectionPrivacy: 'Privacy',
  sectionDeleteAccount: 'Delete my account',
  lastSeen: 'Last Seen & Online',
  typingStatus: 'Typing status',
  profilePhotos: 'Profile Photos',
  forwarding: 'Forwarded Messages',
  forwardingAlwaysAnonymous: 'Always anonymous',
  calls: 'Calls',
  voiceMessages: 'Voice Messages',
  videoMessages: 'Video Messages',
  birthday: 'Date of Birth',
  bio: 'Bio',
  invites: 'Invites',
  ifAwayFor: 'If away for',
  audienceEverybody: 'Everybody',
  audienceContacts: 'My Contacts',
  audienceNobody: 'Nobody',
  addExceptions: 'Add exceptions',
  alwaysAllow: 'Always allow',
  alwaysDeny: 'Always disallow',
  alwaysShow: 'Always share with',
  alwaysHide: 'Never share with',
  addAction: 'Add',
  hideReadTimeTitle: 'Hide read time',
  hideReadTimeSubtitle: 'Your client will not send read receipts to users who cannot see your last seen status.',
  readStatusTitle: 'Read receipts',
  readStatusSubtitle:
    "When turned off, others will only see a single checkmark instead of read status. Mutually, you won't see read receipts from others.",
  callsP2pSection: 'Peer-to-Peer',
  usePeerToPeer: 'Use peer-to-peer',
  zeroKnowledgeFooter:
    "Zero-Knowledge privacy: the server never knows your contacts. Choosing 'Nobody' removes the field from your server passport, and disallowed calls, voice messages, and video notes are rejected locally by your client.",
  deleteAccountFooter:
    'If you do not come online at least once within this period, your account and server keys will be deleted automatically.',
  questionLastSeen: 'Who can see my last seen time?',
  questionTyping: "Who can see when I'm typing?",
  questionProfilePhotos: 'Who can see my profile photos?',
  questionCalls: 'Who can call me?',
  questionVoiceMessages: 'Who can send me voice messages?',
  questionVideoMessages: 'Who can send me video messages?',
  questionBirthday: 'Who can see my date of birth?',
  questionBio: 'Who can see my bio?',
  questionInvites: 'Who can add me to groups?',
  descLastSeen: 'When set to Nobody, your client stops sending online presence updates to the server.',
  descTyping: 'Choose who can see your "typing…" indicator in chats. You can add per-contact exceptions.',
  descProfilePhotos:
    'When set to Nobody, your public avatar is removed from the server. Contact-only access is enforced client-side.',
  descCalls: 'If a caller is not allowed, your client silently rejects the call locally without exposing contacts to the server.',
  descVoiceMessages: 'If a sender is not allowed, your client locally rejects incoming voice messages.',
  descVideoMessages: 'If a sender is not allowed, your client locally rejects incoming video notes.',
  descBirthday: 'When set to Nobody, your birthday is removed from your server passport.',
  descBio: 'When set to Nobody, your bio is removed from your public server passport.',
  descInvites: 'Choose who your client allows to invite you to groups and channels.',
  descExceptions: 'Exceptions are stored only in your local encrypted DB and enforced on-device.',
  pickContactsTitle: 'Select contacts',
  noContactsHint: 'No contacts yet',
  done: 'Done',
  savedBanner: 'Saved',
  blockedUsersTitle: 'Blocked Users',
  blockedUsersEmptyTitle: 'No blocked users',
  blockedUsersEmptySubtitle: 'Blocked users cannot send you messages, call you, or see your profile and online status.',
  blockedUsersFooter:
    'Your blocklist is stored locally in your encrypted database (SQLCipher) and synced across your devices via E2EE. Messages and signals from blocked users are silently dropped.',
  blockUserAction: 'Block user',
  unblockAction: 'Unblock',
  pickUserToBlockTitle: 'Select user to block',
  searchUsersPlaceholder: 'Search by name or ID',
  noUsersToBlockHint: 'No contacts or chats available to block',
  userBlockedToast: 'User blocked',
  userUnblockedToast: 'User unblocked',
  restrictedBanner: 'Privacy changes are disabled on this device',
  blockedUsersCount: (n) => (n === 0 ? 'None' : String(n)),
  monthsFormat: (m) => (m === 1 ? '1 month' : `${m} months`),
  exceptionsCount: (n) => `${n} selected`,
};

export const PrivacyI18n = {
  get current(): PrivacyStrings {
    return i18nStore.language === 'en' ? EN : RU;
  },
};

export function audienceLabel(audience: PrivacyAudience, s = PrivacyI18n.current): string {
  if (audience === 'CONTACTS') return s.audienceContacts;
  if (audience === 'NOBODY') return s.audienceNobody;
  return s.audienceEverybody;
}

export function ruleTitle(key: PrivacyRuleKey, s = PrivacyI18n.current): string {
  switch (key) {
    case 'LAST_SEEN':
      return s.lastSeen;
    case 'TYPING':
      return s.typingStatus;
    case 'PROFILE_PHOTOS':
      return s.profilePhotos;
    case 'CALLS':
      return s.calls;
    case 'VOICE_MESSAGES':
      return s.voiceMessages;
    case 'VIDEO_MESSAGES':
      return s.videoMessages;
    case 'BIRTHDAY':
      return s.birthday;
    case 'BIO':
      return s.bio;
    case 'INVITES':
      return s.invites;
  }
}
