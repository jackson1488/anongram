import {
  deriveLiteRecoveryTokenHex as deriveLiteTokenCrypto,
  generateDeviceKeypair,
  parsePublicKeyInput as parsePublicKeyCrypto,
} from '../../../core/crypto/identity';

const DEFAULT_API_BASE_URL = 'https://api.anongram.kairat.engineer';
const KEY_API_URL = 'anongram.apiBaseUrl';
const REQUEST_TIMEOUT_MS = 10_000;

export type AccountLookupStatus = 'found' | 'not_found' | 'burned' | 'offline';

export interface AccountLookupResult {
  status: AccountLookupStatus;
  exists: boolean;
  burned: boolean;
  publicId?: string;
  handle?: string;
}

export type LiteRecoveryErrorCode =
  | 'lite_recovery_not_configured'
  | 'account_burned'
  | 'invalid'
  | 'offline';

export interface RecoverLiteResponse {
  publicId: string;
  masterVkHex?: string;
  pqMasterVkHex?: string;
  handle?: string;
  displayName?: string;
  bio?: string;
  mldsaVkBase64?: string;
  deviceIdHex?: string;
  deviceSeedHex?: string;
}

function getApiBaseUrl(): string {
  try {
    const saved = window.localStorage.getItem(KEY_API_URL)?.trim();
    if (saved) return saved.replace(/\/+$/, '');
  } catch {
    // ignore storage errors
  }
  return DEFAULT_API_BASE_URL;
}

/**
 * Extracts `publicId` (32 hex) or `MasterVK Ed25519` (64 hex) from raw text
 * or from an exported `.anongram-key.txt` file.
 */
export function parsePublicKeyInput(raw: string): string | null {
  return parsePublicKeyCrypto(raw);
}

function toHex(bytes: Uint8Array): string {
  return Array.from(bytes)
    .map((b) => b.toString(16).padStart(2, '0'))
    .join('');
}

async function sha256Hex(input: string | Uint8Array): Promise<string> {
  const data = typeof input === 'string' ? new TextEncoder().encode(input) : new Uint8Array(input);
  const digest = await crypto.subtle.digest('SHA-256', data);
  return toHex(new Uint8Array(digest));
}

export async function deriveLiteRecoveryTokenHex(password: string, publicId: string): Promise<string> {
  return deriveLiteTokenCrypto(password, publicId);
}

async function fetchJson(
  path: string,
  init: RequestInit = {},
  signal?: AbortSignal,
): Promise<{ ok: boolean; status: number; data: Record<string, unknown> | null }> {
  const controller = new AbortController();
  const timer = window.setTimeout(() => controller.abort(), REQUEST_TIMEOUT_MS);
  const onParentAbort = () => controller.abort();
  signal?.addEventListener('abort', onParentAbort, { once: true });

  try {
    const res = await fetch(`${getApiBaseUrl()}${path}`, {
      ...init,
      headers: {
        Accept: 'application/json',
        ...(init.body ? { 'Content-Type': 'application/json' } : {}),
        ...(init.headers || {}),
      },
      signal: controller.signal,
    });
    const text = await res.text();
    let data: Record<string, unknown> | null = null;
    if (text) {
      try {
        data = JSON.parse(text) as Record<string, unknown>;
      } catch {
        data = null;
      }
    }
    return { ok: res.ok, status: res.status, data };
  } finally {
    window.clearTimeout(timer);
    signal?.removeEventListener('abort', onParentAbort);
  }
}

function optStr(obj: Record<string, unknown> | null, key: string): string | undefined {
  if (!obj) return undefined;
  const v = obj[key];
  if (typeof v !== 'string') return undefined;
  const trimmed = v.trim();
  if (!trimmed || trimmed.toLowerCase() === 'null') return undefined;
  return trimmed;
}

