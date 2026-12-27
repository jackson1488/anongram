import { kvStore } from '../../../core/storage/kvStore';

export const DEFAULT_API_BASE_URL = 'https://api.anongram.kairat.engineer';
const KEY_API_BASE_URL = 'server.apiBaseUrl';
const REQUEST_TIMEOUT_MS = 15_000;

export class HttpApiException extends Error {
  readonly statusCode: number;
  readonly body?: unknown;

  constructor(statusCode: number, message: string, body?: unknown) {
    super(message);
    this.name = 'HttpApiException';
    this.statusCode = statusCode;
    this.body = body;
  }
}

export interface AccountLookupResult {
  exists: boolean;
  burned?: boolean;
  publicId?: string | null;
  handle?: string | null;
}

export interface HandleCheckResponse {
  valid: boolean;
  available: boolean;
  normalized: string;
  reason: string;
}

export interface AccountDeviceDto {
  deviceIdHex: string;
  devicePkHex: string;
  deviceName?: string;
  role: 'master' | 'linked' | string;
  revoked: boolean;
  addedAt?: number;
  lastSeenAt?: number;
  platform?: string;
  appVersion?: string;
  acceptSecretChats?: boolean;
  acceptCalls?: boolean;
  canSend?: boolean;
  canDeleteEveryone?: boolean;
  canManageDevices?: boolean;
  addedByDeviceId?: string;
  revokedAt?: number;
  policy?: Record<string, unknown>;
  policyJson?: string;
}

export interface RevokedDeviceDto {
  deviceIdHex: string;
  deviceName?: string;
  platform?: string;
  appVersion?: string;
  addedAt?: number;
  revokedAt?: number;
  addedByDeviceId?: string;
}

export interface AccountDevicesResponse {
  publicId: string;
  sessionAutoTerminateSecs?: number;
  devices: AccountDeviceDto[];
  revokedDevices: RevokedDeviceDto[];
}

export interface DeviceLinkSessionInfo {
  sessionId: string;
  status: string;
  ephemeralKemPkB64: string;
  fingerprintHex: string;
  deviceName: string;
  platform: string;
  appVersion: string;
  expiresAt: number;
}

export function isNetworkFailure(err: unknown): boolean {
  let cur: unknown = err;
  const seen = new Set<unknown>();
  while (cur !== null && cur !== undefined && !seen.has(cur)) {
    seen.add(cur);
    if (cur instanceof HttpApiException && cur.statusCode >= 500) {
      return true;
    }
    if (cur instanceof TypeError) {
      return true;
    }
    if (typeof DOMException !== 'undefined' && cur instanceof DOMException && cur.name === 'AbortError') {
      return true;
    }
    if (cur instanceof Error && cur.name === 'AbortError') {
      return true;
    }
    if (typeof cur === 'object' && 'cause' in cur) {
      cur = (cur as { cause?: unknown }).cause;
    } else {
      break;
    }
  }
  return false;
}

export function getApiBaseUrl(): string {
  const override = kvStore.getJson<string>(KEY_API_BASE_URL, '').trim();
  const base = override || DEFAULT_API_BASE_URL;
  return base.replace(/\/+$/, '');
}

export function setApiBaseUrl(url: string): void {
  const cleaned = url.trim().replace(/\/+$/, '');
  if (!cleaned || cleaned === DEFAULT_API_BASE_URL) {
    kvStore.remove(KEY_API_BASE_URL);
  } else {
    kvStore.setJson(KEY_API_BASE_URL, cleaned);
  }
}

function parseErrorMessage(raw: string, parsedBody: unknown, statusCode: number): string {
  if (parsedBody && typeof parsedBody === 'object') {
    const record = parsedBody as Record<string, unknown>;
    const errStr = typeof record.error === 'string' ? record.error.trim() : '';
    if (errStr) return errStr;
    const msgStr = typeof record.message === 'string' ? record.message.trim() : '';
    if (msgStr) return msgStr;
  }
  const trimmed = raw.trim();
  if (trimmed) return trimmed.slice(0, 160);
  return `HTTP ${statusCode}`;
}

