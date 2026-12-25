import { i18nStore } from '../../core/i18n/i18nStore';
import { backHistory } from '../../core/navigation/BackHistory';
import { appendChildren, copyToClipboard, el } from '../../core/ui/dom';
import { icons } from '../../core/ui/icons';
import { showToast } from '../../core/ui/toast';
import { authStore } from '../auth/authStore';
import { AuthRemoteApi } from '../auth/data/AuthRemoteApi';
import { chatStore } from '../chats/chatStore';
import { contactMonogram, contactsStore } from '../contacts/ContactsStore';
import { openContactsOverlay } from '../contacts/ContactsOverlay';
import { openFullscreenQr, openQrCameraScanner } from '../settings/qr/ui/QrCameraScannerScreen';
import {
  buildContactQrPayload,
  isHandle,
  isHexPublicId,
  isStealthId,
  parseContactQr,
  parseDeviceLinkUri,
} from './contactQr';
import { qrT } from './i18n';
import { createThemedQrCard } from './qrcode';
import './qr.css';

export interface QrHubOptions {
  initialTab?: 'my' | 'scan';
  onOpenChat?: (chatId: string) => void;
}

interface ParsedStealthPeer {
  rawCleaned: string;
  chatId: string;
  title: string;
  emoji: string;
  color: string;
  fingerprint: string;
  isStealthId: boolean;
  matchedLocal?: boolean;
}

const PEER_COLORS = ['#8B5CF6', '#0EA5E9', '#10B981', '#EC4899', '#F59E0B', '#6366F1'];

function qrExtraT() {
  const ru = i18nStore.language === 'ru';
  return {
    openChatBtn: ru ? 'Открыть чат' : 'Open Chat',
    chatOpenedToast: (name: string) => (ru ? `Чат открыт: ${name}` : `Chat opened: ${name}`),
    invalidStealthId: ru
      ? 'Введите Public ID, @username или QR AnonGram'
      : 'Enter a Public ID, @username, or AnonGram QR',
    deviceLinkScanned: ru
      ? 'Это QR привязки устройства. Откройте Настройки → Устройства.'
      : 'This is a device-link QR. Open Settings → Devices.',
    readyToOpenHint: (name: string) =>
      ru ? `Готово к переписке: ${name}` : `Ready to message: ${name}`,
    scannedReady: ru ? 'QR-код распознан' : 'QR code detected',
    scanAgain: ru ? 'Сканировать снова' : 'Scan again',
    resolvingPeer: ru ? 'Поиск аккаунта…' : 'Looking up account…',
    userNotFound: (q: string) => (ru ? `Пользователь не найден: ${q}` : `User not found: ${q}`),
    accountBurned: ru ? 'Аккаунт удалён (сожжён)' : 'Account was burned',
  };
}

function pickColor(seed: string): string {
  let hash = 0;
  for (let i = 0; i < seed.length; i++) {
    hash = (hash * 31 + seed.charCodeAt(i)) >>> 0;
  }
  return PEER_COLORS[hash % PEER_COLORS.length];
}

