import { xchacha20poly1305 } from '@noble/ciphers/chacha.js';
import { ed25519, x25519 } from '@noble/curves/ed25519.js';
import { hkdf } from '@noble/hashes/hkdf.js';
import { pbkdf2Async } from '@noble/hashes/pbkdf2.js';
import { sha256, sha512 } from '@noble/hashes/sha2.js';
import { bytesToHex, concatBytes, hexToBytes, utf8ToBytes } from '@noble/hashes/utils.js';
import { ml_dsa87 } from '@noble/post-quantum/ml-dsa.js';
import { ml_kem1024 } from '@noble/post-quantum/ml-kem.js';

export const AVATAR_GRADIENTS: Array<[string, string]> = [
  ['#8B5CF6', '#3B82F6'],
  ['#EC4899', '#8B5CF6'],
  ['#10B981', '#06B6D4'],
  ['#F59E0B', '#EF4444'],
  ['#6366F1', '#A855F7'],
];

const MASTER_HKDF_SALT = utf8ToBytes('anongram/master/v1');
const SIG_DOMAIN = utf8ToBytes('anongram/sig/v1');
const PASSPORT_MAGIC = utf8ToBytes('AGPB');
const PASSPORT_FORMAT = 1;
const PASSPORT_SIGN_PREFIX = utf8ToBytes('anongram/passport/v1');
const PASSPORT_PROFILE_AAD_PREFIX = utf8ToBytes('anongram/passport/profile/v1');
const AGDT_MAGIC = utf8ToBytes('AGDT');
const AGDT_FORMAT = 1;
const HYBRID_KEM_INFO_PREFIX = utf8ToBytes('anongram/hybrid-kem/v1');
const DEVICE_TRANSFER_AAD_PREFIX = utf8ToBytes('anongram/device-transfer/v1');