async function requestJson<T = Record<string, unknown>>(
  path: string,
  init: RequestInit = {},
): Promise<T> {
  const baseUrl = getApiBaseUrl();
  const controller = new AbortController();
  const timeoutId = setTimeout(() => controller.abort(), REQUEST_TIMEOUT_MS);

  try {
    const response = await fetch(`${baseUrl}${path}`, {
      ...init,
      signal: init.signal ?? controller.signal,
      headers: {
        Accept: 'application/json',
        ...(init.body ? { 'Content-Type': 'application/json; charset=utf-8' } : {}),
        ...(init.headers ?? {}),
      },
    });

    const raw = await response.text();
    let parsed: unknown = undefined;
    if (raw.trim().length > 0) {
      try {
        parsed = JSON.parse(raw);
      } catch {
        parsed = undefined;
      }
    }

    if (!response.ok) {
      throw new HttpApiException(
        response.status,
        parseErrorMessage(raw, parsed, response.status),
        parsed ?? raw,
      );
    }

    return (parsed !== undefined ? parsed : {}) as T;
  } finally {
    clearTimeout(timeoutId);
  }
}

async function getJson<T = Record<string, unknown>>(
  path: string,
  headers?: Record<string, string>,
): Promise<T> {
  return requestJson<T>(path, { method: 'GET', ...(headers ? { headers } : {}) });
}

async function postJson<T = Record<string, unknown>>(
  path: string,
  body: Record<string, unknown>,
): Promise<T> {
  return requestJson<T>(path, {
    method: 'POST',
    body: JSON.stringify(body),
  });
}

function cleanOptionalString(val: unknown): string | null {
  if (typeof val !== 'string') return null;
  const trimmed = val.trim();
  if (!trimmed || trimmed.toLowerCase() === 'null') return null;
  return trimmed;
}

