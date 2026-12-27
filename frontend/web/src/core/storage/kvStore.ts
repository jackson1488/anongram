import { encryptedDb } from './encryptedDb';

const SCOPED_PREFIXES = ['chats.', 'contacts.', 'drafts.', 'dr.', 'user_profile.', 'privacy.'];
let accountScope = '';

export function setAccountScope(publicId: string): void {
  accountScope = publicId.trim().toLowerCase();
}

function storageKey(key: string): string {
  if (!accountScope) return key;
  if (SCOPED_PREFIXES.some((prefix) => key.startsWith(prefix))) {
    return `acct.${accountScope}.${key}`;
  }
  return key;
}

export const kvStore = {
  getString(key: string, fallback = ''): string {
    const scoped = storageKey(key);
    const val = encryptedDb.getSync(scoped);
    if (val !== null) return val;
    if (scoped !== key) {
      const legacy = encryptedDb.getSync(key);
      if (legacy !== null) {
        encryptedDb.setSync(scoped, legacy);
        return legacy;
      }
    }
    return fallback;
  },

  setString(key: string, value: string): void {
    encryptedDb.setSync(storageKey(key), value);
  },

  getNumber(key: string, fallback: number): number {
    const raw = this.getString(key, '');
    if (!raw) return fallback;
    const parsed = Number(raw);
    return Number.isFinite(parsed) ? parsed : fallback;
  },

  setNumber(key: string, value: number): void {
    this.setString(key, String(value));
  },

  getBool(key: string, fallback: boolean): boolean {
    const raw = this.getString(key, '');
    if (raw === 'true') return true;
    if (raw === 'false') return false;
    return fallback;
  },

  setBool(key: string, value: boolean): void {
    this.setString(key, value ? 'true' : 'false');
  },

  getJson<T>(key: string, fallback: T): T {
    const raw = this.getString(key, '');
    if (!raw) return fallback;
    try {
      return JSON.parse(raw) as T;
    } catch {
      return fallback;
    }
  },

  setJson<T>(key: string, value: T): void {
    try {
      this.setString(key, JSON.stringify(value));
    } catch {
      // ignore
    }
  },

  remove(key: string): void {
    encryptedDb.removeSync(storageKey(key));
  },

  wipeAll(): Promise<void> {
    return encryptedDb.wipeAll();
  },
};