export interface LinkKemKeypair {
  publicKeyBase64: string;
  x25519Sk: Uint8Array;
  x25519Pk: Uint8Array;
  mlkemSk: Uint8Array;
  mlkemPk: Uint8Array;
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

interface DerivedMasterKeys {
  normalizedWords: string[];
  edSeed: Uint8Array;
  edPk: Uint8Array;
  mlPk: Uint8Array;
  mlSk: Uint8Array;
  profileKey: Uint8Array;
  vkEncoded: Uint8Array;
  publicId: string;
  masterDeviceIdBytes: Uint8Array;
  masterDeviceIdHex: string;
}

function u32be(value: number): Uint8Array {
  const out = new Uint8Array(4);
  new DataView(out.buffer).setUint32(0, value >>> 0, false);
  return out;
}

function u64be(value: bigint): Uint8Array {
  const out = new Uint8Array(8);
  new DataView(out.buffer).setBigUint64(0, value, false);
  return out;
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

/**
 * Derives MasterSeed and post-quantum hybrid keys matching Rust `MasterSeed::from_phrase_24`
 * (`frontend/core/crates/identity/src/seed.rs`).
 */
async function deriveMasterKeys(
  seedPhrase: string[],
  passphrase = '',
): Promise<DerivedMasterKeys> {
  const normalizedWords = seedPhrase.map((w) => w.trim().toLowerCase()).filter(Boolean);
  const phraseNorm = normalizedWords.join(' ').normalize('NFKD');
  const salt = utf8ToBytes('mnemonic' + passphrase.normalize('NFKD'));
  const masterSeed = await pbkdf2Async(sha512, utf8ToBytes(phraseNorm), salt, {
    c: 2048,
    dkLen: 64,
  });

  const derive = (label: string): Uint8Array =>
    hkdf(sha512, masterSeed, MASTER_HKDF_SALT, utf8ToBytes(label), 32);

  const edSeed = derive('identity/ed25519');
  const mlSeed = derive('identity/ml-dsa-87');
  const profileKey = derive('identity/profile-key');

  const edPk = ed25519.getPublicKey(edSeed);
  const mlKp = ml_dsa87.keygen(mlSeed);

  const vkEncoded = concatBytes(edPk, u32be(mlKp.publicKey.length), mlKp.publicKey);
  const publicIdDigest = sha256(vkEncoded);
  const publicId = bytesToHex(publicIdDigest);
  const masterDeviceIdBytes = publicIdDigest.slice(0, 16);
  const masterDeviceIdHex = bytesToHex(masterDeviceIdBytes);

  return {
    normalizedWords,
    edSeed,
    edPk,
    mlPk: mlKp.publicKey,
    mlSk: mlKp.secretKey,
    profileKey,
    vkEncoded,
    publicId,
    masterDeviceIdBytes,
    masterDeviceIdHex,
  };
}

function hybridSign(
  edSeed: Uint8Array,
  mlSk: Uint8Array,
  message: Uint8Array,
): { ed25519: Uint8Array; mldsa: Uint8Array } {
  const framed = concatBytes(SIG_DOMAIN, message);
  return {
    ed25519: ed25519.sign(framed, edSeed),
    mldsa: ml_dsa87.sign(framed, mlSk),
  };
}

/** Derives a full post-quantum hybrid identity from a BIP-39 seed phrase. */
export async function deriveIdentity(
  seedPhrase: string[],
  displayName: string,
  username = '',
  avatarIndex = 0,
): Promise<UserIdentity> {
  const keys = await deriveMasterKeys(seedPhrase);
  const masterVkHex = bytesToHex(keys.edPk);
  const pqMasterVkHex = bytesToHex(sha256(keys.mlPk));
  const mldsaVkBase64 = bytesToBase64(keys.mlPk);
  const fingerprint = keys.publicId
    .slice(0, 32)
    .toUpperCase()
    .match(/.{1,4}/g)!
    .join(' ');
  const cleanName = displayName.trim() || 'GhostWalker';
  const cleanUser = username.trim().replace(/^@+/, '');

  return {
    publicId: keys.publicId,
    fingerprint,
    ed25519PublicKey: masterVkHex,
    masterVkHex,
    pqMasterVkHex,
    mldsaVkBase64,
    masterDeviceIdHex: keys.masterDeviceIdHex,
    displayName: cleanName,
    username: cleanUser ? `@${cleanUser}` : `@${keys.publicId.slice(0, 8)}`,
    avatarIndex: avatarIndex % AVATAR_GRADIENTS.length,
    seedPhrase: keys.normalizedWords,
    createdAt: Date.now(),
  };
}

/**
 * Signs an `ANONGRAM_AUTH_V1` challenge with the master hybrid key (Ed25519 + ML-DSA-87),
 * framed with `anongram/sig/v1`.
 */
export async function signHybridAuth(
  seedPhrase: string[],
  action: string,
  publicId: string,
  nonce: string,
  extra: string,
): Promise<{ ed25519Hex: string; mldsaBase64: string }> {
  const keys = await deriveMasterKeys(seedPhrase);
  const message = utf8ToBytes(`ANONGRAM_AUTH_V1|${action}|${publicId}|${nonce}|${extra}`);
  const sig = hybridSign(keys.edSeed, keys.mlSk, message);
  return {
    ed25519Hex: bytesToHex(sig.ed25519),
    mldsaBase64: bytesToBase64(sig.mldsa),
  };
}

/**
 * Signs an `ANONGRAM_AUTH_V1` challenge with a per-device Ed25519 seed (hex),
 * framed with `anongram/sig/v1`.
 */
export function signDeviceAuthHex(
  seedHex: string,
  action: string,
  publicId: string,
  nonce: string,
  extra: string,
): string {
  const seed = hexToBytes(seedHex.trim().replace(/^0x/i, ''));
  const message = utf8ToBytes(`ANONGRAM_AUTH_V1|${action}|${publicId}|${nonce}|${extra}`);
  const framed = concatBytes(SIG_DOMAIN, message);
  return bytesToHex(ed25519.sign(framed, seed));
}

/**
 * Builds and signs an AGPB v1 binary Passport Blob matching `frontend/core/crates/identity/src/passport.rs`.
 */
export async function buildSignedPassportBase64(
  seedPhrase: string[],
  version: number,
  displayName: string,
  handle?: string | null,
): Promise<string> {
  const keys = await deriveMasterKeys(seedPhrase);
  const versionU64 = BigInt(version);
  const createdAt = BigInt(Math.floor(Date.now() / 1000));

  const xPriv = crypto.getRandomValues(new Uint8Array(32));
  const xPub = x25519.getPublicKey(xPriv);
  const mlKemPk = ml_kem1024.keygen().publicKey;

  const aad = concatBytes(PASSPORT_PROFILE_AAD_PREFIX, keys.vkEncoded, u64be(versionU64));
  const profilePlain = utf8ToBytes(
    JSON.stringify({
      displayName,
      handle: handle || null,
    }),
  );
  const nonce24 = crypto.getRandomValues(new Uint8Array(24));
  const sealed = xchacha20poly1305(keys.profileKey, nonce24, aad).encrypt(profilePlain);
  const encryptedProfile = concatBytes(nonce24, sealed);

  const bodyBytes = concatBytes(
    u64be(versionU64),
    u64be(createdAt),
    keys.vkEncoded,
    new Uint8Array([1]), // devices.length = 1
    keys.masterDeviceIdBytes,
    keys.vkEncoded,
    u64be(createdAt),
    new Uint8Array([0]), // revoked = false
    xPub,
    u32be(mlKemPk.length),
    mlKemPk,
    u32be(encryptedProfile.length),
    encryptedProfile,
  );

  const sig = hybridSign(
    keys.edSeed,
    keys.mlSk,
    concatBytes(PASSPORT_SIGN_PREFIX, bodyBytes),
  );

  const blob = concatBytes(
    PASSPORT_MAGIC,
    new Uint8Array([PASSPORT_FORMAT]),
    u32be(bodyBytes.length),
    bodyBytes,
    sig.ed25519,
    u32be(sig.mldsa.length),
    sig.mldsa,
  );

  return bytesToBase64(blob);
}

/**
 * Derives the lite recovery token:
 * `PBKDF2-HMAC-SHA256(password, "anongram/lite-recovery/v1|" + publicId.trim().toLowerCase(), 60_000, 32)` -> hex.
 */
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

/** Generates a random Ed25519 per-device keypair and deterministic 16-byte deviceId. */
export function generateDeviceKeypair(): {
  deviceIdHex: string;
  devicePkHex: string;
  deviceSeedHex: string;
} {
  const seed = crypto.getRandomValues(new Uint8Array(32));
  const pk = ed25519.getPublicKey(seed);
  const devicePkHex = bytesToHex(pk);
  const deviceIdHex = bytesToHex(sha256(utf8ToBytes(`device|${devicePkHex}`)).slice(0, 16));
  const deviceSeedHex = bytesToHex(seed);
  return { deviceIdHex, devicePkHex, deviceSeedHex };
}

/** Generates an ephemeral hybrid PQ KEM keypair (X25519 + ML-KEM-1024) for Device-Link. */
export function generateLinkKemKeypair(): LinkKemKeypair {
  const x25519Sk = x25519.utils.randomSecretKey();
  const x25519Pk = x25519.getPublicKey(x25519Sk);
  const mlKp = ml_kem1024.keygen();
  const combinedPk = concatBytes(x25519Pk, mlKp.publicKey);
  const fingerprintHex = bytesToHex(sha256(combinedPk)).slice(0, 16);
  const publicKeyBase64 = bytesToBase64(combinedPk);
  return {
    publicKeyBase64,
    x25519Sk,
    x25519Pk,
    mlkemSk: mlKp.secretKey,
    mlkemPk: mlKp.publicKey,
    fingerprintHex,
  };
}

/**
 * Opens an `AGDT` v1 hybrid PQ transfer archive:
 * `AGDT(4) || format(u8=1) || x25519_eph(32) || mlkem_ct_len(u32 BE) || mlkem_ct || sealed_len(u32 BE) || sealed_payload`.
 */
export function openTransferArchiveAgdt(kem: LinkKemKeypair, blob: Uint8Array): Uint8Array {
  if (blob.length < 41) {
    throw new Error('agdt_truncated_header');
  }
  for (let i = 0; i < AGDT_MAGIC.length; i++) {
    if (blob[i] !== AGDT_MAGIC[i]) {
      throw new Error('agdt_invalid_magic');
    }
  }
  if (blob[4] !== AGDT_FORMAT) {
    throw new Error(`agdt_unsupported_format:${blob[4]}`);
  }

  const view = new DataView(blob.buffer, blob.byteOffset, blob.byteLength);
  const x25519Eph = blob.subarray(5, 37);
  const mlkemCtLen = view.getUint32(37, false);
  const mlkemCtEnd = 41 + mlkemCtLen;
  if (mlkemCtEnd + 4 > blob.length) {
    throw new Error('agdt_truncated_mlkem_ct');
  }
  const mlkemCt = blob.subarray(41, mlkemCtEnd);

  const sealedLen = view.getUint32(mlkemCtEnd, false);
  const sealedStart = mlkemCtEnd + 4;
  const sealedEnd = sealedStart + sealedLen;
  if (sealedLen < 24 || sealedEnd > blob.length) {
    throw new Error('agdt_invalid_sealed_payload');
  }
  const sealedPayload = blob.subarray(sealedStart, sealedEnd);

  const ssX = x25519.getSharedSecret(kem.x25519Sk, x25519Eph);
  const ssM = ml_kem1024.decapsulate(mlkemCt, kem.mlkemSk);
  const info = concatBytes(
    HYBRID_KEM_INFO_PREFIX,
    x25519Eph,
    kem.x25519Pk,
    sha256(kem.mlkemPk),
    sha256(mlkemCt),
  );
  const ss = hkdf(sha256, concatBytes(ssX, ssM), undefined, info, 32);
  const aad = concatBytes(DEVICE_TRANSFER_AAD_PREFIX, x25519Eph, kem.x25519Pk);
  const nonce = sealedPayload.subarray(0, 24);
  const ct = sealedPayload.subarray(24);
  return xchacha20poly1305(ss, nonce, aad).decrypt(ct);
}

/**
 * Seals `plainBytes` into an `AGDT` v1 hybrid PQ transfer archive
 * (X25519 + ML-KEM-1024 + HKDF-SHA256 + XChaCha20-Poly1305):
 * `AGDT(4) || format(u8=1) || ephXPk(32) || mlkemCtLen(u32 BE) || mlkemCt || sealedLen(u32 BE) || sealed`.
 */
export function sealTransferArchiveAgdt(recipientPkB64: string, plainBytes: Uint8Array): Uint8Array {
  const recipientPk = base64ToBytes(recipientPkB64);
  if (recipientPk.length !== 32 + 1568) {
    throw new Error('agdt_invalid_recipient_pk');
  }
  const recipientX25519 = recipientPk.subarray(0, 32);
  const recipientMlkem = recipientPk.subarray(32, 1600);

  const ephXSk = x25519.utils.randomSecretKey();
  const ephXPk = x25519.getPublicKey(ephXSk);
  const ssX = x25519.getSharedSecret(ephXSk, recipientX25519);

  const { cipherText: mlkemCt, sharedSecret: ssM } = ml_kem1024.encapsulate(recipientMlkem);
  const info = concatBytes(
    HYBRID_KEM_INFO_PREFIX,
    ephXPk,
    recipientX25519,
    sha256(recipientMlkem),
    sha256(mlkemCt),
  );
  const ss = hkdf(sha256, concatBytes(ssX, ssM), undefined, info, 32);

  const nonce24 = crypto.getRandomValues(new Uint8Array(24));
  const aad = concatBytes(DEVICE_TRANSFER_AAD_PREFIX, ephXPk, recipientX25519);
  const ct = xchacha20poly1305(ss, nonce24, aad).encrypt(plainBytes);
  const sealed = concatBytes(nonce24, ct);

  return concatBytes(
    AGDT_MAGIC,
    new Uint8Array([AGDT_FORMAT]),
    ephXPk,
    u32be(mlkemCt.length),
    mlkemCt,
    u32be(sealed.length),
    sealed,
  );
}

/** Formats `.anongram-key.txt` export text matching `KeyExportManager.kt`. */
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

/** Parses `Public ID` (32-64 hex) or `MasterVK Ed25519` (64 hex) from raw text or `.anongram-key.txt`. */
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
