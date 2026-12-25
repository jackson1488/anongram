import {
  buildSignedPassportBase64,
  bytesToBase64,
  generateDeviceKeypair,
  sealTransferArchiveAgdt,
  signDeviceAuthHex,
  signHybridAuth,
  type PassportDeviceEntry,
} from '../../../core/crypto/identity';
import { NativeCryptoBridge } from '../../../core/crypto/NativeCryptoBridge';
import type { AnonIdentity } from '../../auth/authStore';
import { i18nStore } from '../../../core/i18n/i18nStore';
import {
  closeOverlay,
  createTransitionScreen,
  openOverlay,
  snapBackOverlay,
  swipeBackGesture,
  type TransitionScreen,
} from '../../../core/navigation/AnimationEngine';
import { backHistory } from '../../../core/navigation/BackHistory';
import {
  defaultNavigationConfig,
  type NavigationTransitionConfig,
} from '../../../core/navigation/TransitionModels';
import { relayWsClient } from '../../../core/network/RelayWsClient';
import { clear, el } from '../../../core/ui/dom';
import { icons } from '../../../core/ui/icons';
import { showToast } from '../../../core/ui/toast';
import {
  AuthRemoteApi,
  isNetworkFailure,
  type AccountDeviceDto,
} from '../../auth/api/AuthRemoteApi';
import { authStore } from '../../auth/authStore';
import { chatStore } from '../../chats/chatStore';
import { contactsStore } from '../../contacts/ContactsStore';
import { SettingsI18n } from '../i18n';
import { createDeviceRemoteControlScreen } from './remote/ui/DeviceRemoteControlScreen';
import { policyFromUnknown, DEFAULT_LINKED } from './remote/domain/RemoteDevicePolicyModels';
import { settingsStore, type DeviceSession } from '../settingsStore';
import { devicePolicy } from './remote/data/devicePolicy';

type BarcodeDetectorCtor = new (opts?: { formats?: string[] }) => {
  detect: (source: ImageBitmapSource) => Promise<Array<{ rawValue?: string }>>;
};

function getBarcodeDetectorCtor(): BarcodeDetectorCtor | undefined {
  return (window as unknown as { BarcodeDetector?: BarcodeDetectorCtor }).BarcodeDetector;
}

