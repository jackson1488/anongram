import {
  generateLinkKemKeypair,
  openTransferArchiveAgdt,
  type LinkKemKeypair,
} from '../../../../core/crypto/identity';
import { el } from '../../../../core/ui/dom';
import { icons } from '../../../../core/ui/icons';
import { createThemedQrCard } from '../../../qr/qrcode';
import { chatStore } from '../../../chats/chatStore';
import { contactsStore } from '../../../contacts/ContactsStore';
import { authStore } from '../../authStore';
import { AuthRemoteApi } from '../../data/AuthRemoteApi';
import { authT } from '../../i18n';

export interface QrLoginScreenOptions {
  onBack: () => void;
}

type Cleanable = HTMLElement & { __cleanup?: () => void };

function decodeBase64Bytes(b64: string): Uint8Array {
  const clean = b64.replace(/\s+/g, '');
  const bin = atob(clean);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) {
    out[i] = bin.charCodeAt(i);
  }
  return out;
}

/**
 * QR Login screen (Android `QrLoginScreen.kt` parity):
 * Generates an ephemeral X25519 + ML-KEM-1024 keypair, initializes a device-link session,
 * renders a scannable QR code, polls every 1.4s (refreshing every 25s), decrypts the AGDT
 * transfer archive, and signs into `authStore`.
 */
