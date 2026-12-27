import { i18nStore } from '../../core/i18n/i18nStore';
import { isHexPublicId, relayMessagingBridge } from '../../core/network/RelayMessagingBridge';
import { kvStore } from '../../core/storage/kvStore';
import { draftsStore } from '../drafts/draftsStore';
import { denyIf, devicePolicy } from '../settings/devices/remote/data/devicePolicy';
import { blockedUsersStore } from './user_profile/data/BlockedUsersStore';
import { privacyPolicyStore } from '../settings/privacy/data/PrivacyPolicyStore';
import {
  type ChatMessage,
  type ChatPreviewResult,
  type ChatThread,
  type MessageAttachment,
  type ReplyPreview,
  filterProtocolPreviewText,
  formatAttachmentPreviewText,
  getAttachmentFallbackLabel,
  isProtocolPreviewText,
  resolveMessagePreview,
} from './models';
import { chatScreenT } from './i18n';

function settingsNeedSound(): boolean {
  try {
    const raw = kvStore.getJson<{ inAppSounds?: boolean }>('settings.prefs.v1', {});
    return raw.inAppSounds !== false;
  } catch {
    return true;
  }
}

function maybeShowPushNotification(title: string, body: string): void {
  try {
    const raw = kvStore.getJson<{ pushNotifications?: boolean }>('settings.prefs.v1', {});
    if (raw.pushNotifications === false) return;
    if (typeof Notification === 'undefined' || Notification.permission !== 'granted') return;
    if (typeof document !== 'undefined' && !document.hidden) return;
    const notice = new Notification(title || 'AnonGram', {
      body: body.slice(0, 140),
      silent: true,
    });
    notice.onclick = () => {
      window.focus();
      notice.close();
    };
  } catch {
    // Notification API can be blocked by the browser.
  }
}

function playIncomingSound(): void {
  try {
    const ctx = new AudioContext();
    const osc = ctx.createOscillator();
    const gain = ctx.createGain();
    osc.frequency.value = 880;
    gain.gain.value = 0.04;
    osc.connect(gain);
    gain.connect(ctx.destination);
    osc.start();
    osc.stop(ctx.currentTime + 0.12);
    osc.onended = () => void ctx.close();
  } catch {
    // Audio is optional in this tab.
  }
}

export {
  filterProtocolPreviewText,
  formatAttachmentPreviewText,
  getAttachmentFallbackLabel,
  isProtocolPreviewText,
  resolveMessagePreview,
};

const KEY_THREADS = 'chats.threads.v1';
const KEY_MESSAGES = 'chats.messages.v1';
const MAX_PINNED_CHATS = 10;

type ChatListener = () => void;

function formatTime(date = new Date()): string {
  return `${String(date.getHours()).padStart(2, '0')}:${String(date.getMinutes()).padStart(2, '0')}`;
}

const DEMO_CHAT_IDS = new Set([
  'ghost_node',
  'anongram_core',
  'maya_cipher',
  'zero_lab',
  'otp_vault',
  'archived_relay',
]);

function stripDemoThreads(
  threads: ChatThread[],
  messages: Record<string, ChatMessage[]>,
): { threads: ChatThread[]; messages: Record<string, ChatMessage[]> } {
  const nextMessages = { ...messages };
  for (const id of DEMO_CHAT_IDS) {
    delete nextMessages[id];
  }
  return {
    threads: threads.filter((thread) => !DEMO_CHAT_IDS.has(thread.id)),
    messages: nextMessages,
  };
}

class ChatStore {
  private threadList: ChatThread[];
  private messagesMap: Record<string, ChatMessage[]>;
  private isOnionOnline = true;
  private listeners = new Set<ChatListener>();

  constructor() {
    const savedThreads = kvStore.getJson<ChatThread[] | null>(KEY_THREADS, null);
    const savedMessages = kvStore.getJson<Record<string, ChatMessage[]> | null>(KEY_MESSAGES, null);
    const now = Date.now();
    const lang = i18nStore.language;

    if (Array.isArray(savedThreads) && savedMessages && typeof savedMessages === 'object' && !Array.isArray(savedMessages)) {
      const cleaned = stripDemoThreads(savedThreads, savedMessages);
      this.threadList = cleaned.threads;
      this.messagesMap = cleaned.messages;
    } else {
      this.messagesMap =
        savedMessages && typeof savedMessages === 'object' && !Array.isArray(savedMessages)
          ? stripDemoThreads([], savedMessages).messages
          : {};
      this.threadList = Array.isArray(savedThreads)
        ? stripDemoThreads(savedThreads, this.messagesMap).threads
        : [
            {
              id: 'saved',
              title: lang === 'ru' ? 'Избранное' : 'Saved Messages',
              avatarEmoji: '🔖',
              avatarColor: '#0EA5E9',
              statusText: lang === 'ru' ? 'локальное хранилище' : 'local vault',
              isOnline: true,
              isPinned: true,
              unreadCount: 0,
              lastMessageEpochMs: now,
              fingerprint: '0x0000…SAVED',
              isSavedMessages: true,
            },
          ];
    }
    this.persist();
  }

