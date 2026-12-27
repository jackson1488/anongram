import { getApiBaseUrl } from '../../features/auth/api/AuthRemoteApi';
import { authStore, type AnonIdentity } from '../../features/auth/authStore';
import { signDeviceAuthHex, signHybridAuth } from '../crypto/identity';
import { NativeCryptoBridge } from '../crypto/NativeCryptoBridge';
import { i18nStore } from '../i18n/i18nStore';
import { showToast } from '../ui/toast';

export type RelayWsStatus = 'disconnected' | 'connecting' | 'connected';

export interface RelayWsEvent {
  type: string;
  [key: string]: unknown;
}

type RelayWsListener = (status: RelayWsStatus, event?: RelayWsEvent) => void;

const RECONNECT_BACKOFF_MS = [2000, 5000, 15000] as const;
const PING_INTERVAL_MS = 8000;

function hasSigningMaterial(identity: AnonIdentity | null): identity is AnonIdentity {
  if (!identity || !identity.publicId) return false;
  const hasSeed = Array.isArray(identity.seedPhrase) && identity.seedPhrase.length >= 12;
  const hasDeviceSeed = typeof identity.deviceSeedHex === 'string' && identity.deviceSeedHex.trim().length > 0;
  return hasSeed || hasDeviceSeed;
}

function resolveDeviceId(identity: AnonIdentity): string {
  const stored = (identity.deviceIdHex || identity.masterDeviceIdHex || '').trim().toLowerCase();
  if (/^[0-9a-f]{32}$/.test(stored)) return stored;
  if (Array.isArray(identity.seedPhrase) && identity.seedPhrase.length === 24) {
    try {
      const derived = NativeCryptoBridge.deriveIdentity24(identity.seedPhrase.join(' ')).masterDeviceIdHex.trim().toLowerCase();
      if (/^[0-9a-f]{32}$/.test(derived)) return derived;
    } catch {
      // Fall through to the public-id prefix used by older master sessions.
    }
  }
  return identity.publicId.slice(0, 32);
}

class RelayWsClient {
  private ws: WebSocket | null = null;
  private status: RelayWsStatus = 'disconnected';
  private listeners = new Set<RelayWsListener>();
  private pingTimer: number | null = null;
  private reconnectTimer: number | null = null;
  private backoffIndex = 0;
  private initialized = false;
  private activeSessionKey: string | null = null;
  private unsubAuth: (() => void) | null = null;

  init(): void {
    if (this.initialized) return;
    this.initialized = true;
    this.unsubAuth = authStore.subscribe(() => this.syncWithAuth());
    this.syncWithAuth();
  }

  dispose(): void {
    this.unsubAuth?.();
    this.unsubAuth = null;
    this.initialized = false;
    this.disconnect();
  }

  getStatus(): RelayWsStatus {
    return this.status;
  }

  subscribe(fn: RelayWsListener): () => void {
    this.listeners.add(fn);
    return () => this.listeners.delete(fn);
  }

  dispatchLocal(event: RelayWsEvent): void {
    this.emit(event);
  }

  send(payload: Record<string, unknown>): boolean {
    if (!this.ws || this.ws.readyState !== WebSocket.OPEN || this.status !== 'connected') {
      return false;
    }
    this.ws.send(JSON.stringify(payload));
    return true;
  }

  private syncWithAuth(): void {
    const isAuthed = authStore.authStatus === 'authenticated';
    const identity = authStore.identity;

    if (!isAuthed || !hasSigningMaterial(identity)) {
      this.activeSessionKey = null;
      this.disconnect();
      return;
    }

    const deviceId = resolveDeviceId(identity);
    const nextKey = `${identity.publicId}|${deviceId}`;
    if (this.activeSessionKey === nextKey && (this.ws || this.reconnectTimer !== null)) {
      return;
    }

    this.activeSessionKey = nextKey;
    this.backoffIndex = 0;
    this.disconnect();
    this.connect(identity);
  }

  private connect(identity: AnonIdentity): void {
    this.clearReconnectTimer();
    if (authStore.authStatus !== 'authenticated' || !hasSigningMaterial(identity)) {
      return;
    }

    const wsUrl = `${getApiBaseUrl().replace(/^http/, 'ws')}/ws`;
    const publicId = identity.publicId;
    const deviceId = resolveDeviceId(identity);

    this.setStatus('connecting');

    let ws: WebSocket;
    try {
      ws = new WebSocket(wsUrl);
    } catch {
      this.setStatus('disconnected');
      this.scheduleReconnect();
      return;
    }

    this.ws = ws;

    ws.onopen = () => {
      if (this.ws !== ws) return;
      ws.send(JSON.stringify({ type: 'auth_init', publicId, deviceId }));
    };

    ws.onmessage = (msgEvent: MessageEvent) => {
      if (this.ws !== ws || typeof msgEvent.data !== 'string') return;
      let parsed: RelayWsEvent;
      try {
        const raw = JSON.parse(msgEvent.data) as unknown;
        if (!raw || typeof raw !== 'object' || typeof (raw as { type?: unknown }).type !== 'string') {
          return;
        }
        parsed = raw as RelayWsEvent;
      } catch {
        return;
      }

      void this.handleIncoming(ws, identity, publicId, deviceId, parsed);
    };

    ws.onerror = () => {
      // Let onclose handle status transition and reconnect scheduling
    };

    ws.onclose = () => {
      if (this.ws !== ws) return;
      this.ws = null;
      this.clearPingTimer();
      this.setStatus('disconnected');
      this.scheduleReconnect();
    };
  }

