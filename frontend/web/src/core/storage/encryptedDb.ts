/**
 * Encrypted Browser Storage (IndexedDB + WebCrypto non-extractable AES-GCM-256).
 *
 * Mirrors Android EncryptedSharedPreferences / SQLCipher:
 * - Generates a non-extractable AES-GCM-256 CryptoKey stored in IndexedDB (`keys` store).
 * - Encrypts every record (`iv(12) || ciphertext`) in IndexedDB (`vault` store).
 * - Automatically migrates any legacy plaintext `localStorage` `anongram.*` keys into
 *   the encrypted vault on startup and deletes the plaintext `localStorage` entries.
 */

const DB_NAME = 'anongram_encrypted_db';
const DB_VERSION = 1;
const STORE_KEYS = 'keys';
const STORE_VAULT = 'vault';
const MASTER_KEY_ID = 'master_aes_gcm_v1';
const LEGACY_PREFIX = 'anongram.';

interface VaultRecord {
  key: string;
  iv: Uint8Array;
  ct: ArrayBuffer;
}

class EncryptedDb {
  private db: IDBDatabase | null = null;
  private cryptoKey: CryptoKey | null = null;
  private cache = new Map<string, string>();
  private ready = false;
  private initPromise: Promise<void> | null = null;
  private pendingWrites = new Set<Promise<void>>();
  private unloadBound = false;

  async init(): Promise<void> {
    if (this.ready) return;
    if (this.initPromise) return this.initPromise;
    this.initPromise = this._initInternal();
    return this.initPromise;
  }

  private async _initInternal(): Promise<void> {
    if (typeof indexedDB === 'undefined' || typeof crypto === 'undefined' || !crypto.subtle) {
      this.hydrateFromLocalStorageFallback();
      this.ready = true;
      return;
    }

    try {
      this.db = await this.openDb();
      this.cryptoKey = await this.getOrCreateKey(this.db);
      await this.loadAllRecords(this.db, this.cryptoKey);
      await this.migrateLegacyLocalStorage();
      this.ready = true;
      this.bindUnloadFlush();
    } catch {
      this.hydrateFromLocalStorageFallback();
      this.ready = true;
    }
  }

  async flush(): Promise<void> {
    if (this.pendingWrites.size === 0) return;
    await Promise.all([...this.pendingWrites]);
  }

  private bindUnloadFlush(): void {
    if (this.unloadBound || typeof window === 'undefined') return;
    this.unloadBound = true;
    const flushNow = () => {
      void this.flush();
    };
    window.addEventListener('pagehide', flushNow);
    window.addEventListener('beforeunload', flushNow);
    document.addEventListener('visibilitychange', () => {
      if (document.visibilityState === 'hidden') flushNow();
    });
  }

  private trackWrite(task: Promise<void>): void {
    this.pendingWrites.add(task);
    void task.finally(() => {
      this.pendingWrites.delete(task);
    });
  }

  isReady(): boolean {
    return this.ready;
  }

  listEntries(): Array<[string, string]> {
    return [...this.cache.entries()];
  }

  getSync(key: string): string | null {
    if (this.cache.has(key)) {
      return this.cache.get(key) ?? null;
    }
    try {
      return window.localStorage.getItem(LEGACY_PREFIX + key);
    } catch {
      return null;
    }
  }

  setSync(key: string, value: string): void {
    this.cache.set(key, value);
    if (this.db && this.cryptoKey) {
      try {
        window.localStorage.removeItem(LEGACY_PREFIX + key);
      } catch {
        // ignore
      }
      this.trackWrite(this.encryptAndPut(this.db, this.cryptoKey, key, value));
    } else {
      try {
        window.localStorage.setItem(LEGACY_PREFIX + key, value);
      } catch {
        // ignore
      }
    }
  }

  removeSync(key: string): void {
    this.cache.delete(key);
    try {
      window.localStorage.removeItem(LEGACY_PREFIX + key);
    } catch {
      // ignore
    }
    if (this.db) {
      this.trackWrite(this.deleteRecord(this.db, key));
    }
  }

  async wipeAll(): Promise<void> {
    this.cache.clear();
    try {
      const toRemove: string[] = [];
      for (let i = 0; i < window.localStorage.length; i++) {
        const k = window.localStorage.key(i);
        if (k && k.startsWith(LEGACY_PREFIX)) toRemove.push(k);
      }
      for (const k of toRemove) window.localStorage.removeItem(k);
    } catch {
      // ignore
    }

    if (this.db) {
      await new Promise<void>((resolve) => {
        try {
          const tx = this.db!.transaction([STORE_VAULT], 'readwrite');
          tx.objectStore(STORE_VAULT).clear();
          tx.oncomplete = () => resolve();
          tx.onerror = () => resolve();
        } catch {
          resolve();
        }
      });
    }
  }

  private hydrateFromLocalStorageFallback(): void {
    try {
      for (let i = 0; i < window.localStorage.length; i++) {
        const k = window.localStorage.key(i);
        if (k && k.startsWith(LEGACY_PREFIX)) {
          const val = window.localStorage.getItem(k);
          if (val !== null) {
            this.cache.set(k.slice(LEGACY_PREFIX.length), val);
          }
        }
      }
    } catch {
      // ignore
    }
  }

