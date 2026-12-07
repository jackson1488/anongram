import {
  generate12Words,
  normalizeSeed,
  validateMnemonic,
  validateMnemonic24,
} from '../../core/crypto/bip39';
import {
  buildSignedPassportBase64,
  deriveIdentity,
  deriveLiteRecoveryTokenHex,
  signHybridAuth,
  type UserIdentity,
} from '../../core/crypto/identity';
import { kvStore } from '../../core/storage/kvStore';
import { AuthRemoteApi as ApiClient } from './api/AuthRemoteApi';
import { AuthRemoteApi } from './data/AuthRemoteApi';

const KEY_IDENTITY = 'auth.identity';

export type AuthStatus = 'loading' | 'unauthenticated' | 'authenticated';

export interface AnonIdentity extends UserIdentity {
  avatarUrl?: string;
  bio?: string;
  isPinSet?: boolean;
  isLiteSession?: boolean;
  pendingServerSync?: boolean;
  deviceIdHex?: string;
  deviceSeedHex?: string;
}

export interface LinkedBundleCredential {
  publicId: string;
  masterVkHex?: string;
  pqMasterVkHex?: string;
  mldsaVkBase64?: string;
  handle?: string;
  nickname?: string;
  deviceIdHex?: string;
  deviceSeedHex?: string;
  avatarUri?: string;
}

export interface ProfilePatch {
  displayName?: string;
  username?: string;
  bio?: string;
  avatarUrl?: string;
}

type AuthListener = (status: AuthStatus, identity: AnonIdentity | null) => void;

class AuthStore {
  private status: AuthStatus = 'loading';
  private currentIdentity: AnonIdentity | null = null;
  private listeners = new Set<AuthListener>();

  constructor() {
    const saved = kvStore.getJson<AnonIdentity | null>(KEY_IDENTITY, null);
    window.setTimeout(() => {
      if (saved && saved.publicId) {
        this.currentIdentity = saved;
        this.status = 'authenticated';
      } else {
        this.status = 'unauthenticated';
      }
      this.emit();
    }, 650);
  }

  get authStatus(): AuthStatus {
    return this.status;
  }

  get identity(): AnonIdentity | null {
    return this.currentIdentity;
  }

  async generateDraftIdentity(
    displayName: string,
    avatarIndex = 0,
  ): Promise<AnonIdentity> {
    const seed = await generate12Words();
    return deriveIdentity(seed, displayName, '', avatarIndex);
  }

  confirmIdentity(identity: AnonIdentity): void {
    this.currentIdentity = identity;
    this.status = 'authenticated';
    kvStore.setJson(KEY_IDENTITY, identity);
    this.emit();
  }

  async registerOnServer(params: {
    identity: UserIdentity;
    handle: string | null;
    password: string | null;
  }): Promise<void> {
    const { identity, handle, password } = params;
    const handleNorm = handle ? handle.replace(/^@+/, '').toLowerCase() : '';
    const nonce = await ApiClient.fetchChallenge(identity.publicId, 'register');
    const passportBlobBase64 = await buildSignedPassportBase64(
      identity.seedPhrase,
      1,
      identity.displayName,
      handleNorm || null,
    );
    const sig = await signHybridAuth(
      identity.seedPhrase,
      'register',
      identity.publicId,
      nonce,
      `${handleNorm}|1`,
    );
    const liteAuthTokenHex =
      password && password.length >= 6
        ? await deriveLiteRecoveryTokenHex(password, identity.publicId)
        : null;

    await ApiClient.registerAccount({
      publicId: identity.publicId,
      passportBlobBase64,
      nonce,
      ed25519Hex: sig.ed25519Hex,
      mldsaBase64: sig.mldsaBase64,
      handle: handleNorm || null,
      displayName: identity.displayName,
      liteAuthTokenHex,
      deviceIdHex: identity.masterDeviceIdHex || identity.publicId.slice(0, 32),
      deviceName: 'AnonGram Web',
    });
  }

  async restoreFromSeed(rawSeed: string): Promise<AnonIdentity | null> {
    const words = normalizeSeed(rawSeed);
    const valid =
      words.length === 24
        ? await validateMnemonic24(words)
        : words.length === 12 && (await validateMnemonic(words));
    if (!valid) return null;
    let identity = await deriveIdentity(words, 'AnonUser', '', 0);
    try {
      const lookup = await ApiClient.lookupAccountByLogin(identity.publicId);
      if (lookup.burned) {
        throw new Error('account_burned');
      }
      if (lookup.exists && lookup.handle) {
        const cleanHandle = lookup.handle.replace(/^@+/, '');
        identity = {
          ...identity,
          displayName: cleanHandle,
          username: `@${cleanHandle}`,
        };
      }
    } catch (err) {
      if (err instanceof Error && err.message === 'account_burned') throw err;
      // Offline restore is still valid cryptographically
    }
    this.confirmIdentity(identity);
    return identity;
  }