export const AuthRemoteApi = {
  async lookupAccountByLogin(
    loginInput: string,
    signal?: AbortSignal,
  ): Promise<AccountLookupResult> {
    const clean = loginInput.trim();
    if (!clean) {
      return { status: 'not_found', exists: false, burned: false };
    }

    const strippedHex = clean.replace(/^0x/i, '');
    const looksLikeHex = strippedHex.length >= 16 && /^[0-9a-fA-F]+$/.test(strippedHex);

    try {
      if (looksLikeHex && !clean.startsWith('@')) {
        const keyLower = strippedHex.toLowerCase();
        const resolved = await fetchJson(
          `/api/v1/account/resolve-key?key=${encodeURIComponent(keyLower)}`,
          {},
          signal,
        );
        if (resolved.status === 410) {
          return { status: 'burned', exists: false, burned: true };
        }
        if (resolved.ok) {
          const exists = resolved.data?.exists !== false;
          const publicId = optStr(resolved.data, 'publicId');
          if (exists) {
            return { status: 'found', exists: true, burned: false, publicId };
          }
        } else if (resolved.status >= 500) {
          return { status: 'offline', exists: false, burned: false };
        }

        const dir = await fetchJson(`/api/v1/search?q=${encodeURIComponent(keyLower)}`, {}, signal);
        if (dir.status >= 500) {
          return { status: 'offline', exists: false, burned: false };
        }
        const results = Array.isArray(dir.data?.results)
          ? (dir.data.results as Array<Record<string, unknown>>)
          : [];
        for (const item of results) {
          const pid = optStr(item, 'publicId') ?? '';
          const mvk = optStr(item, 'masterEd25519Hex') ?? '';
          if (pid.toLowerCase() === keyLower || mvk.toLowerCase() === keyLower) {
            return {
              status: 'found',
              exists: true,
              burned: false,
              publicId: pid || undefined,
              handle: optStr(item, 'handle'),
            };
          }
        }
        return { status: 'not_found', exists: false, burned: false };
      }

      const rawHandle = clean.replace(/^@+/, '');
      if (!rawHandle) {
        return { status: 'not_found', exists: false, burned: false };
      }
      const dir = await fetchJson(`/api/v1/search?q=${encodeURIComponent(rawHandle)}`, {}, signal);
      if (dir.status >= 500) {
        return { status: 'offline', exists: false, burned: false };
      }
      if (!dir.ok) {
        return { status: 'not_found', exists: false, burned: false };
      }
      const results = Array.isArray(dir.data?.results)
        ? (dir.data.results as Array<Record<string, unknown>>)
        : [];
      const targetNorm = rawHandle.toLowerCase();
      for (const item of results) {
        const h = optStr(item, 'handle') ?? '';
        if (h.replace(/^@+/, '').toLowerCase() === targetNorm) {
          return {
            status: 'found',
            exists: true,
            burned: false,
            publicId: optStr(item, 'publicId'),
            handle: h || undefined,
          };
        }
      }
      return { status: 'not_found', exists: false, burned: false };
    } catch (err) {
      if (err instanceof DOMException && err.name === 'AbortError' && signal?.aborted) {
        throw err;
      }
      return { status: 'offline', exists: false, burned: false };
    }
  },

  async recoverLite(params: {
    identifier: string;
    password: string;
  }): Promise<RecoverLiteResponse> {
    const rawTrimmed = params.identifier.trim();
    if (!rawTrimmed || !params.password) {
      throw new Error('invalid');
    }

    const parsedKey = parsePublicKeyInput(rawTrimmed);
    const resolvedHandleInput = parsedKey ? undefined : rawTrimmed.replace(/^@+/, '');
    const lookup = await AuthRemoteApi.lookupAccountByLogin(parsedKey ?? rawTrimmed);

    if (lookup.status === 'offline') {
      throw new Error('offline');
    }
    if (lookup.burned || lookup.status === 'burned') {
      throw new Error('account_burned');
    }

    let resolvedPublicId = lookup.publicId;
    if (!resolvedPublicId && parsedKey) {
      resolvedPublicId =
        parsedKey.length === 32 ? parsedKey : (await sha256Hex(parsedKey)).slice(0, 32);
    }
    if (!resolvedPublicId) {
      throw new Error('invalid');
    }

    const liteAuthTokenHex = await deriveLiteRecoveryTokenHex(params.password, resolvedPublicId);
    const devKeys = generateDeviceKeypair();
    const newDevicePkHex = devKeys.devicePkHex;
    const newDeviceIdHex = devKeys.deviceIdHex;

    try {
      const res = await fetchJson('/api/v1/account/recover-lite', {
        method: 'POST',
        body: JSON.stringify({
          publicId: resolvedPublicId,
          ...(lookup.handle || resolvedHandleInput
            ? { handle: lookup.handle ?? resolvedHandleInput }
            : {}),
          liteAuthTokenHex,
          newDeviceIdHex,
          newDevicePkHex,
          newDeviceName: 'AnonGram Web',
        }),
      });

      if (!res.ok) {
        const errCode = optStr(res.data, 'error') ?? optStr(res.data, 'code') ?? '';
        if (res.status === 410 || errCode === 'account_burned') {
          throw new Error('account_burned');
        }
        if (
          errCode === 'lite_recovery_not_configured' ||
          errCode === 'lite_auth_not_configured' ||
          res.status === 404
        ) {
          throw new Error('lite_recovery_not_configured');
        }
        if (res.status >= 500) {
          throw new Error('offline');
        }
        throw new Error('invalid');
      }

      return {
        publicId: optStr(res.data, 'publicId') ?? resolvedPublicId,
        masterVkHex:
          optStr(res.data, 'masterVkHex') ?? (parsedKey?.length === 64 ? parsedKey : undefined),
        pqMasterVkHex: optStr(res.data, 'pqMasterVkHex'),
        handle: optStr(res.data, 'handle') ?? lookup.handle,
        displayName:
          optStr(res.data, 'displayName') ??
          optStr(res.data, 'nickname') ??
          lookup.handle ??
          'AnonUser',
        bio: optStr(res.data, 'bio'),
        mldsaVkBase64: optStr(res.data, 'mldsaVkBase64'),
        deviceIdHex: newDeviceIdHex,
        deviceSeedHex: devKeys.deviceSeedHex,
      };
    } catch (err) {
      if (
        err instanceof Error &&
        (err.message === 'lite_recovery_not_configured' ||
          err.message === 'account_burned' ||
          err.message === 'invalid' ||
          err.message === 'offline')
      ) {
        throw err;
      }
      throw new Error('offline');
    }
  },

  async initDeviceLink(params: {
    ephemeralKemPkB64: string;
    deviceName: string;
    platform?: string;
  }): Promise<{ sessionId: string; qrUri?: string; fingerprintHex?: string }> {
    try {
      const res = await fetchJson('/api/v1/device-link/init', {
        method: 'POST',
        body: JSON.stringify({
          ephemeralKemPkB64: params.ephemeralKemPkB64,
          deviceName: params.deviceName,
          platform: params.platform ?? 'web',
        }),
      });
      if (!res.ok) {
        throw new Error(res.status >= 500 ? 'offline' : optStr(res.data, 'error') ?? 'init_failed');
      }
      const sessionId = optStr(res.data, 'sessionId') ?? '';
      if (!sessionId) {
        throw new Error('init_failed');
      }
      return {
        sessionId,
        qrUri: optStr(res.data, 'qrUri'),
        fingerprintHex: optStr(res.data, 'fingerprintHex'),
      };
    } catch (err) {
      if (err instanceof Error && err.message !== 'offline' && err.message !== 'init_failed') {
        throw new Error('offline');
      }
      throw err;
    }
  },

  async pollDeviceLink(sessionId: string): Promise<{
    status: string;
    encryptedArchiveB64?: string;
  }> {
    try {
      const res = await fetchJson(
        `/api/v1/device-link/poll/${encodeURIComponent(sessionId)}`,
      );
      if (!res.ok) {
        throw new Error(res.status >= 500 ? 'offline' : 'poll_failed');
      }
      return {
        status: optStr(res.data, 'status') ?? 'pending',
        encryptedArchiveB64:
          optStr(res.data, 'encryptedArchiveB64') ?? optStr(res.data, 'sealedBundleB64'),
      };
    } catch (err) {
      if (err instanceof Error && (err.message === 'offline' || err.message === 'poll_failed')) {
        throw err;
      }
      throw new Error('offline');
    }
  },

  async ackDeviceLink(sessionId: string): Promise<void> {
    try {
      await fetchJson('/api/v1/device-link/ack', {
        method: 'POST',
        body: JSON.stringify({ sessionId }),
      });
    } catch {
      // best-effort ack
    }
  },
};