  get onionOnline(): boolean {
    return this.isOnionOnline;
  }

  toggleOnionOnline(): void {
    this.isOnionOnline = !this.isOnionOnline;
    this.emit();
  }

  /**
   * Mirrors Android ChatPreviewVisuals.sortSessionsWithDrafts:
   * pinned chats (up to MAX_PINNED_CHATS) remain at the top, and unpinned chats
   * sort dynamically by max(lastMessageEpochMs, draft.updatedAtEpochMs).
   */
  get threads(): ChatThread[] {
    const drafts = draftsStore.getAllDrafts();
    const pinned: ChatThread[] = [];
    const unpinned: ChatThread[] = [];

    for (const thread of this.threadList) {
      if (thread.isPinned && pinned.length < MAX_PINNED_CHATS) {
        pinned.push(thread);
      } else {
        unpinned.push(thread);
      }
    }

    const activityTime = (t: ChatThread): number => {
      const msgTime = this.getLastMessage(t.id)?.createdAt ?? t.lastMessageEpochMs ?? 0;
      const draftTime = drafts[t.id]?.updatedAtEpochMs ?? 0;
      return Math.max(msgTime, draftTime);
    };

    pinned.sort((a, b) => activityTime(b) - activityTime(a));
    unpinned.sort((a, b) => activityTime(b) - activityTime(a));

    return [...pinned, ...unpinned];
  }

  getThread(chatId: string): ChatThread | undefined {
    return this.threadList.find((t) => t.id === chatId);
  }

  getMessages(chatId: string): ChatMessage[] {
    return this.messagesMap[chatId] ?? [];
  }

  getLastMessage(chatId: string): ChatMessage | undefined {
    const list = this.messagesMap[chatId];
    return list && list.length > 0 ? list[list.length - 1] : undefined;
  }

  getLastMessagePreview(chatId: string, fallbackEmpty?: string): ChatPreviewResult {
    const thread = this.getThread(chatId);
    const last = this.getLastMessage(chatId);
    return resolveMessagePreview(last, {
      securityLabel: thread?.securityLabel ?? thread?.statusText,
      fallbackEmpty,
    });
  }

  markRead(chatId: string): void {
    const idx = this.threadList.findIndex((t) => t.id === chatId);
    const list = this.messagesMap[chatId];
    const hasUnreadMsgs = Boolean(list?.some((m) => m.isUnread));
    const hasUnreadCount = idx !== -1 && this.threadList[idx].unreadCount > 0;
    if (!hasUnreadCount && !hasUnreadMsgs) return;

    if (idx !== -1 && hasUnreadCount) {
      this.threadList[idx] = { ...this.threadList[idx], unreadCount: 0 };
    }
    if (list && hasUnreadMsgs) {
      this.messagesMap = {
        ...this.messagesMap,
        [chatId]: list.map((m) => (m.isUnread ? { ...m, isUnread: false } : m)),
      };
    }
    this.persist();
    this.emit();
    if (!chatId.startsWith('otp_') && privacyPolicyStore.current().readReceiptsEnabled) {
      void import('../transfer/MultiDeviceChatSyncManager').then(({ publishSiblingControl }) =>
        publishSiblingControl({
          kind: 'chat_read_sync',
          chatId: chatId.startsWith('group_') ? chatId : `dm_${chatId}`,
          readUpToMs: Date.now(),
        }),
      );
    }
  }

  applyRemoteRead(chatId: string): void {
    const idx = this.threadList.findIndex((t) => t.id === chatId);
    const list = this.messagesMap[chatId];
    if (idx !== -1) this.threadList[idx] = { ...this.threadList[idx], unreadCount: 0 };
    if (list) {
      this.messagesMap = {
        ...this.messagesMap,
        [chatId]: list.map((m) => (m.isUnread ? { ...m, isUnread: false } : m)),
      };
    }
    this.persist();
    this.emit();
  }

