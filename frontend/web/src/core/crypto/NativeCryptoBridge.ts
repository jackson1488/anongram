/**
 * Web counterpart of Android `core/crypto/NativeCryptoBridge.kt`.
 * Loads the same Rust core (`frontend/core`) compiled to WASM.
 */

export interface DerivedIdentityCore {
  publicId: string;
  ed25519VkHex: string;
  mldsaVkBase64: string;
  pqMasterVkHex: string;
  masterDeviceIdHex: string;
}

export interface ChallengeSignatureCore {
  ed25519Hex: string;
  mldsaBase64: string;
}

export interface LinkKemKeypairCore {
  publicKeyBase64: string;
  secretKeyBase64: string;
  fingerprintHex: string;
}

export interface DeviceKeypairCore {
  deviceIdHex: string;
  devicePkHex: string;
  deviceSeedHex: string;
}

interface WasmCore {
  default: (input?: unknown) => Promise<unknown>;
  version: () => string;
  generate_seed_24: () => string;
  validate_seed_24: (phrase: string) => boolean;
  derive_identity_24_json: (phrase: string, passphrase: string) => string;
  derive_master_ed25519_seed_hex: (phrase: string, passphrase: string) => string;
  sign_challenge_json: (phrase: string, passphrase: string, message: Uint8Array) => string;
  sign_with_device_seed_hex: (seedHex: string, message: Uint8Array) => string;
  sign_ed25519_hex: (seedHex: string, message: Uint8Array) => string;
  verify_ed25519_hex: (pkHex: string, message: Uint8Array, sigHex: string) => boolean;
  build_signed_passport: (
    phrase: string,
    passphrase: string,
    version: bigint,
    devicesJson: string,
    profilePlain: Uint8Array,
  ) => Uint8Array;
  generate_stored_kem: () => Uint8Array;
  generate_device_keypair_json: () => string;
  generate_link_kem_keypair_json: () => string;
  seal_transfer_archive: (pkB64: string, plain: Uint8Array) => Uint8Array;
  open_transfer_archive: (skB64: string, sealed: Uint8Array) => Uint8Array;
  verified_prekey: (expectedId: string, json: Uint8Array) => Uint8Array;
  verified_devices: (publicId: string, blob: Uint8Array) => string;
  verified_group: (sender: string, group: string, level: string, raw: Uint8Array) => Uint8Array;
  hybrid_kem_encapsulate: (hybridPk: Uint8Array) => Uint8Array;
  hybrid_kem_decapsulate: (hybridSk: Uint8Array, hybridCt: Uint8Array) => Uint8Array;
  ratchet: (
    sending: boolean,
    state: Uint8Array,
    bootstrap: Uint8Array,
    identity: Uint8Array,
    aad: Uint8Array,
    input: Uint8Array,
  ) => Uint8Array;
  aead_seal: (key: Uint8Array, aad: Uint8Array, plain: Uint8Array) => Uint8Array;
  aead_open: (key: Uint8Array, aad: Uint8Array, cipher: Uint8Array) => Uint8Array;
}

let wasm: WasmCore | null = null;
let initPromise: Promise<void> | null = null;

function core(): WasmCore {
  if (!wasm) {
    throw new Error('native_core_not_ready');
  }
  return wasm;
}

function parseJson<T>(raw: string): T {
  return JSON.parse(raw) as T;
}

export function isNativeCoreReady(): boolean {
  return wasm !== null;
}

export function nativeCoreVersion(): string {
  return wasm?.version() ?? 'unavailable';
}

export async function initNativeCore(): Promise<void> {
  if (wasm) return;
  if (initPromise) return initPromise;
  initPromise = (async () => {
    const base =
      (import.meta as ImportMeta & { env?: { BASE_URL?: string } }).env?.BASE_URL || '/anongram/';
    const jsUrl = `${base}core/anongram_wasm.js`;
    const mod = (await import(/* @vite-ignore */ jsUrl)) as WasmCore;
    await mod.default();
    wasm = mod;
  })();
  try {
    await initPromise;
  } catch (err) {
    initPromise = null;
    throw err;
  }
}

