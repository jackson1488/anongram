import {
  normalizeSeed,
  validateMnemonic,
  validateMnemonic24,
} from '../../core/crypto/bip39';
import { NativeCryptoBridge } from '../../core/crypto/NativeCryptoBridge';
import {
  buildSignedPassportBase64,
  deriveIdentity,
  deriveLiteRecoveryTokenHex,
  signDeviceAuthHex,
  signHybridAuth,
  type UserIdentity,
} from '../../core/crypto/identity';
import { encryptedDb } from '../../core/storage/encryptedDb';
import { kvStore, setAccountScope } from '../../core/storage/kvStore';
import { multiAccountStore } from './data/MultiAccountStore';
import { denyIf, devicePolicy } from '../settings/devices/remote/data/devicePolicy';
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

function isValidRealIdentity(id: AnonIdentity | null): id is AnonIdentity {
  if (!id || typeof id.publicId !== 'string') return false;
  if (!/^[0-9a-f]{64}$/i.test(id.publicId.trim())) return false;
  const hasSeed24 = Array.isArray(id.seedPhrase) && id.seedPhrase.length === 24;
  const hasDeviceKey = typeof id.deviceSeedHex === 'string' && /^[0-9a-f]{64}$/i.test(id.deviceSeedHex.trim());
  return hasSeed24 || hasDeviceKey;
}

function withDeviceIds(id: AnonIdentity): AnonIdentity {
  if (!Array.isArray(id.seedPhrase) || id.seedPhrase.length !== 24) return id;
  try {
    const derived = NativeCryptoBridge.deriveIdentity24(id.seedPhrase.join(' '));
    const masterDeviceIdHex = (id.masterDeviceIdHex || derived.masterDeviceIdHex || '').trim().toLowerCase();
    const deviceIdHex = (id.deviceIdHex || masterDeviceIdHex).trim().toLowerCase();
    if (id.masterDeviceIdHex === masterDeviceIdHex && id.deviceIdHex === deviceIdHex) return id;
    return { ...id, masterDeviceIdHex, deviceIdHex };
  } catch {
    return id;
  }
}

class AuthStore {
  private status: AuthStatus = 'loading';
  private currentIdentity: AnonIdentity | null = null;
  private listeners = new Set<AuthListener>();

  constructor() {
    // Vault restore happens in hydrateFromVault() after encryptedDb.init().
    // Reading identity in the constructor ran before IndexedDB decrypt and dropped the session.
  }

  hydrateFromVault(): void {
    const saved = kvStore.getJson<AnonIdentity | null>(KEY_IDENTITY, null);
    if (isValidRealIdentity(saved)) {
      const repaired = withDeviceIds(saved);
      this.currentIdentity = repaired;
      this.status = 'authenticated';
      setAccountScope(repaired.publicId);
      kvStore.setJson(KEY_IDENTITY, repaired);
      multiAccountStore.remember(repaired);
    } else {
      if (saved) {
        kvStore.remove(KEY_IDENTITY);
      }
      this.status = 'unauthenticated';
    }
    this.emit();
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
    const seed = NativeCryptoBridge.generateSeed24()
      .trim()
      .toLowerCase()
      .split(/\s+/)
      .filter(Boolean);
    return deriveIdentity(seed, displayName, '', avatarIndex);
  }

  confirmIdentity(identity: AnonIdentity): void {
    identity = withDeviceIds(identity);
    this.currentIdentity = identity;
    this.status = 'authenticated';
    setAccountScope(identity.publicId);
    kvStore.setJson(KEY_IDENTITY, identity);
    multiAccountStore.remember(identity);
    void encryptedDb.flush();
    this.emit();
    if (!identity.avatarUrl && /^[0-9a-f]{64}$/i.test(identity.publicId)) {
      void this.fetchServerAvatarIfMissing(identity.publicId);
    }
  }