  applyRemoteClear(chatId: string): void {
    this.messagesMap = { ...this.messagesMap, [chatId]: [] };
    this.threadList = this.threadList.map((t) => (t.id === chatId ? { ...t, unreadCount: 0 } : t));
    this.persist();
    this.emit();
  }

  togglePin(chatId: string): void {
    const target = this.threadList.find((t) => t.id === chatId);
    if (!target) return;
    if (!target.isPinned) {
      const pinnedCount = this.threadList.filter((t) => t.isPinned && !t.isArchived).length;
      if (pinnedCount >= MAX_PINNED_CHATS) return;
    }
    this.threadList = this.threadList.map((t) =>
      t.id === chatId ? { ...t, isPinned: !t.isPinned } : t,
    );
    this.persist();
    this.emit();
    const pinned = this.threadList.find((t) => t.id === chatId)?.isPinned ?? false;
    void import('../transfer/MultiDeviceChatSyncManager').then(({ publishSiblingControl }) =>
      publishSiblingControl({ kind: 'chat_pin_sync', chatId: `dm_${chatId}`, pinnedIds: pinned ? [chatId] : [] }),
    );
  }

  applyRemoteArchive(chatId: string, archived: boolean): void {
    this.threadList = this.threadList.map((t) =>
      t.id === chatId ? { ...t, isArchived: archived, isPinned: archived ? false : t.isPinned } : t,
    );
    this.persist();
    this.emit();
  }

  toggleArchive(chatId: string): void {
    const next = !(this.threadList.find((t) => t.id === chatId)?.isArchived ?? false);
    this.threadList = this.threadList.map((t) =>
      t.id === chatId ? { ...t, isArchived: next, isPinned: false } : t,
    );
    this.persist();
    this.emit();
    void import('../transfer/MultiDeviceChatSyncManager').then(({ publishSiblingControl }) =>
      publishSiblingControl({ kind: 'chat_archive_sync', chatId: `dm_${chatId}`, isArchived: next }),
    );
  }

  ensureChat(
    id: string,
    title: string,
    avatarEmoji: string,
    avatarColor: string,
    isOtpBurn: boolean,
  ): string {
    const existing = this.threadList.find((t) => t.id === id);
    if (!existing) {
      const ru = i18nStore.language === 'ru';
      const now = Date.now();
      this.threadList = [
        {
          id,
          title,
          avatarEmoji,
          avatarColor,
          statusText: isOtpBurn
            ? ru
              ? 'сгораемый OTP-канал'
              : 'ephemeral OTP channel'
            : ru
              ? 'в сети'
              : 'online',
          isOnline: true,
          isPinned: false,
          unreadCount: 0,
          lastMessageEpochMs: now,
          isOtpBurn,
        },
        ...this.threadList,
      ];
      this.persist();
      this.emit();
    }
    return id;
  }

  sendMessage(
    chatId: string,
    text: string,
    replyTo?: ReplyPreview,
    attachment?: MessageAttachment,
  ): ChatMessage {
    const createdAt = Date.now();
    if (!devicePolicy().canSend) {
      denyIf('canSend', false);
      return {
        id: `denied_${createdAt}`,
        chatId,
        isOutgoing: true,
        senderName: i18nStore.language === 'ru' ? 'Вы' : 'You',
        text: text.trim(),
        timestamp: formatTime(new Date(createdAt)),
        createdAt,
      };
    }
    const senderName = i18nStore.language === 'ru' ? 'Вы' : 'You';
    const msg: ChatMessage = {
      id: `m_${createdAt}_${Math.random().toString(36).slice(2, 6)}`,
      chatId,
      isOutgoing: true,
      senderName,
      text: text.trim(),
      timestamp: formatTime(new Date(createdAt)),
      createdAt,
      replyTo,
      attachment,
      sendStatus: 'pending',
    };
    const prev = this.messagesMap[chatId] ?? [];
    this.messagesMap = {
      ...this.messagesMap,
      [chatId]: [...prev, msg],
    };
    this.threadList = this.threadList.map((t) =>
      t.id === chatId
        ? { ...t, lastMessageEpochMs: createdAt, unreadCount: 0 }
        : t,
    );
    this.persist();
    this.emit();
    this.dispatchOutgoing(chatId, msg);
    return msg;
  }

