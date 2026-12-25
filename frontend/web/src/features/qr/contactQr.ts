export interface ContactQrIdentity {
  publicId: string;
  masterVkHex?: string;
  username?: string;
  displayName?: string;
}

export interface ParsedContactQr {
  publicId: string;
  handle?: string;
  displayName?: string;
  masterVkHex?: string;
  raw: string;
}

export interface ParsedDeviceLinkQr {
  sid: string;
  fp?: string;
  raw: string;
}

const HEX_ID = /^[0-9a-f]{16,128}$/i;
const STEALTH_ID = /^ag_[a-z0-9_-]{3,64}$/i;
const HANDLE = /^@?[a-z0-9а-яё_.-]{3,48}$/i;

function asAnongramUrl(raw: string): URL | null {
  const trimmed = raw.trim();
  if (!trimmed) return null;
  try {
    if (/^anongram:\/\//i.test(trimmed) || /^ag:\/\//i.test(trimmed)) {
      return new URL(trimmed.replace(/^(anongram|ag):\/\//i, 'https://'));
    }
    if (/^https?:\/\//i.test(trimmed)) {
      return new URL(trimmed);
    }
  } catch {
    return null;
  }
  return null;
}

function firstParam(url: URL, keys: string[]): string {
  for (const key of keys) {
    const value = url.searchParams.get(key)?.trim();
    if (value) return value;
  }
  return '';
}

export function isHexPublicId(value: string): boolean {
  return HEX_ID.test(value.trim());
}

export function isStealthId(value: string): boolean {
  return STEALTH_ID.test(value.trim());
}

export function isHandle(value: string): boolean {
  const cleaned = value.trim();
  return HANDLE.test(cleaned) && /[a-z0-9а-яё]/i.test(cleaned);
}

export function buildContactQrPayload(identity: ContactQrIdentity): string {
  const pk = identity.publicId.trim().toLowerCase();
  const params = new URLSearchParams();
  params.set('pk', pk);
  const vk = identity.masterVkHex?.trim().toLowerCase() ?? '';
  if (/^[0-9a-f]{64}$/.test(vk)) {
    params.set('vk', vk);
  }
  params.set('ts', String(Math.floor(Date.now() / 1000)));
  const handle = identity.username?.trim().replace(/^@+/, '') ?? '';
  if (handle) params.set('handle', handle);
  const name = identity.displayName?.trim() ?? '';
  if (name) params.set('name', name.slice(0, 64));
  return `anongram://user?${params.toString()}`;
}

export function parseDeviceLinkUri(raw: string): ParsedDeviceLinkQr | null {
  const trimmed = raw.trim();
  if (!trimmed) return null;

  const url = asAnongramUrl(trimmed);
  if (url) {
    const host = url.hostname.toLowerCase();
    const path = url.pathname.replace(/^\//, '').toLowerCase();
    const looksLikeLink =
      host === 'link' ||
      path === 'link' ||
      url.searchParams.has('sid') ||
      url.searchParams.has('sessionId');
    if (looksLikeLink) {
      const sid = firstParam(url, ['sid', 'sessionId']);
      const fp = firstParam(url, ['fp', 'fingerprint']);
      if (sid) return fp ? { sid, fp, raw: trimmed } : { sid, raw: trimmed };
    }
  }

  if (trimmed.includes('sid=')) {
    try {
      const params = new URLSearchParams(trimmed.includes('?') ? trimmed.slice(trimmed.indexOf('?') + 1) : trimmed);
      const sid = (params.get('sid') ?? params.get('sessionId') ?? '').trim();
      const fp = (params.get('fp') ?? params.get('fingerprint') ?? '').trim();
      if (sid) return fp ? { sid, fp, raw: trimmed } : { sid, raw: trimmed };
    } catch {
      return null;
    }
  }
  return null;
}

export function parseContactQr(raw: string): ParsedContactQr | null {
  const trimmed = raw.trim();
  if (!trimmed) return null;

  const url = asAnongramUrl(trimmed);
  if (url) {
    const host = url.hostname.toLowerCase();
    const pathId = url.pathname.replace(/^\//, '').trim();
    const contactHost = host === 'user' || host === 'contact' || host === 'u' || host === 'id';
    const httpsHost =
      host === 'api.anongram.kairat.engineer' ||
      host === 'anongram.kairat.engineer' ||
      host === 'anongram.me' ||
      host === 'jackson1488.github.io';

    if (contactHost || httpsHost) {
      const pk = firstParam(url, ['pk', 'id', 'publicid', 'public_id', 'pid']).toLowerCase();
      const handle = firstParam(url, ['handle', 'u', 'username']).replace(/^@+/, '');
      const displayName = firstParam(url, ['name', 'n', 'title']);
      const masterVkHex = firstParam(url, ['vk', 'mastervk']).toLowerCase();
      const pathCandidate = pathId && !pathId.includes('/') ? pathId : '';
      const publicId = (pk || (isHexPublicId(pathCandidate) || isStealthId(pathCandidate) ? pathCandidate : '')).toLowerCase();
      if (publicId || handle) {
        return {
          publicId: publicId || handle.toLowerCase(),
          handle: handle || undefined,
          displayName: displayName || undefined,
          masterVkHex: masterVkHex || undefined,
          raw: trimmed,
        };
      }
    }
  }

  const stripped = trimmed
    .replace(/^anongram:\/\/id\//i, '')
    .replace(/^ag:\/\/id\//i, '')
    .replace(/^ag:\/\//i, '')
    .split(/[?#]/)[0]
    .trim();

  if (isHexPublicId(stripped) || isStealthId(stripped)) {
    return { publicId: stripped.toLowerCase(), raw: trimmed };
  }
  if (isHandle(stripped)) {
    return { publicId: stripped.replace(/^@+/, '').toLowerCase(), handle: stripped.replace(/^@+/, ''), raw: trimmed };
  }
  return null;
}