  private async fetchServerAvatarIfMissing(publicId: string): Promise<void> {
    try {
      const res = await fetch(
        `${ApiClient.getApiBaseUrl()}/api/v1/account/${encodeURIComponent(publicId)}/avatar`,
        { headers: { Accept: 'application/json' } },
      );
      if (!res.ok) return;
      const data = (await res.json()) as { avatarSpec?: string };
      const spec = typeof data.avatarSpec === 'string' ? data.avatarSpec.trim() : '';
      if (spec.startsWith('img|') && spec.length > 4) {
        const b64 = spec.slice(4);
        const dataUrl = b64.startsWith('data:') ? b64 : `data:image/jpeg;base64,${b64}`;
        if (this.currentIdentity?.publicId === publicId && !this.currentIdentity.avatarUrl) {
          this.currentIdentity = { ...this.currentIdentity, avatarUrl: dataUrl };
          kvStore.setJson(KEY_IDENTITY, this.currentIdentity);
          multiAccountStore.remember(this.currentIdentity);
          this.emit();
        }
      }
    } catch {
      // ignore offline
    }
  }

  async registerOnServer(params: {
    identity: UserIdentity;
    handle: string | null;
    password: string | null;
  }): Promise<void> {
    const { identity, handle, password } = params;
    const handleNorm = handle ? handle.replace(/^@+/, '').toLowerCase() : '';
    const nonce = await ApiClient.fetchChallenge(identity.publicId, 'register');
    const masterDeviceIdHex = (identity.masterDeviceIdHex || identity.publicId.slice(0, 32)).trim().toLowerCase();
    const masterVk = (identity.masterVkHex || identity.ed25519PublicKey || '').trim().toLowerCase();
    const passportBlobBase64 = await buildSignedPassportBase64(
      identity.seedPhrase,
      1,
      identity.displayName,
      handleNorm || null,
      masterDeviceIdHex && masterVk
        ? [{
            deviceIdHex: masterDeviceIdHex,
            ed25519VkHex: masterVk,
            mldsaVkBase64: identity.mldsaVkBase64 ?? '',
            addedAt: Math.floor(Date.now() / 1000),
            revoked: false,
          }]
        : [],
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
      platform: 'web',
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
      deviceIdHex: resp.deviceIdHex,
      deviceSeedHex: resp.deviceSeedHex,
      isLiteSession: true,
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
    const patchPreview: ProfilePatch =
      typeof patchOrName === 'string'
        ? { displayName: patchOrName, username: legacyUsername }
        : patchOrName;
    const policy = devicePolicy();
    if (patchPreview.avatarUrl !== undefined && denyIf('canEditAvatars', policy.canEditAvatars)) return;
    if (
      (patchPreview.displayName !== undefined ||
        patchPreview.username !== undefined ||
        patchPreview.bio !== undefined) &&
      denyIf('canEditProfile', policy.canEditProfile)
    ) {
      return;
    }
    this.applyProfilePatch(patchPreview);
  }

  private applyProfilePatch(patch: ProfilePatch): void {
    if (!this.currentIdentity) return;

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
    multiAccountStore.remember(this.currentIdentity);
    this.emit();

    const hasMasterSeed = this.currentIdentity.seedPhrase.length >= 12;
    const hasDeviceSeed = Boolean(this.currentIdentity.deviceSeedHex && this.currentIdentity.deviceIdHex);
    if (hasMasterSeed || hasDeviceSeed) {
      void this.syncProfileToServer(patch);
    }
  }

  private async signAction(
    identity: AnonIdentity,
    action: string,
    nonce: string,
    extra: string,
  ): Promise<{ ed25519Hex: string; mldsaBase64: string; deviceIdHex?: string }> {
    const deviceIdHex = (identity.deviceIdHex || identity.masterDeviceIdHex)?.trim();
    if (identity.seedPhrase.length >= 12) {
      const sig = await signHybridAuth(
        identity.seedPhrase,
        action,
        identity.publicId,
        nonce,
        extra,
      );
      return {
        ed25519Hex: sig.ed25519Hex,
        mldsaBase64: sig.mldsaBase64,
        ...(deviceIdHex ? { deviceIdHex } : {}),
      };
    }
    if (identity.deviceSeedHex && identity.deviceIdHex) {
      return {
        ed25519Hex: signDeviceAuthHex(
          identity.deviceSeedHex,
          action,
          identity.publicId,
          nonce,
          extra,
        ),
        mldsaBase64: '',
        deviceIdHex: identity.deviceIdHex.trim(),
      };
    }
    throw new Error('no_signing_key');
  }

  private toAvatarSpec(avatarUrl: string): string {
    const trimmed = avatarUrl.trim();
    if (!trimmed) return '';
    if (trimmed.startsWith('img|') || trimmed.startsWith('emoji|')) {
      return trimmed;
    }
    const base64Marker = ';base64,';
    const idx = trimmed.indexOf(base64Marker);
    if (trimmed.startsWith('data:') && idx !== -1) {
      return `img|${trimmed.slice(idx + base64Marker.length)}`;
    }
    return trimmed;
  }

  private async syncProfileToServer(patch: ProfilePatch): Promise<void> {
    const identity = this.currentIdentity;
    if (!identity) return;

    const hasMasterSeed = identity.seedPhrase.length >= 12;
    const hasDeviceSeed = Boolean(identity.deviceSeedHex && identity.deviceIdHex);
    if (!hasMasterSeed && !hasDeviceSeed) return;

    const rawDeviceId = (identity.deviceIdHex || identity.masterDeviceIdHex || '').trim().toLowerCase();
    const actorTag = rawDeviceId || 'master';

    try {
      if (patch.displayName !== undefined || patch.bio !== undefined) {
        const nonce = await ApiClient.fetchChallenge(identity.publicId, 'profile_sync');
        const sig = await this.signAction(identity, 'profile_sync', nonce, actorTag);
        await ApiClient.updateAccountProfile({
          publicId: identity.publicId,
          deviceIdHex: sig.deviceIdHex,
          ...(patch.displayName !== undefined ? { displayName: identity.displayName } : {}),
          ...(patch.bio !== undefined ? { bio: identity.bio ?? '' } : {}),
          nonce,
          ed25519Hex: sig.ed25519Hex,
          mldsaBase64: sig.mldsaBase64,
        });
      }

      if (patch.avatarUrl !== undefined) {
        const avatarSpec = this.toAvatarSpec(identity.avatarUrl ?? '');
        const specByteLen = new TextEncoder().encode(avatarSpec).length;
        const extra = `${actorTag}:${specByteLen}`;
        const nonce = await ApiClient.fetchChallenge(identity.publicId, 'set_avatar');
        const sig = await this.signAction(identity, 'set_avatar', nonce, extra);
        await ApiClient.setAccountAvatar({
          publicId: identity.publicId,
          deviceIdHex: sig.deviceIdHex,
          avatarSpec,
          nonce,
          ed25519Hex: sig.ed25519Hex,
          mldsaBase64: sig.mldsaBase64,
        });
      }
    } catch {
      // Non-blocking: local UI stays instant even when offline or unauthenticated on relay
    }
  }

  logout(): void {
    const publicId = this.currentIdentity?.publicId;
    if (publicId) {
      const remaining = multiAccountStore.list().filter((item) => item.id !== publicId.trim().toLowerCase());
      if (remaining.length > 0) {
        multiAccountStore.logoutCurrent(publicId);
        return;
      }
      multiAccountStore.logoutCurrent(publicId);
    } else {
      kvStore.remove(KEY_IDENTITY);
      setAccountScope('');
    }
    this.currentIdentity = null;
    this.status = 'unauthenticated';
    this.emit();
  }

  switchAccount(publicId: string): void {
    if (this.currentIdentity) multiAccountStore.remember(this.currentIdentity);
    multiAccountStore.switchTo(publicId);
  }

  addAccount(): void {
    if (this.currentIdentity) multiAccountStore.remember(this.currentIdentity);
    this.currentIdentity = null;
    this.status = 'unauthenticated';
    multiAccountStore.addAnother();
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