  retryFailedMessage(chatId: string, messageId: string): void {
    if (denyIf('canSend', devicePolicy().canSend)) return;
    const list = this.messagesMap[chatId] ?? [];
    const msg = list.find((item) => item.id === messageId);
    if (!msg || !msg.isOutgoing) return;
    this.patchMessage(chatId, messageId, { sendStatus: 'pending' });
    this.dispatchOutgoing(chatId, { ...msg, sendStatus: 'pending' });
  }

  private patchMessage(chatId: string, messageId: string, patch: Partial<ChatMessage>): void {
    const list = this.messagesMap[chatId] ?? [];
    this.messagesMap = {
      ...this.messagesMap,
      [chatId]: list.map((item) => (item.id === messageId ? { ...item, ...patch } : item)),
    };
    this.persist();
    this.emit();
  }

  private dispatchOutgoing(chatId: string, msg: ChatMessage): void {
    const mark = (ok: boolean) => {
      this.patchMessage(chatId, msg.id, { sendStatus: ok ? 'sent' : 'failed' });
    };
    if (chatId.startsWith('otp_')) {
      void import('./otp/OtpBurnChatSession').then(({ consumeOtpPage, pagesLeft }) => {
        consumeOtpPage(chatId);
        const left = pagesLeft(chatId);
        const s = chatScreenT();
        this.threadList = this.threadList.map((t) =>
          t.id === chatId ? { ...t, statusText: left > 0 ? s.otpPagesLeft(left) : s.otpPadBurned } : t,
        );
        this.emit();
      });
      mark(true);
    } else if (chatId.startsWith('group_') || chatId.startsWith('group-')) {
      void import('./group/GroupChatSession')
        .then(({ sendGroupMessage }) => sendGroupMessage(chatId, msg))
        .then((ok) => mark(ok !== false))
        .catch(() => mark(false));
    } else if (isHexPublicId(chatId)) {
      void relayMessagingBridge
        .sendChatMessage(chatId, msg)
        .then((ok) => mark(ok))
        .catch(() => mark(false));
    } else {
      mark(true);
    }
  }

  receiveRemoteMessage(senderId: string, payload: Record<string, unknown>): ChatMessage | null {
    const cleanSenderId = senderId.trim().toLowerCase().replace(/^dm_/, '').replace(/^p2p_/, '');
    if (!cleanSenderId || blockedUsersStore.isBlocked(cleanSenderId)) {
      return null;
    }
    const incomingAttachment =
      payload.attachment && typeof payload.attachment === 'object'
        ? (payload.attachment as { type?: string })
        : undefined;
    if (incomingAttachment?.type === 'voice' && privacyPolicyStore.shouldDeclineIncomingVoice(cleanSenderId)) {
      return null;
    }
    if (incomingAttachment?.type === 'video_circle' && privacyPolicyStore.shouldDeclineIncomingVideo(cleanSenderId)) {
      return null;
    }

    const fallbackTitle =
      cleanSenderId.length > 12
        ? `${cleanSenderId.slice(0, 6)}…${cleanSenderId.slice(-4)}`
        : cleanSenderId;
    this.ensureChat(cleanSenderId, fallbackTitle, '🛰️', '#6366F1', false);

    const existingThread = this.threadList.find((t) => t.id === cleanSenderId);
    if (existingThread?.isArchived) {
      this.threadList = this.threadList.map((t) =>
        t.id === cleanSenderId ? { ...t, isArchived: false } : t,
      );
    }

    const msgId =
      typeof payload.id === 'string' && payload.id.trim().length > 0
        ? payload.id.trim()
        : `remote_${Date.now()}_${Math.random().toString(36).slice(2, 6)}`;

    const prev = this.messagesMap[cleanSenderId] ?? [];
    const existingMsg = prev.find((m) => m.id === msgId);
    if (existingMsg) {
      return existingMsg;
    }

    const createdAt =
      typeof payload.createdAt === 'number' && Number.isFinite(payload.createdAt)
        ? payload.createdAt
        : Date.now();
    const text = typeof payload.text === 'string' ? payload.text.trim() : '';
    const replyTo =
      payload.replyTo && typeof payload.replyTo === 'object'
        ? (payload.replyTo as ReplyPreview)
        : undefined;
    const attachment =
      payload.attachment && typeof payload.attachment === 'object'
        ? (payload.attachment as MessageAttachment)
        : undefined;

    if (!text && !attachment) {
      return null;
    }

    const senderName =
      typeof payload.senderName === 'string' && payload.senderName.trim().length > 0
        ? payload.senderName.trim()
        : existingThread?.title ?? fallbackTitle;

    const isOutgoing = payload.isOutgoing === true;
    const msg: ChatMessage = {
      id: msgId,
      chatId: cleanSenderId,
      isOutgoing,
      senderName: isOutgoing ? (i18nStore.language === 'ru' ? 'Вы' : 'You') : senderName,
      text,
      timestamp: formatTime(new Date(createdAt)),
      createdAt,
      replyTo,
      attachment,
      isUnread: !isOutgoing,
    };

    this.messagesMap = {
      ...this.messagesMap,
      [cleanSenderId]: [...prev, msg],
    };
    this.threadList = this.threadList.map((t) =>
      t.id === cleanSenderId
        ? {
            ...t,
            lastMessageEpochMs: Math.max(t.lastMessageEpochMs ?? 0, createdAt),
            unreadCount: isOutgoing ? t.unreadCount : t.unreadCount + 1,
          }
        : t,
    );
    this.persist();
    this.emit();
    if (!isOutgoing && settingsNeedSound()) {
      playIncomingSound();
    }
    if (!isOutgoing) {
      maybeShowPushNotification(senderName, text || attachment?.title || '');
    }
    return msg;
  }