  async loginLite(identifier: string, password: string): Promise<AnonIdentity> {
    const resp = await AuthRemoteApi.recoverLite({ identifier, password });
    const cleanHandle = resp.handle?.replace(/^@+/, '') || '';
    const identity: AnonIdentity = {
      publicId: resp.publicId,
      fingerprint: resp.publicId.toUpperCase().match(/.{1,4}/g)?.join(' ') ?? resp.publicId,
      ed25519PublicKey: resp.masterVkHex ? `ed25519:${resp.masterVkHex}` : `ed25519:${resp.publicId}`,
      displayName: resp.displayName || cleanHandle || 'AnonUser',
      username: cleanHandle ? `@${cleanHandle}` : `@${resp.publicId.slice(0, 8)}`,
      avatarIndex: 0,
      seedPhrase: [],
      createdAt: Date.now(),
      bio: resp.bio,
    };
    this.confirmIdentity(identity);
    return identity;
  }

  loginWithLinkedBundle(cred: LinkedBundleCredential): AnonIdentity {
    const cleanHandle = cred.handle?.replace(/^@+/, '').trim() || '';
    const cleanNickname = cred.nickname?.trim() || '';
    const identity: AnonIdentity = {
      publicId: cred.publicId,
      fingerprint:
        cred.publicId.slice(0, 32).toUpperCase().match(/.{1,4}/g)?.join(' ') ??
        cred.publicId,
      ed25519PublicKey: cred.masterVkHex || cred.publicId,
      masterVkHex: cred.masterVkHex,
      pqMasterVkHex: cred.pqMasterVkHex,
      mldsaVkBase64: cred.mldsaVkBase64,
      displayName: cleanNickname || cleanHandle || 'AnonUser',
      username: cleanHandle ? `@${cleanHandle}` : `@${cred.publicId.slice(0, 8)}`,
      avatarIndex: 0,
      seedPhrase: [],
      createdAt: Date.now(),
      avatarUrl: cred.avatarUri || undefined,
      deviceIdHex: cred.deviceIdHex,
      deviceSeedHex: cred.deviceSeedHex,
    };
    this.confirmIdentity(identity);
    return identity;
  }

  updateProfile(patchOrName: ProfilePatch | string, legacyUsername?: string): void {
    if (!this.currentIdentity) return;
    const patch: ProfilePatch =
      typeof patchOrName === 'string'
        ? { displayName: patchOrName, username: legacyUsername }
        : patchOrName;

    const nextDisplayName =
      patch.displayName !== undefined
        ? patch.displayName.trim() || this.currentIdentity.displayName
        : this.currentIdentity.displayName;

    let nextUsername = this.currentIdentity.username;
    if (patch.username !== undefined) {
      const cleanUser = patch.username.trim().replace(/^@+/, '');
      nextUsername = cleanUser ? `@${cleanUser}` : this.currentIdentity.username;
    }

    const nextBio =
      patch.bio !== undefined ? patch.bio.trim() : this.currentIdentity.bio;

    const nextAvatarUrl =
      patch.avatarUrl !== undefined ? patch.avatarUrl : this.currentIdentity.avatarUrl;

    this.currentIdentity = {
      ...this.currentIdentity,
      displayName: nextDisplayName,
      username: nextUsername,
      bio: nextBio,
      avatarUrl: nextAvatarUrl,
    };
    kvStore.setJson(KEY_IDENTITY, this.currentIdentity);
    this.emit();
  }

  logout(): void {
    this.currentIdentity = null;
    this.status = 'unauthenticated';
    kvStore.remove(KEY_IDENTITY);
    this.emit();
  }

  subscribe(fn: AuthListener): () => void {
    this.listeners.add(fn);
    return () => this.listeners.delete(fn);
  }

  private emit(): void {
    for (const fn of this.listeners) {
      fn(this.status, this.currentIdentity);
    }
  }
}

export const authStore = new AuthStore();

export function loginWithLinkedBundle(cred: LinkedBundleCredential): AnonIdentity {
  return authStore.loginWithLinkedBundle(cred);
}