  private openDb(): Promise<IDBDatabase> {
    return new Promise((resolve, reject) => {
      const req = indexedDB.open(DB_NAME, DB_VERSION);
      req.onupgradeneeded = () => {
        const db = req.result;
        if (!db.objectStoreNames.contains(STORE_KEYS)) {
          db.createObjectStore(STORE_KEYS);
        }
        if (!db.objectStoreNames.contains(STORE_VAULT)) {
          db.createObjectStore(STORE_VAULT, { keyPath: 'key' });
        }
      };
      req.onsuccess = () => resolve(req.result);
      req.onerror = () => reject(req.error);
    });
  }

  private async getOrCreateKey(db: IDBDatabase): Promise<CryptoKey> {
    const existing = await new Promise<CryptoKey | null>((resolve) => {
      try {
        const tx = db.transaction(STORE_KEYS, 'readonly');
        const req = tx.objectStore(STORE_KEYS).get(MASTER_KEY_ID);
        req.onsuccess = () => resolve((req.result as CryptoKey | undefined) ?? null);
        req.onerror = () => resolve(null);
      } catch {
        resolve(null);
      }
    });
    if (existing) return existing;

    const generated = await crypto.subtle.generateKey(
      { name: 'AES-GCM', length: 256 },
      false, // non-extractable!
      ['encrypt', 'decrypt'],
    );

    await new Promise<void>((resolve) => {
      try {
        const tx = db.transaction(STORE_KEYS, 'readwrite');
        tx.objectStore(STORE_KEYS).put(generated, MASTER_KEY_ID);
        tx.oncomplete = () => resolve();
        tx.onerror = () => resolve();
      } catch {
        resolve();
      }
    });
    return generated;
  }

  private async loadAllRecords(db: IDBDatabase, key: CryptoKey): Promise<void> {
    const records = await new Promise<VaultRecord[]>((resolve) => {
      try {
        const tx = db.transaction(STORE_VAULT, 'readonly');
        const req = tx.objectStore(STORE_VAULT).getAll();
        req.onsuccess = () => resolve((req.result as VaultRecord[]) ?? []);
        req.onerror = () => resolve([]);
      } catch {
        resolve([]);
      }
    });

    const dec = new TextDecoder();
    for (const rec of records) {
      try {
        const iv = rec.iv instanceof Uint8Array ? rec.iv : new Uint8Array(rec.iv);
        const plainBuf = await crypto.subtle.decrypt(
          { name: 'AES-GCM', iv: new Uint8Array(iv) },
          key,
          rec.ct,
        );
        this.cache.set(rec.key, dec.decode(plainBuf));
      } catch {
        // corrupted or key mismatch — skip safely
      }
    }
  }

  private async migrateLegacyLocalStorage(): Promise<void> {
    if (!this.db || !this.cryptoKey) return;
    try {
      const legacyKeys: Array<{ shortKey: string; fullKey: string; val: string }> = [];
      for (let i = 0; i < window.localStorage.length; i++) {
        const fullKey = window.localStorage.key(i);
        if (fullKey && fullKey.startsWith(LEGACY_PREFIX)) {
          const val = window.localStorage.getItem(fullKey);
          if (val !== null) {
            legacyKeys.push({
              shortKey: fullKey.slice(LEGACY_PREFIX.length),
              fullKey,
              val,
            });
          }
        }
      }
      for (const item of legacyKeys) {
        if (!this.cache.has(item.shortKey)) {
          this.cache.set(item.shortKey, item.val);
          await this.encryptAndPut(this.db, this.cryptoKey, item.shortKey, item.val);
        }
        window.localStorage.removeItem(item.fullKey);
      }
    } catch {
      // ignore
    }
  }

  private async encryptAndPut(
    db: IDBDatabase,
    key: CryptoKey,
    recordKey: string,
    plaintext: string,
  ): Promise<void> {
    try {
      const iv = crypto.getRandomValues(new Uint8Array(12));
      const encoded = new TextEncoder().encode(plaintext);
      const ct = await crypto.subtle.encrypt({ name: 'AES-GCM', iv }, key, encoded);
      await new Promise<void>((resolve) => {
        const tx = db.transaction(STORE_VAULT, 'readwrite');
        tx.objectStore(STORE_VAULT).put({ key: recordKey, iv, ct } satisfies VaultRecord);
        tx.oncomplete = () => resolve();
        tx.onerror = () => resolve();
      });
    } catch {
      // ignore write errors in restricted storage modes
    }
  }

  private async deleteRecord(db: IDBDatabase, recordKey: string): Promise<void> {
    try {
      await new Promise<void>((resolve) => {
        const tx = db.transaction(STORE_VAULT, 'readwrite');
        tx.objectStore(STORE_VAULT).delete(recordKey);
        tx.oncomplete = () => resolve();
        tx.onerror = () => resolve();
      });
    } catch {
      // ignore
    }
  }
}

export const encryptedDb = new EncryptedDb();

export function estimateVaultBytes(): { messages: number; media: number; total: number } {
  let messages = 0;
  let media = 0;
  let total = 0;
  for (const [key, value] of encryptedDb.listEntries()) {
    const bytes = (key.length + value.length) * 2;
    total += bytes;
    if (key.includes('chats.') || key.includes('messages')) messages += bytes;
    if (value.includes('data:image') || value.includes('data:audio') || value.includes('data:video')) media += bytes;
  }
  return { messages, media, total };
}