  applyRemoteDelete(senderId: string, messageIds: string[]): void {
    const cleanSenderId = senderId.trim().toLowerCase().replace(/^dm_/, '').replace(/^p2p_/, '');
    if (!cleanSenderId || messageIds.length === 0) return;

    const list = this.messagesMap[cleanSenderId] ?? [];
    if (list.length === 0) return;

    const idSet = new Set(messageIds);
    const nextList = list.filter((m) => !idSet.has(m.id));
    if (nextList.length === list.length) return;

    this.messagesMap = {
      ...this.messagesMap,
      [cleanSenderId]: nextList,
    };
    const nextLast = nextList[nextList.length - 1];
    if (nextLast) {
      this.threadList = this.threadList.map((t) =>
        t.id === cleanSenderId ? { ...t, lastMessageEpochMs: nextLast.createdAt } : t,
      );
    }
    this.persist();
    this.emit();
  }

  /**
   * AnonGram Core Protocol: 100% anonymous forwarding.
   * Strips any original author/chat metadata completely.
   */
  forwardAnonymously(targetChatId: string, sourceMessage: ChatMessage): ChatMessage {
    if (denyIf('canForwardMessages', devicePolicy().canForwardMessages)) {
      return sourceMessage;
    }
    return this.sendMessage(
      targetChatId,
      sourceMessage.text,
      undefined,
      sourceMessage.attachment,
    );
  }

  deleteMessage(chatId: string, messageId: string, forEveryone = false): void {
    this.deleteMessages(chatId, [messageId], forEveryone);
  }

  deleteMessages(chatId: string, messageIds: string[], forEveryone = false): void {
    if (messageIds.length === 0) return;
    if (denyIf('canDeleteMessages', devicePolicy().canDeleteMessages)) return;
    const list = this.messagesMap[chatId] ?? [];
    const idSet = new Set(messageIds);
    const nextList = list.filter((m) => !idSet.has(m.id));
    if (nextList.length === list.length) return;

    this.messagesMap = {
      ...this.messagesMap,
      [chatId]: nextList,
    };
    const nextLast = nextList[nextList.length - 1];
    if (nextLast) {
      this.threadList = this.threadList.map((t) =>
        t.id === chatId ? { ...t, lastMessageEpochMs: nextLast.createdAt } : t,
      );
    }
    this.persist();
    this.emit();

    if (forEveryone && isHexPublicId(chatId)) {
      relayMessagingBridge.sendDeleteForAll(chatId, messageIds);
    }
    if (!chatId.startsWith('otp_')) {
      void import('../transfer/MultiDeviceChatSyncManager').then(({ publishSiblingControl }) =>
        publishSiblingControl({
          kind: 'chat_msg_delete',
          chatId: chatId.startsWith('group_') ? chatId : `dm_${chatId}`,
          messageIds,
        }),
      );
    }
  }

