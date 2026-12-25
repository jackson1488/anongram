import type { AnonIdentity } from '../authStore';
import { kvStore, setAccountScope } from '../../../core/storage/kvStore';

const KEY_ACCOUNTS = 'auth.accounts.v1';
const KEY_IDENTITY = 'auth.identity';

export interface StoredAccount {
  id: string;
  displayName: string;
  handle: string;
  avatarUrl?: string;
  identity: AnonIdentity;
}

function readAccounts(): StoredAccount[] {
  const raw = kvStore.getJson<StoredAccount[]>(KEY_ACCOUNTS, []);
  return Array.isArray(raw) ? raw.filter((item) => item && typeof item.id === 'string' && item.identity) : [];
}

function writeAccounts(accounts: StoredAccount[]): void {
  kvStore.setJson(KEY_ACCOUNTS, accounts);
}

function summaryOf(identity: AnonIdentity): StoredAccount {
  return {
    id: identity.publicId.trim().toLowerCase(),
    displayName: identity.displayName,
    handle: identity.username,
    avatarUrl: identity.avatarUrl,
    identity,
  };
}

export const multiAccountStore = {
  list(): StoredAccount[] {
    return readAccounts();
  },

  remember(identity: AnonIdentity): void {
    const next = summaryOf(identity);
    const accounts = readAccounts().filter((item) => item.id !== next.id);
    accounts.unshift(next);
    writeAccounts(accounts);
    setAccountScope(next.id);
  },

  activate(identity: AnonIdentity): void {
    setAccountScope(identity.publicId);
    kvStore.setJson(KEY_IDENTITY, identity);
    window.location.reload();
  },

  switchTo(publicId: string): void {
    const id = publicId.trim().toLowerCase();
    const account = readAccounts().find((item) => item.id === id);
    if (!account) return;
    this.activate(account.identity);
  },

  /** Keep the current account and return to welcome so another one can be added. */
  addAnother(): void {
    kvStore.remove(KEY_IDENTITY);
    setAccountScope('');
    window.location.reload();
  },

  logoutCurrent(publicId: string): void {
    const id = publicId.trim().toLowerCase();
    const remaining = readAccounts().filter((item) => item.id !== id);
    writeAccounts(remaining);
    if (remaining.length > 0) {
      this.activate(remaining[0].identity);
      return;
    }
    kvStore.remove(KEY_IDENTITY);
    setAccountScope('');
  },
};