function parseDeviceLinkUri(raw: string): { sid: string; fp?: string } | null {
  const trimmed = raw.trim();
  if (!trimmed) return null;

  if (/^anongram:\/\//i.test(trimmed) || /^https?:\/\//i.test(trimmed)) {
    try {
      const normalized = trimmed.replace(/^anongram:\/\//i, 'https://anongram.local/');
      const url = new URL(normalized);
      const sid = (url.searchParams.get('sid') ?? url.searchParams.get('sessionId') ?? '').trim();
      const fp = (url.searchParams.get('fp') ?? url.searchParams.get('fingerprint') ?? '').trim();
      if (!sid) return null;
      return fp ? { sid, fp } : { sid };
    } catch {
      return null;
    }
  }

  if (trimmed.includes('sid=')) {
    const params = new URLSearchParams(trimmed.replace(/^\?/, ''));
    const sid = (params.get('sid') ?? '').trim();
    const fp = (params.get('fp') ?? '').trim();
    if (!sid) return null;
    return fp ? { sid, fp } : { sid };
  }

  if (/^[A-Za-z0-9_-]{8,128}$/.test(trimmed)) {
    return { sid: trimmed };
  }

  return null;
}

interface DisplayDevice {
  id: string;
  deviceName: string;
  platform: string;
  role: string;
  lastSeenAt?: number;
  lastActiveText?: string;
  isCurrent: boolean;
  isFromServer: boolean;
}

function hasMasterSeed(identity: AnonIdentity | null | undefined): boolean {
  return Boolean(identity?.seedPhrase && identity.seedPhrase.length >= 12);
}

function masterDeviceIdOf(identity: AnonIdentity): string {
  const stored = (identity.masterDeviceIdHex || '').trim().toLowerCase();
  if (/^[0-9a-f]{32}$/.test(stored)) return stored;
  if (hasMasterSeed(identity)) {
    try {
      return NativeCryptoBridge.deriveIdentity24(identity.seedPhrase.join(' ')).masterDeviceIdHex
        .trim()
        .toLowerCase();
    } catch {
      return '';
    }
  }
  return '';
}

function currentDeviceIdOf(identity: AnonIdentity): string {
  return (identity.deviceIdHex || masterDeviceIdOf(identity) || '').trim().toLowerCase();
}

async function buildDevicesReadHeaders(identity: AnonIdentity): Promise<Record<string, string> | undefined> {
  const ts = String(Math.floor(Date.now() / 1000));
  const publicId = identity.publicId.trim().toLowerCase();
  try {
    if (hasMasterSeed(identity)) {
      const sig = await signHybridAuth(identity.seedPhrase, 'devices_list', publicId, ts, publicId);
      return {
        'X-AnonGram-PublicId': publicId,
        'X-AnonGram-DeviceId': currentDeviceIdOf(identity) || 'master',
        'X-AnonGram-Ts': ts,
        'X-AnonGram-Sig': sig.ed25519Hex,
      };
    }
    if (identity.deviceSeedHex && identity.deviceIdHex) {
      return {
        'X-AnonGram-PublicId': publicId,
        'X-AnonGram-DeviceId': identity.deviceIdHex.trim().toLowerCase(),
        'X-AnonGram-Ts': ts,
        'X-AnonGram-Sig': signDeviceAuthHex(identity.deviceSeedHex, 'devices_list', publicId, ts, publicId),
      };
    }
  } catch {
    return undefined;
  }
  return undefined;
}

function passportEntriesFromServer(
  identity: AnonIdentity,
  devices: AccountDeviceDto[],
  revoked: Array<{ deviceIdHex: string; addedAt?: number }> = [],
): PassportDeviceEntry[] {
  const now = Math.floor(Date.now() / 1000);
  const masterId = masterDeviceIdOf(identity);
  const masterVk = (identity.masterVkHex || identity.ed25519PublicKey || '').trim().toLowerCase();
  const entries: PassportDeviceEntry[] = [];
  const seen = new Set<string>();

  const push = (entry: PassportDeviceEntry) => {
    const id = entry.deviceIdHex.trim().toLowerCase();
    if (!id || seen.has(id)) return;
    seen.add(id);
    entries.push({ ...entry, deviceIdHex: id, ed25519VkHex: entry.ed25519VkHex.trim().toLowerCase() });
  };

  if (masterId && masterVk) {
    push({
      deviceIdHex: masterId,
      ed25519VkHex: masterVk,
      mldsaVkBase64: identity.mldsaVkBase64 ?? '',
      addedAt: identity.createdAt ? Math.floor(identity.createdAt / 1000) : now,
      revoked: false,
    });
  }

  for (const device of devices) {
    const id = device.deviceIdHex.trim().toLowerCase();
    const isMaster = device.role === 'master' || id === masterId;
    push({
      deviceIdHex: id,
      ed25519VkHex: (device.devicePkHex || (isMaster ? masterVk : '')).trim().toLowerCase(),
      mldsaVkBase64: isMaster ? identity.mldsaVkBase64 ?? '' : '',
      addedAt: device.addedAt ?? now,
      revoked: Boolean(device.revoked),
    });
  }

  for (const device of revoked) {
    const id = device.deviceIdHex.trim().toLowerCase();
    const existing = entries.find((item) => item.deviceIdHex === id);
    if (existing) {
      existing.revoked = true;
    } else {
      push({
        deviceIdHex: id,
        ed25519VkHex: id === masterId ? masterVk : id.padEnd(64, '0').slice(0, 64),
        mldsaVkBase64: '',
        addedAt: device.addedAt ?? now,
        revoked: true,
      });
    }
  }

  return entries.filter((entry) => /^[0-9a-f]{32}$/.test(entry.deviceIdHex) && /^[0-9a-f]{64}$/.test(entry.ed25519VkHex));
}

async function loadPassportDevices(identity: AnonIdentity): Promise<PassportDeviceEntry[]> {
  const headers = await buildDevicesReadHeaders(identity);
  const listed = await AuthRemoteApi.getAccountDevices(identity.publicId, headers);
  return passportEntriesFromServer(identity, listed.devices, listed.revokedDevices);
}

type WsStatus = 'connected' | 'connecting' | 'disconnected';

function getRelayWsStatus(isLoading: boolean, offlineFallback: boolean): WsStatus {
  const raw = relayWsClient.getStatus();
  if (raw === 'connected') return 'connected';
  if (raw === 'connecting') return 'connecting';
  if (raw === 'disconnected') return 'disconnected';
  if (typeof navigator !== 'undefined' && !navigator.onLine) return 'disconnected';
  if (isLoading) return 'connecting';
  return offlineFallback ? 'disconnected' : 'connected';
}

function platformIcon(platform: string): SVGSVGElement {
  const p = platform.trim().toLowerCase();
  if (p.includes('web') || p.includes('browser')) return icons.globe(20);
  if (p.includes('desktop') || p.includes('linux') || p.includes('mac') || p.includes('win')) {
    return icons.shield(20);
  }
  return icons.phone(20);
}

function formatPlatformLabel(platform?: string): string {
  const p = (platform ?? '').trim().toLowerCase();
  if (!p) return 'Unknown';
  if (p === 'android') return 'Android';
  if (p === 'ios') return 'iOS';
  if (p === 'web') return 'Web';
  if (p === 'desktop') return 'Desktop';
  return p.charAt(0).toUpperCase() + p.slice(1);
}

export function createDevicesSettingsScreen(): HTMLElement {
  const root = el('div', { class: 'ag-settings-content' });

  let remoteDevices: AccountDeviceDto[] | null = null;
  let revokedDevices: Array<{ deviceIdHex: string; deviceName?: string; platform?: string; revokedAt?: number; addedAt?: number }> = [];
  let remoteControlId: string | null = null;
  let remoteScreen: TransitionScreen | null = null;
  let remoteSwipeCleanup: (() => void) | null = null;
  let closingRemote = false;
  let sessionTtlSecs: number | undefined;
  let loading = false;
  let offlineFallback = false;
  let busyDeviceId: string | null = null;
  let revokingOthers = false;
  let busyTtlSecs: number | null = null;
  let linkInputValue = '';
  let linkingDevice = false;
  let scannerActive = false;
  let cameraStream: MediaStream | null = null;
  let scanRafId: number | null = null;
  let disposed = false;

  const stopQrScanner = (rerender = false): void => {
    if (scanRafId !== null) {
      cancelAnimationFrame(scanRafId);
      scanRafId = null;
    }
    if (cameraStream) {
      for (const track of cameraStream.getTracks()) {
        track.stop();
      }
      cameraStream = null;
    }
    if (scannerActive) {
      scannerActive = false;
      if (rerender && !disposed) render();
    }
  };

  const formatLastSeen = (tsSeconds?: number): string => {
    const s = SettingsI18n.current;
    if (!tsSeconds || tsSeconds <= 0) return '';
    const diff = Math.max(0, Math.floor(Date.now() / 1000) - tsSeconds);
    if (diff < 60) return s.devicesJustNow;
    const locale = i18nStore.language === 'ru' ? 'ru-RU' : 'en-US';
    return new Date(tsSeconds * 1000).toLocaleString(locale, {
      month: 'short',
      day: 'numeric',
      hour: '2-digit',
      minute: '2-digit',
    });
  };

  const loadDevices = async (): Promise<void> => {
    const identity = authStore.identity;
    if (!identity?.publicId) {
      remoteDevices = null;
      loading = false;
      offlineFallback = false;
      render();
      return;
    }

    loading = true;
    offlineFallback = false;
    render();

    try {
      const headers = await buildDevicesReadHeaders(identity);
      const res = await AuthRemoteApi.getAccountDevices(identity.publicId, headers);
      if (disposed) return;
      remoteDevices = res.devices.filter((d) => !d.revoked);
      revokedDevices = res.revokedDevices ?? [];
      const selfId = currentDeviceIdOf(identity);
      const self = remoteDevices.find((d) => d.deviceIdHex.toLowerCase() === selfId);
      if (self?.policy) {
        const { localDevicePermissionsStore } = await import('./remote/data/LocalDevicePermissionsStore');
        localDevicePermissionsStore.applyRemotePolicy(identity.publicId, self.policy);
      }
      if (typeof res.sessionAutoTerminateSecs === 'number') {
        sessionTtlSecs = res.sessionAutoTerminateSecs;
      }
      offlineFallback = false;
    } catch (err) {
      if (disposed) return;
      if (isNetworkFailure(err) || err instanceof Error) {
        offlineFallback = true;
        remoteDevices = null;
      }
    } finally {
      if (!disposed) {
        loading = false;
        render();
      }
    }
  };

  const handleRevokeDevice = async (deviceIdHex: string): Promise<void> => {
    const s = SettingsI18n.current;
    const identity = authStore.identity;
    if (!identity?.publicId || !hasMasterSeed(identity)) {
      showToast(s.devicesLiteNotice);
      return;
    }

    busyDeviceId = deviceIdHex;
    render();

    try {
      const nonce = await AuthRemoteApi.fetchChallenge(identity.publicId, 'device_revoke');
      const passport = await AuthRemoteApi.fetchPassport(identity.publicId).catch(() => null);
      const currentVersion = typeof passport?.version === 'number' ? passport.version : 1;
      const nextVersion = Math.max(2, currentVersion + 1);
      const cleanHandle = identity.username ? identity.username.replace(/^@+/, '') : null;
      const devices = (await loadPassportDevices(identity)).map((device) =>
        device.deviceIdHex === deviceIdHex.trim().toLowerCase() ? { ...device, revoked: true } : device,
      );

      const passportBlobBase64 = await buildSignedPassportBase64(
        identity.seedPhrase,
        nextVersion,
        identity.displayName,
        cleanHandle,
        devices,
      );
      const sig = await signHybridAuth(
        identity.seedPhrase,
        'device_revoke',
        identity.publicId,
        nonce,
        deviceIdHex,
      );

      await AuthRemoteApi.revokeDevice({
        publicId: identity.publicId,
        revokedDeviceIdHex: deviceIdHex,
        nonce,
        ed25519Hex: sig.ed25519Hex,
        mldsaBase64: sig.mldsaBase64,
        passportBlobBase64,
      });

      showToast(s.sessionTerminatedToast);
      await loadDevices();
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      showToast(`${s.devicesRevokeFailed}: ${msg}`);
    } finally {
      if (!disposed) {
        busyDeviceId = null;
        render();
      }
    }
  };

  const handleRevokeOthers = async (keepDeviceIdHex: string): Promise<void> => {
    const s = SettingsI18n.current;
    const identity = authStore.identity;
    if (!identity?.publicId || !hasMasterSeed(identity)) {
      showToast(s.devicesLiteNotice);
      return;
    }
    if (!window.confirm(s.terminateOthersConfirm)) return;

    revokingOthers = true;
    render();

    try {
      const nonce = await AuthRemoteApi.fetchChallenge(identity.publicId, 'device_revoke_others');
      const passport = await AuthRemoteApi.fetchPassport(identity.publicId).catch(() => null);
      const currentVersion = typeof passport?.version === 'number' ? passport.version : 1;
      const nextVersion = Math.max(2, currentVersion + 1);
      const cleanHandle = identity.username ? identity.username.replace(/^@+/, '') : null;
      const keep = keepDeviceIdHex.trim().toLowerCase();
      const masterId = masterDeviceIdOf(identity);
      const devices = (await loadPassportDevices(identity)).map((device) =>
        device.deviceIdHex === keep || device.deviceIdHex === masterId
          ? device
          : { ...device, revoked: true },
      );

      const passportBlobBase64 = await buildSignedPassportBase64(
        identity.seedPhrase,
        nextVersion,
        identity.displayName,
        cleanHandle,
        devices,
      );
      const sig = await signHybridAuth(
        identity.seedPhrase,
        'device_revoke_others',
        identity.publicId,
        nonce,
        keepDeviceIdHex,
      );

      await AuthRemoteApi.revokeOtherDevices({
        publicId: identity.publicId,
        keepDeviceIdHex,
        nonce,
        ed25519Hex: sig.ed25519Hex,
        mldsaBase64: sig.mldsaBase64,
        passportBlobBase64,
      });

      showToast(s.sessionTerminatedToast);
      await loadDevices();
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      showToast(`${s.devicesRevokeFailed}: ${msg}`);
    } finally {
      if (!disposed) {
        revokingOthers = false;
        render();
      }
    }
  };

  const handleLinkDevice = async (rawUri = linkInputValue): Promise<void> => {
    const s = SettingsI18n.current;
    const identity = authStore.identity;
    const canApproveAsMaster = hasMasterSeed(identity);
    const canApproveAsLinked = Boolean(identity?.deviceSeedHex && identity.deviceIdHex);
    if (!canApproveAsMaster) {
      const { devicePolicy, denyIf } = await import('./remote/data/devicePolicy');
      if (denyIf('canManageDevices', devicePolicy().canManageDevices)) return;
    }
    if (!identity?.publicId || (!canApproveAsMaster && !canApproveAsLinked)) {
      showToast(s.devicesLiteNotice);
      return;
    }

    const parsed = parseDeviceLinkUri(rawUri);
    if (!parsed) {
      showToast(s.linkDeviceInvalidUri);
      return;
    }

    linkingDevice = true;
    render();

    try {
      const session = await AuthRemoteApi.fetchLinkSession(parsed.sid);
      if (disposed) return;
      if (session.status !== 'pending' || !session.ephemeralKemPkB64) {
        throw new Error(s.linkDeviceSessionNotPending);
      }
      if (
        parsed.fp &&
        session.fingerprintHex &&
        parsed.fp.toLowerCase() !== session.fingerprintHex.toLowerCase()
      ) {
        throw new Error(s.linkDeviceFpMismatch);
      }

      const { deviceIdHex, devicePkHex, deviceSeedHex } = generateDeviceKeypair();
      const snapshot = chatStore.exportTransferSnapshot();
      const bootstrapPayload = {
        formatVersion: 1,
        version: 1,
        credentials: {
          publicId: identity.publicId,
          masterVkHex: identity.masterVkHex || identity.ed25519PublicKey,
          pqMasterVkHex: identity.pqMasterVkHex,
          mldsaVkBase64: identity.mldsaVkBase64,
          handle: identity.username,
          nickname: identity.displayName,
          displayName: identity.displayName,
          deviceIdHex,
          deviceSeedHex,
          avatarUri: identity.avatarUrl,
        },
        profile: {
          displayName: identity.displayName,
          handle: identity.username,
          bio: identity.bio,
          avatarUrl: identity.avatarUrl,
        },
        contacts: contactsStore.getAll(),
        chats: snapshot.threads.map((thread) => ({
          ...thread,
          chatId: thread.id === 'saved' || thread.isSavedMessages ? thread.id : `dm_${thread.id}`,
          messages: snapshot.messagesByChat[thread.id] ?? [],
        })),
        messagesByChat: snapshot.messagesByChat,
      };

      const plainBytes = new TextEncoder().encode(JSON.stringify(bootstrapPayload));
      const encryptedArchive = sealTransferArchiveAgdt(session.ephemeralKemPkB64, plainBytes);
      const encryptedArchiveB64 = bytesToBase64(encryptedArchive);

      if (canApproveAsMaster) {
        const nonce = await AuthRemoteApi.fetchChallenge(identity.publicId, 'update_passport');
        const passport = await AuthRemoteApi.fetchPassport(identity.publicId).catch(() => null);
        const currentVersion = typeof passport?.version === 'number' ? passport.version : 1;
        const nextVersion = Math.max(2, currentVersion + 1);
        const cleanHandle = identity.username ? identity.username.replace(/^@+/, '') : null;
        const devices = await loadPassportDevices(identity).catch(() =>
          passportEntriesFromServer(identity, [], []),
        );
        devices.push({
          deviceIdHex: deviceIdHex.trim().toLowerCase(),
          ed25519VkHex: devicePkHex.trim().toLowerCase(),
          mldsaVkBase64: '',
          addedAt: Math.floor(Date.now() / 1000),
          revoked: false,
        });

        const passportBlobBase64 = await buildSignedPassportBase64(
          identity.seedPhrase,
          nextVersion,
          identity.displayName,
          cleanHandle,
          devices,
        );
        const sig = await signHybridAuth(
          identity.seedPhrase,
          'update_passport',
          identity.publicId,
          nonce,
          String(nextVersion),
        );

        await AuthRemoteApi.approveDeviceLink({
          sessionId: parsed.sid,
          publicId: identity.publicId,
          nonce,
          ed25519Hex: sig.ed25519Hex,
          mldsaBase64: sig.mldsaBase64,
          passportBlobBase64,
          newDeviceIdHex: deviceIdHex,
          newDevicePkHex: devicePkHex,
          newDeviceName: session.deviceName || undefined,
          platform: session.platform || undefined,
          appVersion: session.appVersion || undefined,
          encryptedArchiveB64,
        });
      } else {
        const headers = await buildDevicesReadHeaders(identity);
        const listed = await AuthRemoteApi.getAccountDevices(identity.publicId, headers).catch(() => null);
        const self = listed?.devices.find(
          (device) => device.deviceIdHex.toLowerCase() === identity.deviceIdHex!.trim().toLowerCase(),
        );
        if (self && self.canManageDevices === false) {
          throw new Error(s.devicesDelegatedDenied);
        }
        const nonce = await AuthRemoteApi.fetchChallenge(identity.publicId, 'approve_link_delegated');
        const extra = `${parsed.sid.trim().toLowerCase()}|${deviceIdHex.trim().toLowerCase()}|${devicePkHex.trim().toLowerCase()}`;
        const sigHex = signDeviceAuthHex(
          identity.deviceSeedHex!,
          'approve_link_delegated',
          identity.publicId,
          nonce,
          extra,
        );
        await AuthRemoteApi.approveDeviceLinkDelegated({
          sessionId: parsed.sid,
          publicId: identity.publicId,
          nonce,
          approverDeviceIdHex: identity.deviceIdHex!.trim().toLowerCase(),
          approverEd25519Hex: sigHex,
          newDeviceIdHex: deviceIdHex,
          newDevicePkHex: devicePkHex,
          newDeviceName: session.deviceName || undefined,
          platform: session.platform || undefined,
          appVersion: session.appVersion || undefined,
          encryptedArchiveB64,
        });
      }

      if (disposed) return;
      linkInputValue = '';
      showToast(s.linkDeviceSuccessToast(session.deviceName || formatPlatformLabel(session.platform)));
      await loadDevices();
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      showToast(`${s.linkDeviceFailed}: ${msg}`);
    } finally {
      if (!disposed) {
        linkingDevice = false;
        render();
      }
    }
  };

  const startQrScanner = async (container: HTMLElement): Promise<void> => {
    const s = SettingsI18n.current;
    const DetectorCtor = getBarcodeDetectorCtor();
    if (!navigator.mediaDevices?.getUserMedia || !DetectorCtor) {
      showToast(s.linkDeviceCameraUnsupported);
      stopQrScanner(true);
      return;
    }

    try {
      const stream = await navigator.mediaDevices.getUserMedia({
        video: { facingMode: 'environment' },
        audio: false,
      });
      if (disposed || !scannerActive) {
        for (const t of stream.getTracks()) t.stop();
        return;
      }
      cameraStream = stream;
      const video = el('video', {
        class: 'ag-qr-video',
        autoplay: 'true',
        muted: 'true',
        playsinline: 'true',
      }) as HTMLVideoElement;
      video.srcObject = stream;
      await video.play().catch(() => {});

      clear(container);
      container.append(video, el('div', { class: 'ag-qr-reticle' }));

      const detector = new DetectorCtor({ formats: ['qr_code'] });
      const tick = async () => {
        if (disposed || !scannerActive || !cameraStream) return;
        if (video.readyState >= 2) {
          try {
            const codes = await detector.detect(video);
            for (const code of codes) {
              const raw = code.rawValue?.trim() ?? '';
              if (raw && parseDeviceLinkUri(raw)) {
                linkInputValue = raw;
                stopQrScanner(true);
                void handleLinkDevice(raw);
                return;
              }
            }
          } catch {
            // ignore frame decode errors
          }
        }
        scanRafId = requestAnimationFrame(() => {
          void tick();
        });
      };
      scanRafId = requestAnimationFrame(() => {
        void tick();
      });
    } catch {
      showToast(s.linkDeviceCameraError);
      stopQrScanner(true);
    }
  };

  const handleUpdateSessionTtl = async (ttlSecs: number): Promise<void> => {
    const s = SettingsI18n.current;
    const identity = authStore.identity;
    if (!identity?.publicId || !hasMasterSeed(identity)) {
      showToast(s.devicesLiteNotice);
      return;
    }

    busyTtlSecs = ttlSecs;
    render();

    try {
      const nonce = await AuthRemoteApi.fetchChallenge(identity.publicId, 'session_ttl');
      const sig = await signHybridAuth(
        identity.seedPhrase,
        'session_ttl',
        identity.publicId,
        nonce,
        String(ttlSecs),
      );
      const res = await AuthRemoteApi.updateSessionTtl({
        publicId: identity.publicId,
        ttlSecs,
        nonce,
        ed25519Hex: sig.ed25519Hex,
        mldsaBase64: sig.mldsaBase64,
      });
      if (disposed) return;
      sessionTtlSecs = res.sessionAutoTerminateSecs ?? ttlSecs;
      showToast(s.sessionTtlUpdatedToast);
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      showToast(`${s.sessionTtlFailed}: ${msg}`);
    } finally {
      if (!disposed) {
        busyTtlSecs = null;
        render();
      }
    }
  };

  const renderDeviceRow = (dev: DisplayDevice, canRevoke: boolean) => {
    const s = SettingsI18n.current;
    const roleLabel = dev.role === 'master' ? s.devicesMasterRole : s.devicesLinkedRole;
    const lastSeenStr = dev.lastSeenAt
      ? s.devicesLastSeen(formatLastSeen(dev.lastSeenAt))
      : dev.lastActiveText ?? '';
    const metaParts = [formatPlatformLabel(dev.platform), roleLabel];
    if (lastSeenStr && !dev.isCurrent) metaParts.push(lastSeenStr);

    const isBusy = busyDeviceId === dev.id || revokingOthers;

    return el(
      'div',
      { class: 'ag-session-row' },
      el('div', { class: 'ag-session-row__icon' }, platformIcon(dev.platform)),
      el(
        'div',
        { class: 'ag-session-row__info' },
        el('div', { class: 'ag-session-row__title' }, dev.deviceName),
        el('div', { class: 'ag-session-row__meta' }, metaParts.join(' • ')),
      ),
      dev.isCurrent
        ? el('span', { class: 'ag-badge-pill' }, s.onlineStatus)
        : canRevoke
          ? el(
              'button',
              {
                class: 'ag-chip ag-danger-btn',
                disabled: isBusy ? 'true' : undefined,
                onClick: () => {
                  if (dev.isFromServer) {
                    void handleRevokeDevice(dev.id);
                  } else {
                    settingsStore.terminateSession(dev.id);
                    showToast(s.sessionTerminatedToast);
                  }
                },
              },
              isBusy ? '…' : s.terminateSession,
            )
          : el('span', { class: 'ag-settings-row__badge' }, roleLabel),
    );
  };

  const getNavConfig = (): NavigationTransitionConfig => {
    const prefs = settingsStore.all;
    const animationsOn = prefs.animationsEnabled && prefs.screenTransitionsEnabled && !prefs.reduceMotion;
    const speedMap: Record<string, number> = { '0.5x': 0.5, '1.0x': 1, '1.5x': 1.5, '2.0x': 2 };
    return {
      ...defaultNavigationConfig,
      transitionType: animationsOn ? prefs.transitionType : 'INSTANT',
      speedMultiplier: speedMap[prefs.animationSpeed] ?? 1,
    };
  };

  const teardownRemote = () => {
    remoteSwipeCleanup?.();
    remoteSwipeCleanup = null;
    remoteScreen?.el.remove();
    remoteScreen = null;
    closingRemote = false;
    backHistory.remove('devices:remote-control');
  };

  const closeRemoteControl = () => {
    if (!remoteControlId || closingRemote) return;
    const screen = remoteScreen;
    closingRemote = true;
    backHistory.remove('devices:remote-control');
    const finish = () => {
      remoteControlId = null;
      teardownRemote();
      render();
    };
    if (!screen) {
      finish();
      return;
    }
    void closeOverlay(screen, finish);
  };

  const openRemoteControl = (deviceId: string) => {
    remoteControlId = deviceId;
    render();
  };

  const render = () => {
    if (remoteControlId) {
      const device = remoteDevices?.find((d) => d.deviceIdHex === remoteControlId);
      if (device) {
        const policy = policyFromUnknown(device.policy ?? device, DEFAULT_LINKED);
        const content = createDeviceRemoteControlScreen({
          deviceName: device.deviceName?.trim() || device.deviceIdHex.slice(0, 8),
          deviceId: device.deviceIdHex,
          devicePkHex: device.devicePkHex,
          policy,
          canEdit: hasMasterSeed(authStore.identity),
          onBack: () => closeRemoteControl(),
          onPolicy: (next) => {
            device.policy = { ...next };
          },
        });
        if (!remoteScreen) {
          clear(root);
          remoteScreen = createTransitionScreen(content, getNavConfig, 'ag-device-remote');
          remoteSwipeCleanup = swipeBackGesture(remoteScreen.el, {
            enabled: () => Boolean(remoteControlId) && !closingRemote,
            onDragStart: () => remoteScreen?.setExiting(true),
            onDragProgress: (p) => remoteScreen?.setProgress(p),
            onDragEnd: (shouldClose) => {
              if (!remoteScreen) return;
              if (shouldClose) closeRemoteControl();
              else {
                void snapBackOverlay(remoteScreen, () => remoteScreen?.setExiting(false));
              }
            },
          });
          backHistory.push({
            id: 'devices:remote-control',
            tag: 'overlay',
            onBack: () => closeRemoteControl(),
          });
          void openOverlay(remoteScreen, () => {
            root.appendChild(remoteScreen!.el);
          });
        } else {
          remoteScreen.el.replaceChildren(content);
        }
        return;
      }
      remoteControlId = null;
      teardownRemote();
    }
    teardownRemote();
    clear(root);
    const s = SettingsI18n.current;
    const identity = authStore.identity;
    const masterSeed = hasMasterSeed(identity);
    const canLink =
      masterSeed ||
      (Boolean(identity?.deviceSeedHex && identity.deviceIdHex) && devicePolicy().canManageDevices);
    const currentDeviceId = identity ? currentDeviceIdOf(identity) || identity.publicId.slice(0, 32) : '';

    // 0. Relay WebSocket / Connection Status Card
    const wsStatus = getRelayWsStatus(loading, offlineFallback);
    const wsLabel =
      wsStatus === 'connected'
        ? s.devicesWsConnected
        : wsStatus === 'connecting'
          ? s.devicesWsConnecting
          : s.devicesWsDisconnected;

    root.appendChild(
      el(
        'div',
        { class: 'ag-card ag-settings-card' },
        el(
          'div',
          { style: 'display:flex;align-items:center;justify-content:space-between;gap:12px' },
          el(
            'div',
            { style: 'display:flex;align-items:center;gap:8px;font-size:13px' },
            el('span', { style: 'color:var(--ag-text-secondary)' }, s.devicesConnectionLabel),
            el('span', { class: 'ag-badge-pill' }, wsLabel),
          ),
          el(
            'button',
            {
              class: 'ag-chip',
              disabled: loading ? 'true' : undefined,
              onClick: () => void loadDevices(),
            },
            loading ? '…' : s.devicesRefreshBtn,
          ),
        ),
        offlineFallback
          ? el(
              'div',
              { style: 'font-size:12px;color:var(--ag-text-secondary)' },
              s.devicesOfflineFallback,
            )
          : null,
      ),
    );

    if (!masterSeed && identity?.publicId) {
      root.appendChild(
        el(
          'div',
          {
            class: 'ag-card ag-settings-card',
            style: 'font-size:13px;color:var(--ag-text-secondary)',
          },
          s.devicesLinkedManageNotice,
        ),
      );
    }

    // Build current + other devices list (server first, settingsStore fallback if offline)
    let currentDevice: DisplayDevice;
    let otherDevices: DisplayDevice[];

    if (remoteDevices !== null) {
      const matched = remoteDevices.find(
        (d) => d.deviceIdHex.toLowerCase() === currentDeviceId,
      );
      currentDevice = matched
        ? {
            id: matched.deviceIdHex,
            deviceName: matched.deviceName?.trim() || 'AnonGram Web',
            platform: matched.platform || 'web',
            role: matched.role || (masterSeed ? 'master' : 'linked'),
            lastSeenAt: matched.lastSeenAt,
            isCurrent: true,
            isFromServer: true,
          }
        : {
            id: currentDeviceId || 'web-current',
            deviceName: 'AnonGram Web',
            platform: 'web',
            role: masterSeed ? 'master' : 'linked',
            isCurrent: true,
            isFromServer: true,
          };

      otherDevices = remoteDevices
        .filter((d) => d.deviceIdHex.toLowerCase() !== currentDeviceId)
        .map((d) => ({
          id: d.deviceIdHex,
          deviceName: d.deviceName?.trim() || `Device ${d.deviceIdHex.slice(0, 8)}`,
          platform: d.platform || 'unknown',
          role: d.role || 'linked',
          lastSeenAt: d.lastSeenAt,
          isCurrent: false,
          isFromServer: true,
        }));
    } else {
      const allSessions: DeviceSession[] = settingsStore.sessions;
      const cur = allSessions.find((x) => x.isCurrent) ?? allSessions[0];
      currentDevice = {
        id: cur?.id ?? 'web-current',
        deviceName: cur?.deviceName ?? 'AnonGram Web',
        platform: cur?.platform ?? 'web',
        role: masterSeed ? 'master' : 'linked',
        lastActiveText: cur?.lastActive,
        isCurrent: true,
        isFromServer: false,
      };
      otherDevices = allSessions
        .filter((x) => !x.isCurrent)
        .map((x) => ({
          id: x.id,
          deviceName: x.deviceName,
          platform: x.platform,
          role: 'linked',
          lastActiveText: x.lastActive,
          isCurrent: false,
          isFromServer: false,
        }));
    }

    // 1. Current Session
    root.appendChild(
      el(
        'div',
        { class: 'ag-card ag-settings-card' },
        el('div', { class: 'ag-section-label' }, s.currentSession),
        (() => {
          const row = renderDeviceRow(currentDevice, false);
          row.addEventListener('click', (event) => {
            const target = event.target as HTMLElement | null;
            if (target?.closest('button')) return;
            if (!currentDevice.isFromServer) return;
            openRemoteControl(currentDevice.id);
          });
          return row;
        })(),
      ),
    );

    // 2. Other Linked Devices
    const othersCard = el(
      'div',
      { class: 'ag-card ag-settings-card' },
      el('div', { class: 'ag-section-label' }, s.otherSessionsTitle),
    );

    if (loading && remoteDevices === null) {
      othersCard.appendChild(
        el('div', { style: 'font-size:13px;color:var(--ag-text-secondary);padding:6px 0' }, s.devicesLoading),
      );
    } else if (otherDevices.length === 0) {
      othersCard.appendChild(
        el('div', { style: 'font-size:13px;color:var(--ag-text-secondary);padding:6px 0' }, s.noOtherSessions),
      );
    } else {
      const list = el('div', { class: 'ag-settings-group', style: 'margin:0' });
      for (const dev of otherDevices) {
        const canRevoke =
          dev.isFromServer ? masterSeed && dev.role !== 'master' : true;
        const row = renderDeviceRow(dev, canRevoke);
        row.addEventListener('click', (event) => {
          const target = event.target as HTMLElement | null;
          if (target?.closest('button')) return;
          if (!dev.isFromServer) return;
          openRemoteControl(dev.id);
        });
        list.appendChild(row);
      }
      othersCard.appendChild(list);

      const hasRevokable = otherDevices.some((d) =>
        d.isFromServer ? masterSeed && d.role !== 'master' : true,
      );
      if (hasRevokable) {
        othersCard.appendChild(
          el(
            'button',
            {
              class: 'ag-pill-btn ag-pill-btn--secondary ag-danger-btn',
              disabled: revokingOthers ? 'true' : undefined,
              onClick: () => {
                if (remoteDevices !== null && currentDeviceId) {
                  void handleRevokeOthers(currentDeviceId);
                } else if (window.confirm(s.terminateOthersConfirm)) {
                  settingsStore.terminateOtherSessions();
                  showToast(s.sessionTerminatedToast);
                }
              },
            },
            revokingOthers ? '…' : s.terminateOthersBtn,
          ),
        );
      }
    }

    root.appendChild(othersCard);

    if (revokedDevices.length > 0) {
      const history = el(
        'div',
        { class: 'ag-card ag-settings-card' },
        el(
          'div',
          { class: 'ag-section-label' },
          i18nStore.language === 'ru' ? 'История сеансов' : 'Session history',
        ),
      );
      for (const item of revokedDevices) {
        history.appendChild(
          el(
            'div',
            { class: 'ag-session-row' },
            el(
              'div',
              { class: 'ag-session-row__info' },
              el('div', { class: 'ag-session-row__title' }, item.deviceName?.trim() || item.deviceIdHex.slice(0, 8)),
              el(
                'div',
                { class: 'ag-session-row__meta' },
                i18nStore.language === 'ru' ? 'Отозвано' : 'Revoked',
              ),
            ),
            masterSeed
              ? el(
                  'button',
                  {
                    class: 'ag-chip ag-danger-btn',
                    type: 'button',
                    onClick: () => {
                      void (async () => {
                        const identity = authStore.identity;
                        if (!identity?.seedPhrase?.length) return;
                        const ids = [item.deviceIdHex.trim().toLowerCase()].sort();
                        const nonce = await AuthRemoteApi.fetchChallenge(identity.publicId, 'delete_session_history');
                        const sig = await signHybridAuth(
                          identity.seedPhrase,
                          'delete_session_history',
                          identity.publicId,
                          nonce,
                          ids.join(','),
                        );
                        await AuthRemoteApi.deleteSessionHistory({
                          publicId: identity.publicId,
                          deviceIds: ids,
                          nonce,
                          ed25519Hex: sig.ed25519Hex,
                          mldsaBase64: sig.mldsaBase64,
                        });
                        revokedDevices = revokedDevices.filter((row) => row.deviceIdHex !== item.deviceIdHex);
                        render();
                      })();
                    },
                  },
                  i18nStore.language === 'ru' ? 'Удалить' : 'Delete',
                )
              : null,
          ),
        );
      }
      root.appendChild(history);
    }

    // 3. Link a Device (AGDT v1)
    if (!canLink) {
      root.appendChild(
        el(
          'div',
          { class: 'ag-card ag-settings-card', style: 'font-size:14px;color:var(--ag-text-secondary);' },
          i18nStore.language === 'ru'
            ? 'Привязка устройств запрещена на этом устройстве'
            : 'Linking devices is disabled on this device',
        ),
      );
    }
    const linkInput = el('input', {
      class: 'ag-input',
      type: 'text',
      value: linkInputValue,
      placeholder: s.linkDevicePlaceholder,
      disabled: linkingDevice ? 'true' : undefined,
      onInput: (e: Event) => {
        linkInputValue = (e.target as HTMLInputElement).value;
      },
      onKeydown: (e: Event) => {
        if ((e as KeyboardEvent).key === 'Enter' && !linkingDevice) {
          void handleLinkDevice();
        }
      },
    }) as HTMLInputElement;

    const linkCard = el(
      'div',
      { class: 'ag-card ag-settings-card' },
      el('div', { class: 'ag-section-label' }, s.linkDeviceTitle),
      el('div', { style: 'font-size:13px;color:var(--ag-text-secondary)' }, s.linkDeviceDesc),
      linkInput,
    );

    if (scannerActive) {
      const scannerBox = el('div', { class: 'ag-qr-scanner-box' });
      linkCard.appendChild(scannerBox);
      void startQrScanner(scannerBox);
    }

    linkCard.appendChild(
      el(
        'div',
        { class: 'ag-chips-wrap' },
        el(
          'button',
          {
            class: 'ag-chip',
            type: 'button',
            disabled: linkingDevice ? 'true' : undefined,
            onClick: async () => {
              try {
                const clip = await navigator.clipboard.readText();
                if (clip.trim()) {
                  linkInputValue = clip.trim();
                  linkInput.value = linkInputValue;
                }
              } catch {
                // ignore clipboard permission errors
              }
            },
          },
          s.linkDevicePasteBtn,
        ),
        el(
          'button',
          {
            class: 'ag-chip',
            type: 'button',
            disabled: linkingDevice ? 'true' : undefined,
            onClick: () => {
              if (scannerActive) {
                stopQrScanner(true);
              } else {
                scannerActive = true;
                render();
              }
            },
          },
          scannerActive ? s.linkDeviceStopScanBtn : s.linkDeviceScanQrBtn,
        ),
      ),
    );

    linkCard.appendChild(
      el(
        'button',
        {
          class: 'ag-pill-btn ag-pill-btn--primary',
          type: 'button',
          disabled: linkingDevice || !canLink ? 'true' : undefined,
          onClick: () => void handleLinkDevice(),
        },
        linkingDevice ? s.linkDeviceLinkingBtn : s.linkDeviceBtn,
      ),
    );

    if (canLink) root.appendChild(linkCard);

    // 4. Session Auto-Terminate TTL
    const ttlOptions: Array<{ secs: number; label: string }> = [
      { secs: 3600, label: s.sessionTtl1h },
      { secs: 86400, label: s.sessionTtl24h },
      { secs: 604800, label: s.sessionTtl7d },
      { secs: 31536000, label: s.sessionTtlNever },
    ];

    root.appendChild(
      el(
        'div',
        { class: 'ag-card ag-settings-card' },
        el('div', { class: 'ag-section-label' }, s.sessionTtlTitle),
        el('div', { style: 'font-size:13px;color:var(--ag-text-secondary)' }, s.sessionTtlDesc),
        el(
          'div',
          { class: 'ag-chips-wrap' },
          ...ttlOptions.map((opt) => {
            const isActive = sessionTtlSecs === opt.secs;
            const isBusy = busyTtlSecs === opt.secs;
            return el(
              'button',
              {
                class: `ag-chip ${isActive ? 'is-active' : ''}`,
                type: 'button',
                disabled: busyTtlSecs !== null || !masterSeed ? 'true' : undefined,
                onClick: () => void handleUpdateSessionTtl(opt.secs),
              },
              isBusy ? '…' : opt.label,
            );
          }),
        ),
      ),
    );
  };

  const u1 = settingsStore.subscribe(render);
  const u2 = i18nStore.subscribe(render);
  const u3 = authStore.subscribe(() => {
    void loadDevices();
  });
  const u4 = relayWsClient.subscribe(render);

  render();
  void loadDevices();

  (root as unknown as { __cleanup?: () => void }).__cleanup = () => {
    disposed = true;
    stopQrScanner(false);
    teardownRemote();
    u1();
    u2();
    u3();
    u4();
  };

  return root;
}