  /** Updates an existing message's text, marks it as edited, and refreshes previews/replies. */
  editMessage(chatId: string, messageId: string, newText: string): void {
    const list = this.messagesMap[chatId];
    if (!list) return;
    const idx = list.findIndex((m) => m.id === messageId);
    if (idx === -1) return;

    const existing = list[idx];
    const trimmed = newText.trim();
    if (!trimmed && !existing.attachment) return;
    if (existing.text === trimmed) return;

    const updated: ChatMessage = {
      ...existing,
      text: trimmed,
      isEdited: true,
      replyTo: existing.replyTo ? { ...existing.replyTo } : undefined,
    };

    const replySnippet =
      trimmed ||
      getAttachmentFallbackLabel(updated.attachment, i18nStore.language) ||
      '📎';

    const nextList = list.map((m, i) => {
      if (i === idx) return updated;
      if (m.replyTo?.messageId === messageId) {
        return {
          ...m,
          replyTo: {
            ...m.replyTo,
            snippet: replySnippet,
          },
        };
      }
      return m;
    });

    this.messagesMap = {
      ...this.messagesMap,
      [chatId]: nextList,
    };

    if (idx === list.length - 1) {
      this.threadList = this.threadList.map((t) =>
        t.id === chatId ? { ...t, lastMessageEpochMs: updated.createdAt } : t,
      );
    }

    this.persist();
    this.emit();
  }

  /** Purges messages older than the chat's configured auto-delete duration. */
  purgeExpiredAutoDelete(chatId: string): void {
    const config = blockedUsersStore.getAutoDelete(chatId);
    const durationSeconds = config.seconds;
    if (config.preset === 'off' || durationSeconds <= 0) return;

    const list = this.messagesMap[chatId];
    if (!list || list.length === 0) return;

    const cutoff = Date.now() - durationSeconds * 1000;
    const nextList = list.filter((m) => m.createdAt >= cutoff);
    if (nextList.length === list.length) return;

    this.messagesMap = {
      ...this.messagesMap,
      [chatId]: nextList,
    };

    const nextLast = nextList[nextList.length - 1];
    this.threadList = this.threadList.map((t) =>
      t.id === chatId
        ? {
            ...t,
            lastMessageEpochMs: nextLast ? nextLast.createdAt : t.lastMessageEpochMs,
            unreadCount: nextList.length === 0 ? 0 : Math.min(t.unreadCount, nextList.length),
          }
        : t,
    );

    this.persist();
    this.emit();
  }

  /** Clears all messages in a chat and resets unread state while preserving the thread. */
  clearHistory(chatId: string): void {
    if (denyIf('canClearHistory', devicePolicy().canClearHistory)) return;
    const hadKey = chatId in this.messagesMap;
    const hadMessages = (this.messagesMap[chatId]?.length ?? 0) > 0;
    const thread = this.threadList.find((t) => t.id === chatId);
    const hadUnread = (thread?.unreadCount ?? 0) > 0;

    if (!thread && !hadKey) return;

    if (hadMessages || !hadKey) {
      this.messagesMap = {
        ...this.messagesMap,
        [chatId]: [],
      };
    }
    if (thread && hadUnread) {
      this.threadList = this.threadList.map((t) =>
        t.id === chatId ? { ...t, unreadCount: 0 } : t,
      );
    }
    draftsStore.clearReplyTarget(chatId);

    if (hadMessages || hadUnread || !hadKey) {
      this.persist();
      this.emit();
    }
    if (!chatId.startsWith('otp_')) {
      void import('../transfer/MultiDeviceChatSyncManager').then(({ publishSiblingControl }) =>
        publishSiblingControl({
          kind: 'chat_clear_history',
          chatId: chatId.startsWith('group_') ? chatId : `dm_${chatId}`,
          beforeEpochMs: Date.now(),
        }),
      );
    }
  }

  /** Removes a chat thread, its messages, and any associated draft completely. */
  deleteChat(chatId: string): void {
    const hadThread = this.threadList.some((t) => t.id === chatId);
    const hadMessages = chatId in this.messagesMap;

    if (hadThread) {
      this.threadList = this.threadList.filter((t) => t.id !== chatId);
    }
    if (hadMessages) {
      const nextMap = { ...this.messagesMap };
      delete nextMap[chatId];
      this.messagesMap = nextMap;
    }
    draftsStore.clearDraft(chatId);

    if (hadThread || hadMessages) {
      this.persist();
      this.emit();
    }
  }

