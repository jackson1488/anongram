import { pbkdf2Async } from '@noble/hashes/pbkdf2.js';
import { sha256 } from '@noble/hashes/sha2.js';
import { bytesToHex, utf8ToBytes } from '@noble/hashes/utils.js';
import { NativeCryptoBridge } from './NativeCryptoBridge';

export const AVATAR_GRADIENTS: Array<[string, string]> = [
  ['#8B5CF6', '#3B82F6'],
  ['#EC4899', '#8B5CF6'],
  ['#10B981', '#06B6D4'],
  ['#F59E0B', '#EF4444'],
  ['#6366F1', '#A855F7'],
];

export interface LinkKemKeypair {
  publicKeyBase64: string;
  secretKeyBase64: string;
  fingerprintHex: string;
}

export interface UserIdentity {
  publicId: string;
  fingerprint: string;
  ed25519PublicKey: string;
  masterVkHex?: string;
  pqMasterVkHex?: string;
  mldsaVkBase64?: string;
  masterDeviceIdHex?: string;
  displayName: string;
  username: string;
  avatarIndex: number;
  seedPhrase: string[];
  createdAt: number;
}

export function bytesToBase64(bytes: Uint8Array): string {
  let binary = '';
  const chunkSize = 0x8000;
  for (let i = 0; i < bytes.length; i += chunkSize) {
    binary += String.fromCharCode(...bytes.subarray(i, i + chunkSize));
  }
  return btoa(binary);
}

export function base64ToBytes(b64: string): Uint8Array {
  const normalized = b64.trim().replace(/-/g, '+').replace(/_/g, '/');
  const pad = normalized.length % 4;
  const padded = pad === 0 ? normalized : normalized + '='.repeat(4 - pad);
  const bin = atob(padded);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) {
    out[i] = bin.charCodeAt(i);
  }
  return out;
}

function fingerprintOf(publicId: string): string {
  return publicId
    .slice(0, 32)
    .toUpperCase()
    .match(/.{1,4}/g)!
    .join(' ');
}

/** Derives a full post-quantum hybrid identity from a BIP-39 seed phrase via the Rust core. */
export async function deriveIdentity(
  seedPhrase: string[],
  displayName: string,
  username = '',
  avatarIndex = 0,
): Promise<UserIdentity> {
  const normalizedWords = seedPhrase.map((w) => w.trim().toLowerCase()).filter(Boolean);
  const derived = NativeCryptoBridge.deriveIdentity24(normalizedWords.join(' '));
  const cleanName = displayName.trim() || 'GhostWalker';
  const cleanUser = username.trim().replace(/^@+/, '');

  return {
    publicId: derived.publicId,
    fingerprint: fingerprintOf(derived.publicId),
    ed25519PublicKey: derived.ed25519VkHex,
    masterVkHex: derived.ed25519VkHex,
    pqMasterVkHex: derived.pqMasterVkHex,
    mldsaVkBase64: derived.mldsaVkBase64,
    masterDeviceIdHex: derived.masterDeviceIdHex,
    displayName: cleanName,
    username: cleanUser ? `@${cleanUser}` : `@${derived.publicId.slice(0, 8)}`,
    avatarIndex: avatarIndex % AVATAR_GRADIENTS.length,
    seedPhrase: normalizedWords,
    createdAt: Date.now(),
  };
}

export async function signHybridAuth(
  seedPhrase: string[],
  action: string,
  publicId: string,
  nonce: string,
  extra: string,
): Promise<{ ed25519Hex: string; mldsaBase64: string }> {
  const message = utf8ToBytes(`ANONGRAM_AUTH_V1|${action}|${publicId}|${nonce}|${extra}`);
  return NativeCryptoBridge.signChallenge(seedPhrase.join(' '), message);
}

export function signDeviceAuthHex(
  seedHex: string,
  action: string,
  publicId: string,
  nonce: string,
  extra: string,
): string {
  const message = utf8ToBytes(`ANONGRAM_AUTH_V1|${action}|${publicId}|${nonce}|${extra}`);
  return NativeCryptoBridge.signWithDeviceSeedHex(seedHex, message);
}