function parseStealthPeer(raw: string): ParsedStealthPeer | null {
  if (parseDeviceLinkUri(raw)) return null;
  const parsed = parseContactQr(raw);
  if (!parsed) return null;

  const cleaned = parsed.publicId;
  const stealth = isStealthId(cleaned);
  const hex = isHexPublicId(cleaned);
  const handle = parsed.handle || (!hex && !stealth && isHandle(cleaned) ? cleaned : '');
  if (!stealth && !hex && !handle) {
    return null;
  }

  const lower = cleaned.toLowerCase();
  const handleNormalized = handle ? `@${handle.replace(/^@+/, '').toLowerCase()}` : '';
  const matchedContact = contactsStore
    .getAll()
    .find(
      (c) =>
        c.id.toLowerCase() === lower ||
        c.fingerprint.toLowerCase() === lower ||
        (handleNormalized && c.handle.toLowerCase() === handleNormalized),
    );

  if (matchedContact) {
    return {
      rawCleaned: cleaned,
      chatId: matchedContact.id,
      title: matchedContact.name,
      emoji: matchedContact.emoji || contactMonogram(matchedContact.name),
      color: matchedContact.color,
      fingerprint: matchedContact.fingerprint,
      isStealthId: stealth || hex,
      matchedLocal: true,
    };
  }

  const slug = (handle || cleaned).replace(/^@+/, '').toLowerCase();
  const candidateChatId = hex || stealth ? cleaned : `peer_${slug}`;
  const matchedThread = chatStore.threads.find(
    (t) =>
      t.id.toLowerCase() === lower ||
      t.id.toLowerCase() === candidateChatId.toLowerCase() ||
      t.title.toLowerCase() === lower ||
      t.fingerprint?.toLowerCase() === lower,
  );

  if (matchedThread) {
    return {
      rawCleaned: cleaned,
      chatId: matchedThread.id,
      title: matchedThread.title,
      emoji: matchedThread.avatarEmoji,
      color: matchedThread.avatarColor,
      fingerprint: matchedThread.fingerprint ?? cleaned,
      isStealthId: stealth || hex,
      matchedLocal: true,
    };
  }

  const title =
    parsed.displayName ||
    (handle ? `@${handle.replace(/^@+/, '')}` : '') ||
    ((hex || stealth) && cleaned.length > 16
      ? `${cleaned.slice(0, 8)}…${cleaned.slice(-4)}`
      : cleaned);

  return {
    rawCleaned: cleaned,
    chatId: candidateChatId,
    title,
    emoji: hex || stealth ? '🕶️' : contactMonogram(title),
    color: pickColor(cleaned),
    fingerprint: cleaned,
    isStealthId: stealth || hex,
    matchedLocal: false,
  };
}

function openThreadInShell(chatId: string): void {
  if (!document.querySelector('.ag-mm')) {
    const mobileChatsTab = document.querySelector<HTMLButtonElement>(
      '.ag-island-bar .ag-island__tab:first-child',
    );
    if (mobileChatsTab) {
      mobileChatsTab.click();
    } else {
      const desktopBackBtn = document.querySelector<HTMLButtonElement>(
        '.ag-left-pane > .ag-chat-header > .ag-icon-btn:first-child',
      );
      desktopBackBtn?.click();
    }
  }

  const archiveBackBtn = document.querySelector<HTMLButtonElement>(
    '.ag-mm .ag-archive-header .ag-icon-btn',
  );
  if (archiveBackBtn && archiveBackBtn.getClientRects().length > 0) {
    archiveBackBtn.click();
  }

  const searchInput = document.querySelector<HTMLInputElement>('.ag-mm .ag-search-row input');
  if (searchInput && searchInput.value.length > 0) {
    searchInput.value = '';
    searchInput.dispatchEvent(new Event('input', { bubbles: true }));
  }

  const visibleThreads = chatStore.threads.filter((t) => !t.isArchived);
  const idx = visibleThreads.findIndex((t) => t.id === chatId);
  const rows = document.querySelectorAll<HTMLElement>('.ag-mm .ag-scroll-list .ag-chat-row');
  if (idx >= 0 && rows[idx]) {
    rows[idx].click();
  }
}