  toggleReaction(chatId: string, messageId: string, emoji: string): void {
    const list = this.messagesMap[chatId] ?? [];
    this.messagesMap = {
      ...this.messagesMap,
      [chatId]: list.map((m) => {
        if (m.id !== messageId) return m;
        const next = { ...(m.reactions ?? {}) };
        next[emoji] = next[emoji] ? next[emoji] + 1 : 1;
        return { ...m, reactions: next };
      }),
    };
    this.persist();
    this.emit();
  }

  /** Exports a snapshot of threads and messages for QR Device-Link transfer. */
  exportTransferSnapshot(): { threads: ChatThread[]; messagesByChat: Record<string, ChatMessage[]> } {
    const messagesByChat: Record<string, ChatMessage[]> = {};
    for (const [chatId, list] of Object.entries(this.messagesMap)) {
      messagesByChat[chatId] = list.map((m) => ({ ...m }));
    }
    return {
      threads: this.threadList.map((t) => ({ ...t })),
      messagesByChat,
    };
  }

  /**
   * Imports transferred chats and message history from a decrypted AGDT device-link archive.
   * Supports both Web (`ChatThread` / `ChatMessage`) and Android (`DeviceTransferManager`) schemas.
   */
  importTransferredChats(
    chats: unknown[],
    messagesByChat?: Record<string, unknown[]>,
  ): number {
    const asObj = (v: unknown): Record<string, unknown> | null =>
      v && typeof v === 'object' && !Array.isArray(v) ? (v as Record<string, unknown>) : null;
    const asStr = (v: unknown): string | undefined =>
      typeof v === 'string' && v.trim() ? v.trim() : undefined;
    const asNum = (v: unknown): number | undefined =>
      typeof v === 'number' && Number.isFinite(v) ? v : undefined;

    const palette = ['#8B5CF6', '#EC4899', '#10B981', '#F59E0B', '#06B6D4', '#6366F1'];
    const ru = i18nStore.language === 'ru';
    const selfName = ru ? 'Вы' : 'You';

    const normalizeMessage = (raw: unknown, chatId: string, fallbackSender: string): ChatMessage | null => {
      const m = asObj(raw);
      if (!m) return null;
      const id = asStr(m.id);
      if (!id) return null;
      const createdAt = asNum(m.createdAt) ?? asNum(m.epochMs) ?? Date.now();
      const direction = asStr(m.direction)?.toUpperCase();
      const isOutgoing =
        typeof m.isOutgoing === 'boolean' ? m.isOutgoing : direction === 'OUTGOING';
      const senderName = asStr(m.senderName) ?? (isOutgoing ? selfName : fallbackSender);
      const text = typeof m.text === 'string' ? m.text : '';
      const timestamp = asStr(m.timestamp) ?? formatTime(new Date(createdAt));
      const replyTo = asObj(m.replyTo) as ReplyPreview | null;
      const attachment = asObj(m.attachment) as MessageAttachment | null;
      const reactions = asObj(m.reactions) as Record<string, number> | null;

      return {
        id,
        chatId,
        isOutgoing,
        senderName,
        text,
        timestamp,
        createdAt,
        replyTo: replyTo ?? undefined,
        attachment: attachment ?? undefined,
        reactions: reactions ?? undefined,
        isEdited: Boolean(m.isEdited),
        isUnread: Boolean(m.isUnread),
      };
    };

    const localPeerId = (rawId: string): string => {
      const clean = rawId.trim().toLowerCase().replace(/^0x/, '');
      const stripped = clean.replace(/^dm_/, '').replace(/^p2p_/, '');
      return /^[0-9a-f]{32,64}$/.test(stripped) ? stripped : clean;
    };

    const threadMap = new Map<string, ChatThread>();
    for (const existing of this.threadList) {
      threadMap.set(existing.id, existing);
    }

    const nextMessagesMap: Record<string, ChatMessage[]> = { ...this.messagesMap };
    let importedCount = 0;

    const mergeMessages = (chatId: string, rawList: unknown[], fallbackSender: string) => {
      const existingList = nextMessagesMap[chatId] ?? [];
      const byId = new Map<string, ChatMessage>();
      for (const m of existingList) byId.set(m.id, m);
      for (const raw of rawList) {
        const normalized = normalizeMessage(raw, chatId, fallbackSender);
        if (normalized) {
          byId.set(normalized.id, normalized);
        }
      }
      nextMessagesMap[chatId] = Array.from(byId.values()).sort(
        (a, b) => a.createdAt - b.createdAt,
      );
    };

    for (let i = 0; i < chats.length; i++) {
      const raw = asObj(chats[i]);
      if (!raw) continue;
      const rawId = asStr(raw.id) ?? asStr(raw.chatId);
      if (!rawId) continue;
      const id = localPeerId(rawId);

      const title = asStr(raw.title) ?? asStr(raw.name) ?? id;
      const chatType = asStr(raw.chatType)?.toLowerCase() ?? '';
      const isOtpBurn = Boolean(raw.isOtpBurn) || chatType.includes('otp');
      const existing = threadMap.get(id);

      const inlineMessages = Array.isArray(raw.messages) ? raw.messages : [];
      const externalMessages =
        messagesByChat && Array.isArray(messagesByChat[id])
          ? messagesByChat[id]
          : messagesByChat && Array.isArray(messagesByChat[rawId])
            ? messagesByChat[rawId]
            : [];
      if (inlineMessages.length > 0 || externalMessages.length > 0) {
        mergeMessages(id, [...inlineMessages, ...externalMessages], title);
      }

      const lastMsg = nextMessagesMap[id]?.[nextMessagesMap[id].length - 1];
      const lastMessageEpochMs =
        asNum(raw.lastMessageEpochMs) ??
        asNum(raw.lastTs) ??
        lastMsg?.createdAt ??
        existing?.lastMessageEpochMs ??
        Date.now();

      const statusText =
        asStr(raw.statusText) ??
        existing?.statusText ??
        (isOtpBurn
          ? ru
            ? 'сгораемый OTP-канал'
            : 'ephemeral OTP channel'
          : ru
            ? 'был(а) недавно'
            : 'last seen recently');

      const thread: ChatThread = {
        id,
        title,
        avatarEmoji:
          asStr(raw.avatarEmoji) ?? existing?.avatarEmoji ?? Array.from(title)[0]?.toUpperCase() ?? '💬',
        avatarColor:
          asStr(raw.avatarColor) ?? existing?.avatarColor ?? palette[i % palette.length],
        statusText,
        isOnline: typeof raw.isOnline === 'boolean' ? raw.isOnline : existing?.isOnline ?? false,
        isPinned: typeof raw.isPinned === 'boolean' ? raw.isPinned : existing?.isPinned ?? false,
        unreadCount: asNum(raw.unreadCount) ?? existing?.unreadCount ?? 0,
        lastMessageEpochMs,
        securityLabel: asStr(raw.securityLabel) ?? existing?.securityLabel,
        fingerprint: asStr(raw.fingerprint) ?? existing?.fingerprint,
        isSavedMessages:
          typeof raw.isSavedMessages === 'boolean'
            ? raw.isSavedMessages
            : existing?.isSavedMessages,
        isArchived:
          typeof raw.isArchived === 'boolean' ? raw.isArchived : existing?.isArchived,
        isOtpBurn,
      };
      threadMap.set(id, thread);
      importedCount += 1;
    }

    if (messagesByChat) {
      for (const [rawChatId, rawList] of Object.entries(messagesByChat)) {
        if (!Array.isArray(rawList) || rawList.length === 0) continue;
        const chatId = localPeerId(rawChatId);
        const thread = threadMap.get(chatId);
        mergeMessages(chatId, rawList, thread?.title ?? chatId);
      }
    }

    if (importedCount > 0 || (messagesByChat && Object.keys(messagesByChat).length > 0)) {
      this.threadList = Array.from(threadMap.values());
      this.messagesMap = nextMessagesMap;
      this.persist();
      this.emit();
    }
    return importedCount;
  }

  subscribe(fn: ChatListener): () => void {
    this.listeners.add(fn);
    return () => this.listeners.delete(fn);
  }

  private persist(): void {
    kvStore.setJson(KEY_THREADS, this.threadList);
    kvStore.setJson(KEY_MESSAGES, this.messagesMap);
  }

  private emit(): void {
    for (const fn of this.listeners) fn();
  }
}

export const chatStore = new ChatStore();

export function importTransferredChats(
  chats: unknown[],
  messagesByChat?: Record<string, unknown[]>,
): number {
  return chatStore.importTransferredChats(chats, messagesByChat);
}

export function exportTransferSnapshot(): {
  threads: ChatThread[];
  messagesByChat: Record<string, ChatMessage[]>;
} {
  return chatStore.exportTransferSnapshot();
}