export function createQrLoginScreen(opts: QrLoginScreenOptions): HTMLElement {
  const t = authT();

  let disposed = false;
  let pollTimer: number | null = null;
  let lastInitAt = 0;
  let isProcessingApproval = false;
  const activeSessions: Array<{ sessionId: string; kem: LinkKemKeypair }> = [];

  const qrCard = el('div', { class: 'ag-qr-login-card' });
  const statusEl = el('div', { class: 'ag-qr-login-status' }, t.qrLoginStageInit);

  const errorTitleEl = el('div', { class: 'ag-qr-login-error-title' });
  const errorSubtitleEl = el('div', { class: 'ag-qr-login-error-subtitle' });
  const retryBtn = el(
    'button',
    {
      class: 'ag-cta-gradient',
      type: 'button',
      onClick: () => {
        void startFlow();
      },
    },
    t.qrLoginRetryButton,
  ) as HTMLButtonElement;

  const errorCard = el(
    'div',
    { class: 'ag-qr-login-error-card', hidden: true },
    errorTitleEl,
    errorSubtitleEl,
    retryBtn,
  );

  const showSkeleton = () => {
    const skeleton = el(
      'div',
      { class: 'ag-qr-skeleton', 'aria-label': t.qrLoginStageInit },
      el('div', { class: 'ag-qr-skeleton__inner' }),
    );
    qrCard.replaceChildren(skeleton);
  };

  const showQrCode = (uri: string) => {
    const card = createThemedQrCard(uri, { size: 220, showCenterShield: true });
    qrCard.replaceChildren(card);
  };

  const setStatus = (text: string) => {
    statusEl.textContent = text;
    statusEl.hidden = !text;
  };

  const showError = (title: string, subtitle: string) => {
    clearTimers();
    errorTitleEl.textContent = title;
    errorSubtitleEl.textContent = subtitle;
    errorCard.hidden = false;
    setStatus('');
  };

  const clearTimers = () => {
    if (pollTimer !== null) {
      window.clearTimeout(pollTimer);
      pollTimer = null;
    }
  };

  const initSession = async (): Promise<boolean> => {
    if (disposed) return false;
    if (activeSessions.length === 0) {
      showSkeleton();
      setStatus(t.qrLoginStageInit);
    }
    try {
      const kem = generateLinkKemKeypair();
      const deviceName = navigator.userAgent.includes('Mac')
        ? 'AnonGram Web (macOS)'
        : 'AnonGram Web';
      const res = await AuthRemoteApi.initDeviceLink({
        ephemeralKemPkB64: kem.publicKeyBase64,
        deviceName,
        platform: 'web',
      });
      if (disposed) return false;

      const fpHex = res.fingerprintHex || kem.fingerprintHex;
      const qrUri = res.qrUri || `anongram://link?sid=${res.sessionId}&fp=${fpHex}`;
      activeSessions.push({ sessionId: res.sessionId, kem });
      while (activeSessions.length > 3) {
        activeSessions.shift();
      }
      lastInitAt = Date.now();
      showQrCode(qrUri);
      setStatus(t.qrLoginStageWaiting);
      return true;
    } catch (err) {
      if (disposed) return false;
      const isOffline = err instanceof Error && err.message === 'offline';
      showError(
        t.qrLoginFailedTitle,
        isOffline ? t.qrLoginErrorOffline : t.qrLoginFailedSubtitle,
      );
      return false;
    }
  };

  const scheduleNextPoll = (delayMs = 1400) => {
    if (disposed) return;
    clearTimers();
    pollTimer = window.setTimeout(() => {
      void pollLoop();
    }, delayMs);
  };

  const pollLoop = async () => {
    if (disposed || isProcessingApproval) return;

    if (activeSessions.length === 0 || Date.now() - lastInitAt >= 25_000) {
      const ok = await initSession();
      if (!ok || disposed) return;
    }

    const toRemove = new Set<string>();
    for (const session of [...activeSessions]) {
      if (disposed) return;
      try {
        const poll = await AuthRemoteApi.pollDeviceLink(session.sessionId);
        if (disposed) return;

        if (poll.status === 'approved' && poll.encryptedArchiveB64) {
          isProcessingApproval = true;
          setStatus(t.qrLoginStageTransferring);
          const encryptedBytes = decodeBase64Bytes(poll.encryptedArchiveB64);
          const plainBytes = openTransferArchiveAgdt(session.kem, encryptedBytes);
          if (disposed) return;

          setStatus(t.qrLoginStageImporting);
          const rawJson = new TextDecoder().decode(plainBytes);
          const parsed = JSON.parse(rawJson) as Record<string, unknown>;
          const credsRaw =
            parsed.credentials && typeof parsed.credentials === 'object'
              ? (parsed.credentials as Record<string, unknown>)
              : parsed;
          const profileRaw =
            parsed.profile && typeof parsed.profile === 'object'
              ? (parsed.profile as Record<string, unknown>)
              : undefined;

          const publicId = typeof credsRaw.publicId === 'string' ? credsRaw.publicId : '';
          if (!publicId) {
            throw new Error('missing_public_id');
          }

          const str = (v: unknown): string | undefined =>
            typeof v === 'string' && v.trim() ? v : undefined;

          authStore.loginWithLinkedBundle({
            publicId,
            masterVkHex: str(credsRaw.masterVkHex),
            pqMasterVkHex: str(credsRaw.pqMasterVkHex),
            mldsaVkBase64: str(credsRaw.mldsaVkBase64),
            handle: str(credsRaw.handle),
            nickname: str(credsRaw.nickname) ?? str(profileRaw?.displayName) ?? str(credsRaw.displayName),
            deviceIdHex: str(credsRaw.deviceIdHex),
            deviceSeedHex: str(credsRaw.deviceSeedHex),
            avatarUri: str(credsRaw.avatarUri),
          });

          if (Array.isArray(parsed.contacts) && parsed.contacts.length > 0) {
            contactsStore.importTransferredContacts(parsed.contacts);
          }

          const chatsList = Array.isArray(parsed.chats)
            ? parsed.chats
            : Array.isArray(parsed.threads)
              ? parsed.threads
              : [];
          const messagesByChat =
            parsed.messagesByChat &&
            typeof parsed.messagesByChat === 'object' &&
            !Array.isArray(parsed.messagesByChat)
              ? (parsed.messagesByChat as Record<string, unknown[]>)
              : undefined;
          if (chatsList.length > 0 || messagesByChat) {
            chatStore.importTransferredChats(chatsList, messagesByChat);
          }

          void AuthRemoteApi.ackDeviceLink(session.sessionId);
          void import('../../../transfer/MultiDeviceChatSyncManager').then(
            ({ publishCurrentPrekey, multiDeviceChatSyncManager }) => {
              void publishCurrentPrekey().catch(() => undefined);
              multiDeviceChatSyncManager.requestSync();
            },
          );
          setStatus(t.qrLoginStageDone);
          return;
        }

        if (poll.status === 'rejected') {
          showError(t.qrLoginCancelledTitle, t.qrLoginCancelledSubtitle);
          return;
        }

        if (poll.status === 'expired') {
          toRemove.add(session.sessionId);
        }
      } catch (err) {
        if (disposed) return;
        if (isProcessingApproval) {
          isProcessingApproval = false;
          showError(t.qrLoginFailedTitle, t.qrLoginFailedSubtitle);
          return;
        }
        if (err instanceof Error && err.message === 'offline') {
          showError(t.qrLoginFailedTitle, t.qrLoginErrorOffline);
          return;
        }
      }
    }

    if (toRemove.size > 0) {
      for (let i = activeSessions.length - 1; i >= 0; i--) {
        if (toRemove.has(activeSessions[i].sessionId)) {
          activeSessions.splice(i, 1);
        }
      }
      if (activeSessions.length === 0) {
        showError(t.qrLoginCancelledTitle, t.qrLoginCancelledSubtitle);
        return;
      }
    }

    scheduleNextPoll(1400);
  };

  const startFlow = async () => {
    clearTimers();
    isProcessingApproval = false;
    activeSessions.length = 0;
    lastInitAt = 0;
    errorCard.hidden = true;
    showSkeleton();
    setStatus(t.qrLoginStageInit);
    const ok = await initSession();
    if (ok && !disposed) {
      scheduleNextPoll(1400);
    }
  };

  const root = el(
    'div',
    { class: 'ag-auth-container ag-login-container' },
    el(
      'div',
      { class: 'ag-auth-body' },
      el(
        'div',
        { class: 'ag-auth-toolbar' },
        el(
          'button',
          {
            class: 'ag-icon-btn',
            type: 'button',
            'aria-label': t.backContentDescription,
            onClick: opts.onBack,
          },
          icons.back(22),
        ),
        el('h2', null, t.loginQrHoldPill),
      ),
      el(
        'div',
        { class: 'ag-qr-login-body' },
        el('p', { class: 'ag-qr-login-caption' }, t.qrLoginScanCaption),
        qrCard,
        statusEl,
        errorCard,
      ),
    ),
  ) as Cleanable;

  root.__cleanup = () => {
    disposed = true;
    clearTimers();
  };

  void startFlow();

  return root;
}