  private async handleIncoming(
    ws: WebSocket,
    identity: AnonIdentity,
    publicId: string,
    deviceId: string,
    event: RelayWsEvent,
  ): Promise<void> {
    if (event.type === 'auth_challenge') {
      const nonce = typeof event.nonce === 'string' ? event.nonce : '';
      if (!nonce) return;

      try {
        let ed25519Hex: string;
        let mldsaBase64 = '';
        if (Array.isArray(identity.seedPhrase) && identity.seedPhrase.length >= 12) {
          const sig = await signHybridAuth(identity.seedPhrase, 'ws_auth', publicId, nonce, deviceId);
          ed25519Hex = sig.ed25519Hex;
          mldsaBase64 = sig.mldsaBase64;
        } else if (identity.deviceSeedHex) {
          ed25519Hex = signDeviceAuthHex(identity.deviceSeedHex, 'ws_auth', publicId, nonce, deviceId);
        } else {
          return;
        }

        if (this.ws !== ws || ws.readyState !== WebSocket.OPEN) return;
        ws.send(
          JSON.stringify({
            type: 'auth_verify',
            publicId,
            deviceId,
            ed25519Hex,
            mldsaBase64,
          }),
        );
      } catch {
        // Signing failed; close socket to trigger clean retry if applicable
        if (this.ws === ws) {
          ws.close();
        }
      }
      return;
    }

    if (event.type === 'auth_ack' || event.type === 'auth_ok') {
      this.backoffIndex = 0;
      this.setStatus('connected', event);
      this.startPingLoop(ws);
      return;
    }

    if (event.type === 'device_permissions_updated') {
      this.emit(event);
      return;
    }

    const authErrorCode =
      event.type === 'auth_error' && typeof event.error === 'string' ? event.error : '';
    const isTerminalAuthError =
      authErrorCode === 'device_revoked' ||
      authErrorCode === 'session_timer_expired' ||
      authErrorCode === 'account_burned';

    if (event.type === 'device_revoked' || isTerminalAuthError) {
      this.emit(event);
      this.activeSessionKey = null;
      this.disconnect();
      authStore.logout();
      const isRevoked = event.type === 'device_revoked' || authErrorCode === 'device_revoked';
      showToast(
        isRevoked
          ? i18nStore.language === 'ru'
            ? 'Устройство отозвано. Выполнен выход.'
            : 'Device revoked. Signed out.'
          : i18nStore.language === 'ru'
            ? 'Сессия истекла'
            : 'Session expired',
      );
      return;
    }

    this.emit(event);
  }

  private startPingLoop(ws: WebSocket): void {
    this.clearPingTimer();
    this.pingTimer = window.setInterval(() => {
      if (this.ws !== ws || ws.readyState !== WebSocket.OPEN) {
        this.clearPingTimer();
        return;
      }
      ws.send(JSON.stringify({ type: 'ping' }));
    }, PING_INTERVAL_MS);
  }

  private scheduleReconnect(): void {
    this.clearReconnectTimer();
    const identity = authStore.identity;
    if (authStore.authStatus !== 'authenticated' || !hasSigningMaterial(identity)) {
      return;
    }
    const delayMs = RECONNECT_BACKOFF_MS[Math.min(this.backoffIndex, RECONNECT_BACKOFF_MS.length - 1)];
    if (this.backoffIndex < RECONNECT_BACKOFF_MS.length - 1) {
      this.backoffIndex += 1;
    }
    this.reconnectTimer = window.setTimeout(() => {
      this.reconnectTimer = null;
      const latest = authStore.identity;
      if (authStore.authStatus === 'authenticated' && hasSigningMaterial(latest)) {
        this.connect(latest);
      }
    }, delayMs);
  }

  private disconnect(): void {
    this.clearReconnectTimer();
    this.clearPingTimer();
    if (this.ws) {
      const prev = this.ws;
      this.ws = null;
      try {
        prev.close();
      } catch {
        // ignore close errors
      }
    }
    this.setStatus('disconnected');
  }

  private clearPingTimer(): void {
    if (this.pingTimer !== null) {
      window.clearInterval(this.pingTimer);
      this.pingTimer = null;
    }
  }

  private clearReconnectTimer(): void {
    if (this.reconnectTimer !== null) {
      window.clearTimeout(this.reconnectTimer);
      this.reconnectTimer = null;
    }
  }

  private setStatus(next: RelayWsStatus, event?: RelayWsEvent): void {
    const changed = this.status !== next;
    this.status = next;
    if (changed || event) {
      this.emit(event);
    }
  }

  private emit(event?: RelayWsEvent): void {
    for (const fn of this.listeners) {
      fn(this.status, event);
    }
  }
}

export const relayWsClient = new RelayWsClient();