export function openQrHubOverlay(options?: QrHubOptions): void {
  const overlay = el('div', {
    class: 'ag-qr-hub',
    onClick: (e: Event) => {
      if (e.target === overlay) closeOverlay();
    },
  });

  const box = el('div', { class: 'ag-qr-hub__sheet' });
  overlay.appendChild(box);

  let unsubI18n: (() => void) | null = null;
  let peerInputValue = '';
  let syncPeerActionUi: ((raw: string) => void) | null = null;
  let isSubmitting = false;
  let lookupDebounceTimer: number | null = null;
  let lookupAbortController: AbortController | null = null;
  let scannerHandle: { close: () => void } | null = null;
  const resolvedPeerCache = new Map<string, ParsedStealthPeer | 'not_found' | 'burned'>();

  const stopLookup = () => {
    if (lookupDebounceTimer !== null) {
      window.clearTimeout(lookupDebounceTimer);
      lookupDebounceTimer = null;
    }
    if (lookupAbortController) {
      lookupAbortController.abort();
      lookupAbortController = null;
    }
  };

  const onKeyDown = (e: KeyboardEvent) => {
    if (e.key === 'Escape') {
      e.preventDefault();
      closeOverlay();
    }
  };

  const closeOverlay = () => {
    document.removeEventListener('keydown', onKeyDown);
    scannerHandle?.close();
    scannerHandle = null;
    stopLookup();
    unsubI18n?.();
    backHistory.remove('qr:hub');
    overlay.classList.remove('is-open');
    window.setTimeout(() => overlay.remove(), 280);
  };

  const resolvePeerRemote = async (
    peer: ParsedStealthPeer,
    signal?: AbortSignal,
  ): Promise<ParsedStealthPeer | 'not_found' | 'burned'> => {
    if (peer.matchedLocal) return peer;
    const cacheKey = peer.rawCleaned.toLowerCase();
    const cached = resolvedPeerCache.get(cacheKey);
    if (cached) return cached;

    const lookup = await AuthRemoteApi.lookupAccountByLogin(peer.rawCleaned, signal);
    if (lookup.status === 'burned') {
      resolvedPeerCache.set(cacheKey, 'burned');
      return 'burned';
    }
    if (lookup.status === 'found' && lookup.publicId) {
      const displayHandle = lookup.handle
        ? lookup.handle.startsWith('@')
          ? lookup.handle
          : `@${lookup.handle}`
        : undefined;
      const resolvedTitle = displayHandle ?? peer.title;
      const enriched: ParsedStealthPeer = {
        rawCleaned: peer.rawCleaned,
        chatId: lookup.publicId,
        title: resolvedTitle,
        emoji: displayHandle ? contactMonogram(displayHandle) : peer.emoji,
        color: pickColor(lookup.publicId),
        fingerprint: lookup.publicId,
        isStealthId: true,
        matchedLocal: true,
      };
      resolvedPeerCache.set(cacheKey, enriched);
      return enriched;
    }
    if (lookup.status === 'not_found' && !peer.isStealthId) {
      resolvedPeerCache.set(cacheKey, 'not_found');
      return 'not_found';
    }
    return peer;
  };

  const handleAddPeer = async (raw: string) => {
    if (isSubmitting) return;
    const extra = qrExtraT();
    if (parseDeviceLinkUri(raw)) {
      showToast(extra.deviceLinkScanned);
      return;
    }
    const parsed = parseStealthPeer(raw);
    if (!parsed) {
      showToast(extra.invalidStealthId);
      return;
    }
    isSubmitting = true;
    try {
      const resolved = await resolvePeerRemote(parsed);
      if (resolved === 'burned') {
        showToast(extra.accountBurned);
        return;
      }
      if (resolved === 'not_found') {
        showToast(extra.userNotFound(parsed.rawCleaned));
        return;
      }
      const s = qrT();
      const alreadyExists = contactsStore
        .getAll()
        .some((c) => c.fingerprint.toLowerCase() === resolved.fingerprint.toLowerCase());
      if (!alreadyExists) {
        contactsStore.addContact({
          firstName: resolved.title,
          fingerprint: resolved.fingerprint,
        });
      }
      showToast(s.addedToast(resolved.title));
      closeOverlay();
    } finally {
      isSubmitting = false;
    }
  };

  const handleOpenChat = async (raw: string) => {
    if (isSubmitting) return;
    const extra = qrExtraT();
    if (parseDeviceLinkUri(raw)) {
      showToast(extra.deviceLinkScanned);
      return;
    }
    const parsed = parseStealthPeer(raw);
    if (!parsed) {
      showToast(extra.invalidStealthId);
      return;
    }
    isSubmitting = true;
    try {
      const resolved = await resolvePeerRemote(parsed);
      if (resolved === 'burned') {
        showToast(extra.accountBurned);
        return;
      }
      if (resolved === 'not_found') {
        showToast(extra.userNotFound(parsed.rawCleaned));
        return;
      }
      const existing = chatStore.getThread(resolved.chatId);
      if (existing?.isArchived) {
        chatStore.toggleArchive(existing.id);
      }
      const threadId = chatStore.ensureChat(
        resolved.chatId,
        resolved.title,
        resolved.emoji,
        resolved.color,
        false,
      );
      closeOverlay();
      showToast(extra.chatOpenedToast(resolved.title));
      window.dispatchEvent(new CustomEvent('ag:open-chat', { detail: { chatId: threadId } }));
      if (options?.onOpenChat) {
        options.onOpenChat(threadId);
      } else {
        openThreadInShell(threadId);
      }
    } finally {
      isSubmitting = false;
    }
  };

  const openScanner = () => {
    const s = qrT();
    scannerHandle?.close();
    scannerHandle = openQrCameraScanner({
      hint: s.scanHint,
      onDetected: (raw) => {
        peerInputValue = raw;
        const inputEl = box.querySelector<HTMLInputElement>('.ag-qr-manual-row .ag-input');
        if (inputEl) inputEl.value = raw;
        syncPeerActionUi?.(raw);
        showToast(qrExtraT().scannedReady);
        if (parseStealthPeer(raw) || parseDeviceLinkUri(raw)) {
          void handleOpenChat(raw);
        }
      },
      onClose: () => {
        scannerHandle = null;
      },
    });
  };

  const render = () => {
    box.replaceChildren();
    const s = qrT();
    const extra = qrExtraT();
    const id = authStore.identity;
    const publicId = id?.publicId ?? '';
    const qrPayload = id ? buildContactQrPayload(id) : '';
    const handle = id?.username?.replace(/^@+/, '') ?? '';
    const shortPk = publicId ? `${publicId.slice(0, 8)}…${publicId.slice(-4)}` : '';

    const peerInput = el('input', {
      type: 'text',
      class: 'ag-input',
      value: peerInputValue,
      placeholder: s.manualPlaceholder,
      onInput: (e: Event) => {
        peerInputValue = (e.target as HTMLInputElement).value;
        syncPeerActionUi?.(peerInputValue);
      },
      onKeyDown: (e: Event) => {
        if ((e as KeyboardEvent).key === 'Enter') {
          e.preventDefault();
          void handleOpenChat(peerInput.value);
        }
      },
    }) as HTMLInputElement;
    peerInput.value = peerInputValue;

    const addBtn = el(
      'button',
      {
        type: 'button',
        class: 'ag-pill-btn ag-pill-btn--secondary',
        style: 'border-radius:9999px;',
        onClick: () => void handleAddPeer(peerInput.value),
      },
      s.addBtn,
    ) as HTMLButtonElement;

    const openChatBtn = el(
      'button',
      {
        type: 'button',
        class: 'ag-pill-btn ag-pill-btn--primary',
        style: 'width:100%;border-radius:9999px;',
        onClick: () => void handleOpenChat(peerInput.value),
      },
      icons.chats(16),
      extra.openChatBtn,
    ) as HTMLButtonElement;

    const statusHint = el('div', {
      style: 'width:100%;font-size:12px;text-align:center;min-height:16px;',
    });

    const applyResolvedUi = (
      rawInput: string,
      resolved: ParsedStealthPeer | 'not_found' | 'burned',
      fallbackPeer: ParsedStealthPeer,
    ) => {
      if (peerInputValue !== rawInput) return;
      if (resolved === 'burned') {
        openChatBtn.disabled = true;
        openChatBtn.style.opacity = '0.45';
        openChatBtn.style.cursor = 'not-allowed';
        addBtn.disabled = true;
        addBtn.style.opacity = '0.55';
        statusHint.style.color = 'var(--ag-danger)';
        statusHint.textContent = extra.accountBurned;
      } else if (resolved === 'not_found') {
        openChatBtn.disabled = true;
        openChatBtn.style.opacity = '0.45';
        openChatBtn.style.cursor = 'not-allowed';
        addBtn.disabled = true;
        addBtn.style.opacity = '0.55';
        statusHint.style.color = 'var(--ag-danger)';
        statusHint.textContent = extra.userNotFound(fallbackPeer.rawCleaned);
      } else {
        openChatBtn.disabled = false;
        openChatBtn.style.opacity = '1';
        openChatBtn.style.cursor = 'pointer';
        addBtn.disabled = false;
        addBtn.style.opacity = '1';
        statusHint.style.color = 'var(--ag-accent)';
        statusHint.textContent = extra.readyToOpenHint(resolved.title);
      }
    };

    syncPeerActionUi = (raw: string) => {
      stopLookup();
      const parsed = parseStealthPeer(raw);
      const valid = Boolean(parsed);
      openChatBtn.disabled = !valid;
      openChatBtn.style.opacity = valid ? '1' : '0.45';
      openChatBtn.style.cursor = valid ? 'pointer' : 'not-allowed';
      addBtn.disabled = !valid;
      addBtn.style.opacity = valid ? '1' : '0.55';
      if (parsed) {
        if (parsed.matchedLocal) {
          statusHint.style.color = 'var(--ag-accent)';
          statusHint.textContent = extra.readyToOpenHint(parsed.title);
        } else {
          const cached = resolvedPeerCache.get(parsed.rawCleaned.toLowerCase());
          if (cached) {
            applyResolvedUi(raw, cached, parsed);
          } else {
            statusHint.style.color = 'var(--ag-text-secondary)';
            statusHint.textContent = extra.resolvingPeer;
            lookupDebounceTimer = window.setTimeout(() => {
              const controller = new AbortController();
              lookupAbortController = controller;
              void resolvePeerRemote(parsed, controller.signal)
                .then((res) => applyResolvedUi(raw, res, parsed))
                .catch(() => {
                  // aborted or offline — keep fallback enabled
                });
            }, 260);
          }
        }
      } else if (raw.trim().length > 0) {
        statusHint.style.color = 'var(--ag-danger)';
        statusHint.textContent = extra.invalidStealthId;
      } else {
        statusHint.style.color = 'var(--ag-text-secondary)';
        statusHint.textContent = '';
      }
    };

    const qrCard = qrPayload
      ? createThemedQrCard(qrPayload, { showCenterShield: true })
      : el('div', { class: 'ag-qr-fallback' }, s.cameraUnavailable);

    appendChildren(box, [
      el('div', { class: 'ag-qr-hub__grab' }),
      el(
        'div',
        { class: 'ag-qr-head' },
        el('strong', { class: 'ag-qr-hub__title' }, s.myQrCode),
        el('button', { type: 'button', class: 'ag-icon-btn', onClick: closeOverlay }, icons.close(18)),
      ),
      el(
        'div',
        {
          class: 'ag-qr-hero',
          onClick: () => {
            if (!qrPayload) return;
            openFullscreenQr({
              payload: qrPayload,
              label: handle ? `@${handle}` : shortPk,
              card: createThemedQrCard(qrPayload, { showCenterShield: true }),
            });
          },
        },
        qrCard,
      ),
      handle ? el('div', { class: 'ag-qr-hero__label' }, `@${handle}`) : null,
      shortPk ? el('div', { class: 'ag-qr-hero__pk' }, `PK ${shortPk}`) : null,
      el('span', { style: 'font-size:12px;color:var(--ag-text-secondary);text-align:center;' }, s.tapToEnlarge),
      el(
        'div',
        { class: 'ag-qr-hub__actions' },
        el(
          'button',
          {
            type: 'button',
            class: 'ag-pill-btn ag-pill-btn--primary ag-qr-hub__scan',
            onClick: openScanner,
          },
          icons.qr(18),
          s.scanQrButton,
        ),
        el(
          'button',
          {
            type: 'button',
            class: 'ag-pill-btn ag-pill-btn--secondary',
            onClick: () => {
              closeOverlay();
              openContactsOverlay((chatId) => {
                if (options?.onOpenChat) {
                  options.onOpenChat(chatId);
                } else {
                  openThreadInShell(chatId);
                }
              });
            },
          },
          icons.users(16),
          s.openContactsButton,
        ),
      ),
      el(
        'button',
        {
          type: 'button',
          class: 'ag-pill-btn ag-pill-btn--ghost',
          style: 'width:100%;border-radius:9999px;',
          onClick: async () => {
            await copyToClipboard(publicId);
            showToast(s.copiedToast);
          },
        },
        icons.copy(16),
        s.copyStealthId,
      ),
      el('div', { class: 'ag-qr-manual-row' }, peerInput, addBtn),
      statusHint,
      openChatBtn,
    ]);
    syncPeerActionUi(peerInputValue);
  };

  document.addEventListener('keydown', onKeyDown);
  unsubI18n = i18nStore.subscribe(render);
  render();
  document.body.appendChild(overlay);
  requestAnimationFrame(() => overlay.classList.add('is-open'));
  backHistory.push({
    id: 'qr:hub',
    tag: 'overlay',
    onBack: () => closeOverlay(),
  });
  if (options?.initialTab === 'scan') {
    openScanner();
  }
}
