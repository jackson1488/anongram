import { NativeCryptoBridge } from '../../../../core/crypto/NativeCryptoBridge';
import { base64ToBytes, bytesToBase64 } from '../../../../core/crypto/identity';

const KEY_LEN = 32;
const IV_LEN = 12;

export interface GroupWrap {
  recipientId: string;
  wrappedCekB64: string;
}

export interface GroupSealed {
  ciphertextB64: string;
  wraps: GroupWrap[];
}

function asBuffer(bytes: Uint8Array): Uint8Array<ArrayBuffer> {
  const copy = new Uint8Array(bytes.byteLength);
  copy.set(bytes);
  return copy;
}

async function sha256(bytes: Uint8Array): Promise<Uint8Array> {
  return new Uint8Array(await crypto.subtle.digest('SHA-256', asBuffer(bytes)));
}

async function aesGcm(
  mode: 'encrypt' | 'decrypt',
  keyBytes: Uint8Array,
  iv: Uint8Array,
  aad: Uint8Array,
  data: Uint8Array,
): Promise<Uint8Array> {
  const key = await crypto.subtle.importKey('raw', asBuffer(keyBytes), 'AES-GCM', false, [mode]);
  const buf =
    mode === 'encrypt'
      ? await crypto.subtle.encrypt(
          { name: 'AES-GCM', iv: asBuffer(iv), additionalData: asBuffer(aad), tagLength: 128 },
          key,
          asBuffer(data),
        )
      : await crypto.subtle.decrypt(
          { name: 'AES-GCM', iv: asBuffer(iv), additionalData: asBuffer(aad), tagLength: 128 },
          key,
          asBuffer(data),
        );
  return new Uint8Array(buf);
}

async function deriveWrapKek(
  shared: Uint8Array,
  hybridCt: Uint8Array,
  recipientPk: Uint8Array,
  targetId: string,
): Promise<Uint8Array> {
  const prefix = new TextEncoder().encode('anongram/md-wrap/v2-pqc|');
  const id = new TextEncoder().encode(targetId);
  const packed = new Uint8Array(prefix.length + shared.length + hybridCt.length + recipientPk.length + id.length);
  let off = 0;
  packed.set(prefix, off);
  off += prefix.length;
  packed.set(shared, off);
  off += shared.length;
  packed.set(hybridCt, off);
  off += hybridCt.length;
  packed.set(recipientPk, off);
  off += recipientPk.length;
  packed.set(id, off);
  return sha256(packed);
}

export async function sealGroupForMembers(
  plaintext: Uint8Array,
  aad: Uint8Array,
  targets: Array<{ recipientId: string; hybridPk: Uint8Array }>,
): Promise<GroupSealed | null> {
  if (targets.length === 0) return null;
  const cek = crypto.getRandomValues(new Uint8Array(KEY_LEN));
  const payloadIv = crypto.getRandomValues(new Uint8Array(IV_LEN));
  const payloadCt = await aesGcm('encrypt', cek, payloadIv, aad, plaintext);
  const payloadBlob = new Uint8Array(IV_LEN + payloadCt.length);
  payloadBlob.set(payloadIv, 0);
  payloadBlob.set(payloadCt, IV_LEN);

  const wraps: GroupWrap[] = [];
  for (const target of targets) {
    if (target.hybridPk.length !== 1600) return null;
    const recipientId = target.recipientId.trim().toLowerCase();
    const enc = NativeCryptoBridge.hybridKemEncapsulate(target.hybridPk);
    if (enc.length <= KEY_LEN * 2) return null;
    const shared = enc.subarray(0, KEY_LEN);
    const hybridCt = enc.subarray(KEY_LEN);
    const kek = await deriveWrapKek(shared, hybridCt, target.hybridPk, recipientId);
    const wrapIv = crypto.getRandomValues(new Uint8Array(IV_LEN));
    const wrapAad = new TextEncoder().encode(`wrap-v2|${recipientId}`);
    const wrappedCt = await aesGcm('encrypt', kek, wrapIv, wrapAad, cek);
    const blob = new Uint8Array(2 + 4 + hybridCt.length + IV_LEN + wrappedCt.length);
    blob[0] = 0x56;
    blob[1] = 0x32;
    blob[2] = (hybridCt.length >>> 24) & 0xff;
    blob[3] = (hybridCt.length >>> 16) & 0xff;
    blob[4] = (hybridCt.length >>> 8) & 0xff;
    blob[5] = hybridCt.length & 0xff;
    blob.set(hybridCt, 6);
    blob.set(wrapIv, 6 + hybridCt.length);
    blob.set(wrappedCt, 6 + hybridCt.length + IV_LEN);
    wraps.push({ recipientId, wrappedCekB64: bytesToBase64(blob) });
  }
  cek.fill(0);
  return { ciphertextB64: bytesToBase64(payloadBlob), wraps };
}

export async function openGroupEnvelope(
  recipientId: string,
  hybridSk: Uint8Array,
  hybridPk: Uint8Array,
  wrappedCekB64: string,
  ciphertextB64: string,
  aad: Uint8Array,
): Promise<Uint8Array | null> {
  try {
    const wrapped = base64ToBytes(wrappedCekB64);
    const payload = base64ToBytes(ciphertextB64);
    if (wrapped.length < 2 + 4 + KEY_LEN + IV_LEN + 16 || payload.length <= IV_LEN + 16) return null;
    if (wrapped[0] !== 0x56 || wrapped[1] !== 0x32) return null;
    const ctLen = (wrapped[2] << 24) | (wrapped[3] << 16) | (wrapped[4] << 8) | wrapped[5];
    if (ctLen <= KEY_LEN || wrapped.length < 6 + ctLen + IV_LEN + 16) return null;
    const hybridCt = wrapped.subarray(6, 6 + ctLen);
    const wrapIv = wrapped.subarray(6 + ctLen, 6 + ctLen + IV_LEN);
    const wrappedCt = wrapped.subarray(6 + ctLen + IV_LEN);
    const shared = NativeCryptoBridge.hybridKemDecapsulate(hybridSk, hybridCt);
    const kek = await deriveWrapKek(shared, hybridCt, hybridPk, recipientId.trim().toLowerCase());
    const wrapAad = new TextEncoder().encode(`wrap-v2|${recipientId.trim().toLowerCase()}`);
    const cek = await aesGcm('decrypt', kek, wrapIv, wrapAad, wrappedCt);
    const payloadIv = payload.subarray(0, IV_LEN);
    const payloadCt = payload.subarray(IV_LEN);
    return aesGcm('decrypt', cek, payloadIv, aad, payloadCt);
  } catch {
    return null;
  }
}