export const AuthRemoteApi = {
  getApiBaseUrl,
  setApiBaseUrl,

  async fetchChallenge(publicId: string, action: string): Promise<string> {
    const path = `/api/v1/auth/challenge?publicId=${encodeURIComponent(publicId)}&action=${encodeURIComponent(action)}`;
    const json = await getJson<{ nonce?: unknown }>(path);
    const nonce = typeof json.nonce === 'string' ? json.nonce.trim() : '';
    if (!nonce) {
      throw new Error('missing_nonce');
    }
    return nonce;
  },

  async checkHandle(handle: string): Promise<HandleCheckResponse> {
    const json = await getJson<Partial<HandleCheckResponse>>(
      `/api/v1/handle/check?handle=${encodeURIComponent(handle)}`,
    );
    return {
      valid: Boolean(json.valid),
      available: Boolean(json.available),
      normalized: typeof json.normalized === 'string' ? json.normalized : '',
      reason: typeof json.reason === 'string' ? json.reason : '',
    };
  },

  async searchDirectory(query: string): Promise<Array<Record<string, unknown>>> {
    const json = await getJson<{ results?: unknown }>(
      `/api/v1/search?q=${encodeURIComponent(query)}`,
    );
    return Array.isArray(json.results)
      ? (json.results.filter((item): item is Record<string, unknown> => Boolean(item && typeof item === 'object')))
      : [];
  },

  async resolveKey(keyOrId: string): Promise<AccountLookupResult> {
    try {
      const json = await getJson<{ exists?: unknown; publicId?: unknown }>(
        `/api/v1/account/resolve-key?key=${encodeURIComponent(keyOrId)}`,
      );
      return {
        exists: typeof json.exists === 'boolean' ? json.exists : true,
        burned: false,
        publicId: cleanOptionalString(json.publicId),
      };
    } catch (err) {
      if (err instanceof HttpApiException && err.statusCode === 404) {
        return { exists: false };
      }
      if (err instanceof HttpApiException && err.statusCode === 410) {
        return { exists: false, burned: true };
      }
      throw err;
    }
  },

  async lookupAccountByLogin(loginInput: string): Promise<AccountLookupResult> {
    const clean = loginInput.trim();
    if (!clean) {
      return { exists: false };
    }

    const strippedHex = clean.replace(/^0[xX]/, '');
    const looksLikeHex = strippedHex.length >= 16 && /^[0-9a-fA-F]+$/.test(strippedHex);

    if (looksLikeHex && !clean.startsWith('@')) {
      const loweredHex = strippedHex.toLowerCase();
      let resolved: AccountLookupResult | null = null;
      let resolveErr: unknown = null;

      try {
        resolved = await AuthRemoteApi.resolveKey(loweredHex);
        if (resolved.exists || resolved.burned) {
          return resolved;
        }
      } catch (err) {
        resolveErr = err;
      }

      let hits: Array<Record<string, unknown>>;
      try {
        hits = await AuthRemoteApi.searchDirectory(loweredHex);
      } catch {
        if (resolved !== null) return resolved;
        throw resolveErr;
      }

      for (const obj of hits) {
        const pid = typeof obj.publicId === 'string' ? obj.publicId : '';
        const mvk = typeof obj.masterEd25519Hex === 'string' ? obj.masterEd25519Hex : '';
        if (pid.toLowerCase() === loweredHex || mvk.toLowerCase() === loweredHex) {
          return {
            exists: true,
            publicId: pid,
            handle: cleanOptionalString(obj.handle),
          };
        }
      }

      return { exists: false };
    }

    // Lookup by @handle
    const rawHandle = clean.startsWith('@') ? clean.slice(1) : clean;
    const hits = await AuthRemoteApi.searchDirectory(rawHandle);
    const targetNorm = rawHandle.toLowerCase();

    for (const obj of hits) {
      const h = cleanOptionalString(obj.handle) ?? '';
      const hStripped = h.startsWith('@') ? h.slice(1) : h;
      if (hStripped.toLowerCase() === targetNorm) {
        return {
          exists: true,
          publicId: cleanOptionalString(obj.publicId),
          handle: h || null,
        };
      }
    }

    return { exists: false };
  },

  async registerAccount(params: {
    publicId: string;
    passportBlobBase64: string;
    nonce: string;
    ed25519Hex: string;
    mldsaBase64: string;
    handle?: string | null;
    displayName?: string | null;
    liteAuthTokenHex?: string | null;
    deviceIdHex: string;
    deviceName: string;
    platform?: string;
  }): Promise<Record<string, unknown>> {
    const body: Record<string, unknown> = {
      publicId: params.publicId,
      passportBlobBase64: params.passportBlobBase64,
      nonce: params.nonce,
      signature: {
        ed25519Hex: params.ed25519Hex,
        mldsaBase64: params.mldsaBase64,
      },
    };
    if (params.handle && params.handle.trim()) {
      body.handle = params.handle;
    }
    if (params.displayName && params.displayName.trim()) {
      body.displayName = params.displayName;
    }
    if (params.liteAuthTokenHex && params.liteAuthTokenHex.trim()) {
      body.liteAuthTokenHex = params.liteAuthTokenHex;
    }
    if (params.deviceIdHex.trim()) {
      body.deviceIdHex = params.deviceIdHex;
    }
    if (params.deviceName.trim()) {
      body.deviceName = params.deviceName;
    }
    if (params.platform && params.platform.trim()) {
      body.platform = params.platform.trim();
    }
    return postJson('/api/v1/account/register', body);
  },

  async recoverLite(params: {
    publicId?: string | null;
    handle?: string | null;
    liteAuthTokenHex: string;
    newDeviceIdHex: string;
    newDevicePkHex: string;
    newDeviceName: string;
  }): Promise<Record<string, unknown>> {
    const body: Record<string, unknown> = {
      liteAuthTokenHex: params.liteAuthTokenHex,
      newDeviceIdHex: params.newDeviceIdHex,
      newDevicePkHex: params.newDevicePkHex,
    };
    if (params.publicId && params.publicId.trim()) {
      body.publicId = params.publicId;
    }
    if (params.handle && params.handle.trim()) {
      body.handle = params.handle;
    }
    if (params.newDeviceName.trim()) {
      body.newDeviceName = params.newDeviceName;
    }
    return postJson('/api/v1/account/recover-lite', body);
  },

  async fetchPassport(publicId: string): Promise<{ blobBase64: string; version?: number } & Record<string, unknown>> {
    const json = await getJson<Record<string, unknown>>(`/api/v1/passport/${encodeURIComponent(publicId)}`);
    const blobBase64 =
      typeof json.blobBase64 === 'string'
        ? json.blobBase64
        : typeof json.passportBlobBase64 === 'string'
          ? json.passportBlobBase64
          : '';
    if (!blobBase64) {
      throw new Error('missing_passport');
    }
    return {
      ...json,
      blobBase64,
      version: typeof json.version === 'number' ? json.version : undefined,
    };
  },

  async burnAccount(params: {
    publicId: string;
    nonce: string;
    ed25519Hex: string;
    mldsaBase64: string;
  }): Promise<void> {
    await postJson('/api/v1/account/burn', {
      publicId: params.publicId,
      nonce: params.nonce,
      signature: {
        ed25519Hex: params.ed25519Hex,
        mldsaBase64: params.mldsaBase64,
      },
    });
  },

  async initDeviceLink(params: {
    ephemeralKemPkB64: string;
    deviceName: string;
    platform: string;
    appVersion: string;
  }): Promise<{ sessionId: string; fingerprintHex: string; qrUri: string }> {
    const json = await postJson<{
      sessionId?: unknown;
      fingerprintHex?: unknown;
      qrUri?: unknown;
    }>('/api/v1/device-link/init', {
      ephemeralKemPkB64: params.ephemeralKemPkB64,
      deviceName: params.deviceName,
      platform: params.platform,
      appVersion: params.appVersion,
    });
    return {
      sessionId: typeof json.sessionId === 'string' ? json.sessionId : '',
      fingerprintHex: typeof json.fingerprintHex === 'string' ? json.fingerprintHex : '',
      qrUri: typeof json.qrUri === 'string' ? json.qrUri : '',
    };
  },

  async pollDeviceLink(sessionId: string): Promise<Record<string, unknown>> {
    return getJson(`/api/v1/device-link/poll/${encodeURIComponent(sessionId)}`);
  },

  async ackDeviceLink(sessionId: string): Promise<Record<string, unknown>> {
    return postJson('/api/v1/device-link/ack', { sessionId });
  },

  async rejectDeviceLink(sessionId: string): Promise<Record<string, unknown>> {
    return postJson('/api/v1/device-link/reject', { sessionId });
  },

  async fetchLinkSession(sessionId: string): Promise<DeviceLinkSessionInfo> {
    const json = await getJson<Partial<DeviceLinkSessionInfo>>(
      `/api/v1/device-link/session/${encodeURIComponent(sessionId)}`,
    );
    return {
      sessionId: typeof json.sessionId === 'string' ? json.sessionId : sessionId,
      status: typeof json.status === 'string' ? json.status : 'unknown',
      ephemeralKemPkB64: typeof json.ephemeralKemPkB64 === 'string' ? json.ephemeralKemPkB64 : '',
      fingerprintHex: typeof json.fingerprintHex === 'string' ? json.fingerprintHex : '',
      deviceName: typeof json.deviceName === 'string' ? json.deviceName : '',
      platform: typeof json.platform === 'string' ? json.platform : '',
      appVersion: typeof json.appVersion === 'string' ? json.appVersion : '',
      expiresAt: typeof json.expiresAt === 'number' ? json.expiresAt : 0,
    };
  },

  async approveDeviceLink(params: {
    sessionId: string;
    publicId: string;
    nonce: string;
    ed25519Hex: string;
    mldsaBase64: string;
    passportBlobBase64: string;
    newDeviceIdHex: string;
    newDevicePkHex: string;
    newDeviceName?: string;
    platform?: string;
    appVersion?: string;
    acceptSecretChats?: boolean;
    acceptCalls?: boolean;
    encryptedArchiveB64: string;
  }): Promise<Record<string, unknown>> {
    const body: Record<string, unknown> = {
      sessionId: params.sessionId,
      publicId: params.publicId,
      nonce: params.nonce,
      signature: {
        ed25519Hex: params.ed25519Hex,
        mldsaBase64: params.mldsaBase64,
      },
      passportBlobBase64: params.passportBlobBase64,
      newDeviceIdHex: params.newDeviceIdHex,
      newDevicePkHex: params.newDevicePkHex,
      encryptedArchiveB64: params.encryptedArchiveB64,
    };
    if (params.newDeviceName) body.newDeviceName = params.newDeviceName;
    if (params.platform) body.platform = params.platform;
    if (params.appVersion) body.appVersion = params.appVersion;
    if (params.acceptSecretChats !== undefined) body.acceptSecretChats = params.acceptSecretChats;
    if (params.acceptCalls !== undefined) body.acceptCalls = params.acceptCalls;
    return postJson('/api/v1/device-link/approve', body);
  },

  async approveDeviceLinkDelegated(params: {
    sessionId: string;
    publicId: string;
    nonce: string;
    approverDeviceIdHex: string;
    approverEd25519Hex: string;
    newDeviceIdHex: string;
    newDevicePkHex: string;
    newDeviceName?: string;
    platform?: string;
    appVersion?: string;
    acceptSecretChats?: boolean;
    acceptCalls?: boolean;
    encryptedArchiveB64: string;
  }): Promise<Record<string, unknown>> {
    const body: Record<string, unknown> = {
      sessionId: params.sessionId,
      publicId: params.publicId,
      nonce: params.nonce,
      approverDeviceIdHex: params.approverDeviceIdHex,
      approverEd25519Hex: params.approverEd25519Hex,
      newDeviceIdHex: params.newDeviceIdHex,
      newDevicePkHex: params.newDevicePkHex,
      encryptedArchiveB64: params.encryptedArchiveB64,
      acceptSecretChats: params.acceptSecretChats ?? true,
      acceptCalls: params.acceptCalls ?? true,
    };
    if (params.newDeviceName) body.newDeviceName = params.newDeviceName;
    if (params.platform) body.platform = params.platform;
    if (params.appVersion) body.appVersion = params.appVersion;
    return postJson('/api/v1/device-link/approve', body);
  },

  async setDevicePermissions(params: {
    publicId: string;
    targetDeviceId: string;
    nonce: string;
    ed25519Hex: string;
    mldsaBase64: string;
    policy: Record<string, unknown>;
  }): Promise<Record<string, unknown>> {
    return postJson('/api/v1/devices/permissions', {
      publicId: params.publicId,
      targetDeviceId: params.targetDeviceId,
      canSend: params.policy.canSend,
      canDeleteEveryone: params.policy.canDeleteMessages,
      canManageDevices: params.policy.canManageDevices,
      acceptCalls: params.policy.acceptCalls,
      canDeleteMessages: params.policy.canDeleteMessages,
      canClearHistory: params.policy.canClearHistory,
      canForwardMessages: params.policy.canForwardMessages,
      canDeleteContacts: params.policy.canDeleteContacts,
      canEditContacts: params.policy.canEditContacts,
      canEditPrivacy: params.policy.canEditPrivacy,
      canEditProfile: params.policy.canEditProfile,
      canEditAvatars: params.policy.canEditAvatars,
      canSyncDrafts: params.policy.canSyncDrafts,
      sessionExpiresAtSec: params.policy.sessionExpiresAtSec,
      policyJson: JSON.stringify(params.policy),
      nonce: params.nonce,
      signature: {
        ed25519Hex: params.ed25519Hex,
        mldsaBase64: params.mldsaBase64,
      },
    });
  },

  async deleteSessionHistory(params: {
    publicId: string;
    deviceIds: string[];
    nonce: string;
    ed25519Hex: string;
    mldsaBase64: string;
  }): Promise<Record<string, unknown>> {
    return postJson('/api/v1/device/history/delete', {
      publicId: params.publicId,
      deviceIds: params.deviceIds,
      nonce: params.nonce,
      signature: {
        ed25519Hex: params.ed25519Hex,
        mldsaBase64: params.mldsaBase64,
      },
    });
  },

  async updateSessionTtl(params: {
    publicId: string;
    ttlSecs: number;
    nonce: string;
    ed25519Hex: string;
    mldsaBase64: string;
  }): Promise<{ status?: string; sessionAutoTerminateSecs?: number }> {
    return postJson('/api/v1/account/session-ttl', {
      publicId: params.publicId,
      ttlSecs: params.ttlSecs,
      nonce: params.nonce,
      signature: {
        ed25519Hex: params.ed25519Hex,
        mldsaBase64: params.mldsaBase64,
      },
    });
  },

  async getAccountDevices(
    publicId: string,
    headers?: Record<string, string>,
  ): Promise<AccountDevicesResponse> {
    const json = await getJson<Partial<AccountDevicesResponse>>(
      `/api/v1/account/${encodeURIComponent(publicId)}/devices`,
      headers,
    );
    return {
      publicId: typeof json.publicId === 'string' ? json.publicId : publicId,
      sessionAutoTerminateSecs:
        typeof json.sessionAutoTerminateSecs === 'number'
          ? json.sessionAutoTerminateSecs
          : undefined,
      devices: Array.isArray(json.devices) ? json.devices : [],
      revokedDevices: Array.isArray(json.revokedDevices) ? json.revokedDevices : [],
    };
  },

  async revokeDevice(params: {
    publicId: string;
    revokedDeviceIdHex: string;
    nonce: string;
    ed25519Hex: string;
    mldsaBase64: string;
    passportBlobBase64: string;
  }): Promise<Record<string, unknown>> {
    return postJson('/api/v1/device/revoke', {
      publicId: params.publicId,
      revokedDeviceIdHex: params.revokedDeviceIdHex,
      nonce: params.nonce,
      signature: {
        ed25519Hex: params.ed25519Hex,
        mldsaBase64: params.mldsaBase64,
      },
      passportBlobBase64: params.passportBlobBase64,
    });
  },

  async revokeOtherDevices(params: {
    publicId: string;
    keepDeviceIdHex: string;
    nonce: string;
    ed25519Hex: string;
    mldsaBase64: string;
    passportBlobBase64: string;
  }): Promise<{ status?: string; revokedCount?: number; passportVersion?: number }> {
    return postJson('/api/v1/device/revoke-others', {
      publicId: params.publicId,
      keepDeviceIdHex: params.keepDeviceIdHex,
      nonce: params.nonce,
      signature: {
        ed25519Hex: params.ed25519Hex,
        mldsaBase64: params.mldsaBase64,
      },
      passportBlobBase64: params.passportBlobBase64,
    });
  },

  async updateAccountProfile(params: {
    publicId: string;
    deviceIdHex?: string;
    displayName?: string;
    bio?: string;
    birthday?: string;
    hideLastSeen?: boolean;
    hideAvatar?: boolean;
    hideBio?: boolean;
    hideBirthday?: boolean;
    allowVoice?: boolean;
    allowVideo?: boolean;
    allowCalls?: boolean;
    allowTyping?: boolean;
    invitePolicy?: string;
    nonce: string;
    ed25519Hex: string;
    mldsaBase64: string;
  }): Promise<void> {
    const body: Record<string, unknown> = {
      publicId: params.publicId,
      nonce: params.nonce,
      signature: {
        ed25519Hex: params.ed25519Hex,
        mldsaBase64: params.mldsaBase64,
      },
    };
    if (params.deviceIdHex && params.deviceIdHex.trim()) {
      body.deviceIdHex = params.deviceIdHex.trim();
    }
    if (params.displayName !== undefined) {
      body.displayName = params.displayName;
    }
    if (params.bio !== undefined) {
      body.bio = params.bio;
    }
    if (params.birthday !== undefined) {
      body.birthday = params.birthday;
    }
    if (params.hideLastSeen !== undefined) body.hideLastSeen = params.hideLastSeen;
    if (params.hideAvatar !== undefined) body.hideAvatar = params.hideAvatar;
    if (params.hideBio !== undefined) body.hideBio = params.hideBio;
    if (params.hideBirthday !== undefined) body.hideBirthday = params.hideBirthday;
    if (params.allowVoice !== undefined) body.allowVoice = params.allowVoice;
    if (params.allowVideo !== undefined) body.allowVideo = params.allowVideo;
    if (params.allowCalls !== undefined) body.allowCalls = params.allowCalls;
    if (params.allowTyping !== undefined) body.allowTyping = params.allowTyping;
    if (params.invitePolicy !== undefined) body.invitePolicy = params.invitePolicy;
    await postJson('/api/v1/account/profile', body);
  },

  async setAccountAvatar(params: {
    publicId: string;
    deviceIdHex?: string;
    avatarSpec: string;
    nonce: string;
    ed25519Hex: string;
    mldsaBase64: string;
  }): Promise<void> {
    const body: Record<string, unknown> = {
      publicId: params.publicId,
      avatarSpec: params.avatarSpec,
      nonce: params.nonce,
      signature: {
        ed25519Hex: params.ed25519Hex,
        mldsaBase64: params.mldsaBase64,
      },
    };
    if (params.deviceIdHex && params.deviceIdHex.trim()) {
      body.deviceIdHex = params.deviceIdHex.trim();
    }
    await postJson('/api/v1/account/avatar', body);
  },

  async setInactivityTtl(params: {
    publicId: string;
    deviceIdHex?: string;
    inactivityTtlSecs: number;
    nonce: string;
    ed25519Hex: string;
    mldsaBase64: string;
  }): Promise<void> {
    const body: Record<string, unknown> = {
      publicId: params.publicId,
      inactivityTtlSecs: params.inactivityTtlSecs,
      nonce: params.nonce,
      ed25519Hex: params.ed25519Hex,
      mldsaBase64: params.mldsaBase64,
    };
    if (params.deviceIdHex && params.deviceIdHex.trim()) {
      body.deviceIdHex = params.deviceIdHex.trim();
    }
    await postJson('/api/v1/account/inactivity-ttl', body);
  },

  async sendRelayEnvelope(params: {
    publicId: string;
    deviceIdHex?: string;
    envelope: Record<string, unknown>;
    nonce: string;
    ed25519Hex: string;
    mldsaBase64: string;
  }): Promise<Record<string, unknown>> {
    const body: Record<string, unknown> = {
      publicId: params.publicId,
      envelope: params.envelope,
      nonce: params.nonce,
      signature: {
        ed25519Hex: params.ed25519Hex,
        mldsaBase64: params.mldsaBase64,
      },
    };
    if (params.deviceIdHex && params.deviceIdHex.trim()) {
      body.deviceIdHex = params.deviceIdHex.trim();
    }
    return postJson('/api/v1/relay/send', body);
  },

  async pullRelayEnvelopes(params: {
    publicId: string;
    deviceIdHex?: string;
    nonce: string;
    ed25519Hex: string;
    mldsaBase64: string;
    sinceSeq?: number;
    ackSeqs?: number[];
  }): Promise<{ envelopes: Record<string, unknown>[]; hasMore: boolean }> {
    const body: Record<string, unknown> = {
      publicId: params.publicId,
      nonce: params.nonce,
      signature: {
        ed25519Hex: params.ed25519Hex,
        mldsaBase64: params.mldsaBase64,
      },
    };
    if (params.deviceIdHex && params.deviceIdHex.trim()) {
      body.deviceIdHex = params.deviceIdHex.trim();
    }
    if (typeof params.sinceSeq === 'number') body.sinceSeq = params.sinceSeq;
    if (params.ackSeqs && params.ackSeqs.length > 0) body.ackSeqs = params.ackSeqs;
    const json = await postJson<Record<string, unknown>>('/api/v1/relay/pull', body);
    return {
      envelopes: Array.isArray(json.envelopes) ? (json.envelopes as Record<string, unknown>[]) : [],
      hasMore: json.hasMore === true,
    };
  },

  async fetchPrekeys(publicId: string): Promise<Record<string, unknown>> {
    return getJson(`/api/v1/prekeys/${encodeURIComponent(publicId)}`);
  },

  async fetchLinkedPrekeys(publicId: string, deviceId: string): Promise<Record<string, unknown>> {
    return getJson(`/api/v1/linked-prekeys/${encodeURIComponent(publicId)}/${encodeURIComponent(deviceId)}`);
  },

  async publishPrekeys(body: Record<string, unknown>): Promise<void> {
    await postJson('/api/v1/prekeys', body);
  },

  async publishLinkedPrekeys(body: Record<string, unknown>): Promise<void> {
    await postJson('/api/v1/linked-prekeys', body);
  },
};