export interface PassportDeviceEntry {
  deviceIdHex: string;
  ed25519VkHex: string;
  mldsaVkBase64?: string;
  addedAt?: number;
  revoked?: boolean;
}

export async function buildSignedPassportBase64(
  seedPhrase: string[],
  version: number,
  displayName: string,
  handle?: string | null,
  devices: PassportDeviceEntry[] = [],
): Promise<string> {
  const profilePlain = utf8ToBytes(
    JSON.stringify({
      displayName,
      handle: handle || null,
    }),
  );
  const devicesJson = devices.length
    ? JSON.stringify(
        devices.map((device) => ({
          deviceIdHex: device.deviceIdHex.trim().toLowerCase(),
          ed25519VkHex: device.ed25519VkHex.trim().toLowerCase(),
          mldsaVkBase64: device.mldsaVkBase64 ?? '',
          addedAt: device.addedAt ?? 0,
          revoked: Boolean(device.revoked),
        })),
      )
    : '';
  const blob = NativeCryptoBridge.buildSignedPassport(
    seedPhrase.join(' '),
    version,
    devicesJson,
    profilePlain,
  );
  return bytesToBase64(blob);
}

export async function deriveLiteRecoveryTokenHex(
  password: string,
  publicId: string,
): Promise<string> {
  const passwordUtf8 = utf8ToBytes(password);
  const salt = utf8ToBytes('anongram/lite-recovery/v1|' + publicId.trim().toLowerCase());
  const derived = await pbkdf2Async(sha256, passwordUtf8, salt, {
    c: 60_000,
    dkLen: 32,
  });
  return bytesToHex(derived);
}

export function generateDeviceKeypair(): {
  deviceIdHex: string;
  devicePkHex: string;
  deviceSeedHex: string;
} {
  return NativeCryptoBridge.generateDeviceKeypair();
}

export function generateLinkKemKeypair(): LinkKemKeypair {
  return NativeCryptoBridge.generateLinkKemKeypair();
}

export function openTransferArchiveAgdt(kem: LinkKemKeypair, blob: Uint8Array): Uint8Array {
  return NativeCryptoBridge.openTransferArchive(kem.secretKeyBase64, blob);
}

export function sealTransferArchiveAgdt(recipientPkB64: string, plainBytes: Uint8Array): Uint8Array {
  return NativeCryptoBridge.sealTransferArchive(recipientPkB64, plainBytes);
}

export function formatKeyExportText(identity: UserIdentity): string {
  const timestamp = new Date().toISOString();
  const lines = [
    '# AnonGram Public Identity Key (.anongram-key.txt)',
    `# Exported: ${timestamp}`,
    `Public ID: ${identity.publicId}`,
    `MasterVK Ed25519: ${identity.masterVkHex || identity.ed25519PublicKey}`,
  ];
  const cleanHandle = identity.username.trim().replace(/^@+/, '');
  if (cleanHandle) {
    lines.push(`Handle: @${cleanHandle}`);
  }
  if (identity.pqMasterVkHex) {
    lines.push(`PQ MasterVK: ${identity.pqMasterVkHex}`);
  }
  return lines.join('\n') + '\n';
}

export function parsePublicKeyInput(raw: string): string | null {
  if (!raw || !raw.trim()) return null;

  const publicIdMatch = raw.match(/^\s*(?:#\s*)?Public\s+ID\s*:\s*(?:0x)?([0-9a-fA-F]{32,64})\s*$/im);
  if (publicIdMatch) {
    return publicIdMatch[1].toLowerCase();
  }

  const masterVkMatch = raw.match(/^\s*(?:#\s*)?MasterVK\s+Ed25519\s*:\s*(?:0x)?([0-9a-fA-F]{64})\s*$/im);
  if (masterVkMatch) {
    return masterVkMatch[1].toLowerCase();
  }

  const cleaned = raw.trim().replace(/^0x/i, '');
  if (/^[0-9a-fA-F]{32,64}$/.test(cleaned)) {
    return cleaned.toLowerCase();
  }
  return null;
}
