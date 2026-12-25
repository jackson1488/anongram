import { i18nStore } from '../../core/i18n/i18nStore';
import { clear, copyToClipboard, el } from '../../core/ui/dom';
import { icons, tgIcons } from '../../core/ui/icons';
import { showToast } from '../../core/ui/toast';
import { authStore } from '../auth/authStore';
import { AuthRemoteApi } from '../auth/data/AuthRemoteApi';
import { chatStore } from '../chats/chatStore';
import { contactMonogram, contactsStore } from '../contacts/ContactsStore';
import { openContactsOverlay } from '../contacts/ContactsOverlay';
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
import { startQrScanLoop } from './qrScan';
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
    class: 'ag-modal-overlay',
    onClick: (e: Event) => {
      if (e.target === overlay) closeOverlay();
    },
  });

  const box = el('div', { class: 'ag-card ag-qr-modal' });
  overlay.appendChild(box);

  let activeTab: 'my' | 'scan' = options?.initialTab ?? 'my';
  let activeStream: MediaStream | null = null;
  let stopScanLoop: (() => void) | null = null;
  let unsubI18n: (() => void) | null = null;
  let peerInputValue = '';
  let scannedValue: string | null = null;
  let syncPeerActionUi: ((raw: string) => void) | null = null;
  let isSubmitting = false;
  let lookupDebounceTimer: number | null = null;
  let lookupAbortController: AbortController | null = null;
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

  const stopCamera = () => {
    if (stopScanLoop) {
      stopScanLoop();
      stopScanLoop = null;
    }
    if (activeStream) {
      for (const track of activeStream.getTracks()) {
        track.stop();
      }
      activeStream = null;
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
    stopCamera();
    stopLookup();
    unsubI18n?.();
    overlay.remove();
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

  const renderScannedState = (container: HTMLElement, value: string) => {
    const extra = qrExtraT();
    clear(container);
    container.appendChild(
      el(
        'div',
        { class: 'ag-qr-fallback' },
        tgIcons.checkCircle(28),
        el('strong', { style: 'color:var(--ag-text-primary);' }, extra.scannedReady),
        el(
          'code',
          {
            class: 'ag-ag1-code',
            style: 'max-width:100%;overflow:hidden;text-overflow:ellipsis;',
          },
          value,
        ),
        el(
          'button',
          {
            type: 'button',
            class: 'ag-pill-btn ag-pill-btn--secondary',
            style: 'min-height:36px;border-radius:9999px;',
            onClick: () => {
              scannedValue = null;
              void startScanner(container);
            },
          },
          tgIcons.refresh(15),
          extra.scanAgain,
        ),
      ),
    );
  };

  const startScanner = async (container: HTMLElement) => {
    const s = qrT();
    stopCamera();
    if (scannedValue) {
      renderScannedState(container, scannedValue);
      return;
    }
    clear(container);
    container.appendChild(
      el('div', { class: 'ag-qr-fallback' }, icons.video(28), el('span', null, s.cameraStarting)),
    );

    if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
      clear(container);
      container.appendChild(
        el(
          'div',
          { class: 'ag-qr-fallback' },
          icons.alert(28),
          el('strong', null, s.cameraUnavailable),
          el('span', null, s.cameraPermissionHint),
        ),
      );
      return;
    }

    try {
      const stream = await navigator.mediaDevices.getUserMedia({
        video: { facingMode: 'environment' },
        audio: false,
      });
      activeStream = stream;
      clear(container);

      const video = el('video', {
        class: 'ag-qr-video',
        autoplay: 'true',
        playsinline: 'true',
        muted: 'true',
      }) as HTMLVideoElement;
      video.srcObject = stream;
      void video.play().catch(() => {});

      container.append(video, el('div', { class: 'ag-qr-reticle' }));

      stopScanLoop = startQrScanLoop(video, (val) => {
        const raw = val.trim();
        if (!raw) return;
        peerInputValue = raw;
        scannedValue = raw;
        stopCamera();
        const inputEl = box.querySelector<HTMLInputElement>('.ag-qr-manual-row .ag-input');
        if (inputEl) inputEl.value = raw;
        syncPeerActionUi?.(raw);
        showToast(s.scanDetectedToast(raw));
        renderScannedState(container, raw);
      });
    } catch {
      clear(container);
      container.appendChild(
        el(
          'div',
          { class: 'ag-qr-fallback' },
          icons.alert(28),
          el('strong', null, s.cameraUnavailable),
          el('span', null, s.cameraPermissionHint),
          el(
            'button',
            {
              type: 'button',
              class: 'ag-pill-btn ag-pill-btn--secondary',
              style: 'min-height:36px;border-radius:9999px;',
              onClick: () => void startScanner(container),
            },
            tgIcons.refresh(15),
            s.retryCamera,
          ),
        ),
      );
    }
  };

  const render = () => {
    stopCamera();
    clear(box);
    const s = qrT();
    const extra = qrExtraT();
    const id = authStore.identity;
    const publicId = id?.publicId ?? '';
    const qrPayload = id ? buildContactQrPayload(id) : '';

    const peerInput = el('input', {
      type: 'text',
      class: 'ag-input',
      value: peerInputValue,
      placeholder: s.manualPlaceholder,
      onInput: (e: Event) => {
        peerInputValue = (e.target as HTMLInputElement).value;
        scannedValue = null;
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

    box.append(
      el(
        'div',
        { class: 'ag-qr-head' },
        el('strong', { style: 'font-size:17px;color:var(--ag-text-primary);' }, s.title),
        el('button', { type: 'button', class: 'ag-icon-btn', onClick: closeOverlay }, icons.close(18)),
      ),
      el(
        'div',
        { class: 'ag-qr-tabs' },
        el(
          'button',
          {
            type: 'button',
            class: `ag-qr-tab ${activeTab === 'my' ? 'is-active' : ''}`,
            onClick: () => {
              if (activeTab === 'my') return;
              activeTab = 'my';
              render();
            },
          },
          s.tabMyQr,
        ),
        el(
          'button',
          {
            type: 'button',
            class: `ag-qr-tab ${activeTab === 'scan' ? 'is-active' : ''}`,
            onClick: () => {
              if (activeTab === 'scan') return;
              activeTab = 'scan';
              render();
            },
          },
          s.tabScan,
        ),
      ),
    );

    if (activeTab === 'my') {
      box.append(
        qrPayload
          ? createThemedQrCard(qrPayload, { size: 196, showCenterShield: true })
          : el('div', { class: 'ag-qr-fallback' }, s.cameraUnavailable),
        el('code', { class: 'ag-ag1-code', style: 'width:100%;text-align:center;' }, publicId || '—'),
        el('span', { style: 'font-size:12px;color:var(--ag-text-secondary);' }, s.showCodeHint),
        el(
          'button',
          {
            type: 'button',
            class: 'ag-pill-btn ag-pill-btn--primary',
            style: 'width:100%;border-radius:9999px;',
            onClick: async () => {
              await copyToClipboard(publicId);
              showToast(s.copiedToast);
            },
          },
          icons.copy(16),
          s.copyStealthId,
        ),
        el(
          'button',
          {
            type: 'button',
            class: 'ag-qr-contacts-btn',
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
          el('div', { class: 'ag-qr-contacts-icon' }, icons.users(18)),
          el(
            'div',
            { style: 'display:flex;flex-direction:column;gap:2px;flex:1;' },
            el('strong', { style: 'font-size:13px;color:var(--ag-text-primary);' }, s.myContactsTitle),
            el('span', { style: 'font-size:11px;color:var(--ag-text-secondary);' }, s.myContactsSub),
          ),
          icons.chevronRight(16),
        ),
      );
    } else {
      const scannerBox = el('div', { class: 'ag-qr-scanner-box' });
      box.append(
        scannerBox,
        el('span', { style: 'font-size:12px;color:var(--ag-text-secondary);text-align:center;' }, s.scanHint),
      );
      void startScanner(scannerBox);
    }

    box.append(
      el('div', { class: 'ag-qr-manual-row' }, peerInput, addBtn),
      statusHint,
      openChatBtn,
    );
    syncPeerActionUi(peerInputValue);
  };

  document.addEventListener('keydown', onKeyDown);
  unsubI18n = i18nStore.subscribe(render);
  render();
  document.body.appendChild(overlay);
}