export const NativeCryptoBridge = {
  get isEngineReady(): boolean {
    return isNativeCoreReady();
  },

  get engineVersion(): string {
    return nativeCoreVersion();
  },

  generateSeed24(): string {
    return core().generate_seed_24();
  },

  validateSeed24(phrase: string): boolean {
    return core().validate_seed_24(phrase);
  },

  deriveIdentity24(phrase: string, passphrase = ''): DerivedIdentityCore {
    return parseJson<DerivedIdentityCore>(core().derive_identity_24_json(phrase, passphrase));
  },

  deriveMasterEd25519SeedHex(phrase: string, passphrase = ''): string {
    return core().derive_master_ed25519_seed_hex(phrase, passphrase);
  },

  signChallenge(phrase: string, message: Uint8Array, passphrase = ''): ChallengeSignatureCore {
    return parseJson<ChallengeSignatureCore>(core().sign_challenge_json(phrase, passphrase, message));
  },

  signWithDeviceSeedHex(deviceSeedHex: string, message: Uint8Array): string {
    return core().sign_with_device_seed_hex(deviceSeedHex, message);
  },

  signEd25519Hex(seedHex: string, message: Uint8Array): string {
    return core().sign_ed25519_hex(seedHex, message);
  },

  verifyEd25519Hex(publicKeyHex: string, message: Uint8Array, signatureHex: string): boolean {
    return core().verify_ed25519_hex(publicKeyHex, message, signatureHex);
  },

  buildSignedPassport(
    phrase: string,
    version: number,
    devicesJson: string,
    profilePlain: Uint8Array,
    passphrase = '',
  ): Uint8Array {
    return core().build_signed_passport(phrase, passphrase, BigInt(version), devicesJson, profilePlain);
  },

  generateStoredKem(): Uint8Array {
    return core().generate_stored_kem();
  },

  generateDeviceKeypair(): DeviceKeypairCore {
    return parseJson<DeviceKeypairCore>(core().generate_device_keypair_json());
  },

  generateLinkKemKeypair(): LinkKemKeypairCore {
    return parseJson<LinkKemKeypairCore>(core().generate_link_kem_keypair_json());
  },

  sealTransferArchive(ephemeralPkB64: string, plainArchive: Uint8Array): Uint8Array {
    return core().seal_transfer_archive(ephemeralPkB64, plainArchive);
  },

  openTransferArchive(secretKeyB64: string, sealedArchive: Uint8Array): Uint8Array {
    return core().open_transfer_archive(secretKeyB64, sealedArchive);
  },

  verifiedPrekey(expectedId: string, json: Uint8Array): Uint8Array {
    return core().verified_prekey(expectedId, json);
  },

  verifiedDevices(publicId: string, blob: Uint8Array): string {
    return core().verified_devices(publicId, blob);
  },

  verifiedGroup(sender: string, group: string, level: string, raw: Uint8Array): Uint8Array {
    return core().verified_group(sender, group, level, raw);
  },

  hybridKemEncapsulate(hybridPk: Uint8Array): Uint8Array {
    return core().hybrid_kem_encapsulate(hybridPk);
  },

  hybridKemDecapsulate(hybridSk: Uint8Array, hybridCt: Uint8Array): Uint8Array {
    return core().hybrid_kem_decapsulate(hybridSk, hybridCt);
  },

  ratchet(
    sending: boolean,
    state: Uint8Array,
    kem: Uint8Array,
    identity: Uint8Array,
    aad: Uint8Array,
    input: Uint8Array,
  ): Uint8Array {
    return core().ratchet(sending, state, kem, identity, aad, input);
  },

  aeadSeal(key: Uint8Array, aad: Uint8Array, plain: Uint8Array): Uint8Array {
    return core().aead_seal(key, aad, plain);
  },

  aeadOpen(key: Uint8Array, aad: Uint8Array, cipher: Uint8Array): Uint8Array {
    return core().aead_open(key, aad, cipher);
  },
};
