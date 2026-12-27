import { NativeCryptoBridge } from '../../core/crypto/NativeCryptoBridge';
import { kvStore } from '../../core/storage/kvStore';
import type { AnonIdentity } from '../auth/authStore';

const KEY_SESSIONS = 'dr.sessions.v1';
const KEY_INBOX = 'dr.inbox.v1';

export interface DeviceWrap {
  targetDeviceId: string;
  wrappedCekB64: string;
}

export interface SealedEnvelope {
  ciphertextB64: string;
  wraps: DeviceWrap[];
}

interface SessionCreds {
  publicId: string;
  deviceId: string;
}

function hex(bytes: Uint8Array): string {
  return Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
}

function fromHex(value: string): Uint8Array {
  const clean = value.trim().toLowerCase();
  const out = new Uint8Array(clean.length / 2);
  for (let i = 0; i < out.length; i += 1) {
    out[i] = Number.parseInt(clean.slice(i * 2, i * 2 + 2), 16);
  }
  return out;
}

function b64(bytes: Uint8Array): string {
  let bin = '';
  for (let i = 0; i < bytes.length; i += 1) bin += String.fromCharCode(bytes[i]);
  return btoa(bin);
}

function fromB64(value: string): Uint8Array {
  const bin = atob(value);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i += 1) out[i] = bin.charCodeAt(i);
  return out;
}

function asBufferSource(bytes: Uint8Array): Uint8Array<ArrayBuffer> {
  const copy = new Uint8Array(bytes.byteLength);
  copy.set(bytes);
  return copy;
}

async function sha256(bytes: Uint8Array): Promise<Uint8Array> {
  const digest = await crypto.subtle.digest('SHA-256', asBufferSource(bytes));
  return new Uint8Array(digest);
}

async function aesGcm(
  mode: 'encrypt' | 'decrypt',
  keyBytes: Uint8Array,
  iv: Uint8Array,
  aad: Uint8Array,
  data: Uint8Array,
): Promise<Uint8Array> {
  const key = await crypto.subtle.importKey('raw', asBufferSource(keyBytes), 'AES-GCM', false, [mode]);
  const buf =
    mode === 'encrypt'
      ? await crypto.subtle.encrypt(
          { name: 'AES-GCM', iv: asBufferSource(iv), additionalData: asBufferSource(aad), tagLength: 128 },
          key,
          asBufferSource(data),
        )
      : await crypto.subtle.decrypt(
          { name: 'AES-GCM', iv: asBufferSource(iv), additionalData: asBufferSource(aad), tagLength: 128 },
          key,
          asBufferSource(data),
        );
  return new Uint8Array(buf);
}

function binding(from: string, source: string, to: string, target: string, digest: Uint8Array): Uint8Array {
  const prefix = new TextEncoder().encode(`anongram/device-wrap/v1|${from}|${source}|${to}|${target}|`);
  const out = new Uint8Array(prefix.length + digest.length);
  out.set(prefix, 0);
  out.set(digest, prefix.length);
  return out;
}

function sessionKey(me: SessionCreds, peer: string, device: string, vk: Uint8Array): string {
  return `${me.publicId}|${me.deviceId}|${peer}|${device}|${hex(vk)}`;
}

function readSessions(): Record<string, string> {
  return kvStore.getJson<Record<string, string>>(KEY_SESSIONS, {});
}

function writeSessions(map: Record<string, string>): void {
  kvStore.setJson(KEY_SESSIONS, map);
}

function readInbox(): Record<string, string> {
  return kvStore.getJson<Record<string, string>>(KEY_INBOX, {});
}

function writeInbox(map: Record<string, string>): void {
  kvStore.setJson(KEY_INBOX, map);
}

function sessionSlot(pair: string, sid: string): string {
  return `${pair}|${sid}`;
}

function readState(pair: string, sid?: string): Uint8Array {
  const sessions = readSessions();
  if (sid) {
    const raw = sessions[sessionSlot(pair, sid)];
    return raw ? fromB64(raw) : new Uint8Array();
  }
  const prefix = `${pair}|`;
  const keys = Object.keys(sessions)
    .filter((k) => k.startsWith(prefix))
    .sort();
  if (keys.length === 0) return new Uint8Array();
  return fromB64(sessions[keys[0]]);
}

function step(
  pair: string,
  sending: boolean,
  state: Uint8Array,
  kem: Uint8Array,
  identity: Uint8Array,
  aad: Uint8Array,
  input: Uint8Array,
): Uint8Array | null {
  try {
    const result = NativeCryptoBridge.ratchet(sending, state, kem, identity, aad, input);
    if (result.length < 36) return null;
    const size = new DataView(result.buffer, result.byteOffset, result.byteLength).getUint32(0, false);
    if (size < 32 || size > 20000 || size + 4 >= result.length) return null;
    const snapshot = result.subarray(4, 4 + size);
    const sid = hex(snapshot.subarray(0, 32));
    const sessions = readSessions();
    sessions[sessionSlot(pair, sid)] = b64(snapshot);
    writeSessions(sessions);
    return result.subarray(4 + size);
  } catch {
    return null;
  }
}

export function resolveSessionCreds(identity: AnonIdentity): SessionCreds | null {
  const publicId = identity.publicId.trim().toLowerCase();
  let deviceId = (identity.deviceIdHex || identity.masterDeviceIdHex || '').trim().toLowerCase();
  if (!/^[0-9a-f]{32}$/.test(deviceId) && Array.isArray(identity.seedPhrase) && identity.seedPhrase.length === 24) {
    try {
      deviceId = NativeCryptoBridge.deriveIdentity24(identity.seedPhrase.join(' ')).masterDeviceIdHex.trim().toLowerCase();
    } catch {
      deviceId = '';
    }
  }
  if (!/^[0-9a-f]{64}$/.test(publicId) || !/^[0-9a-f]{32}$/.test(deviceId)) return null;
  return { publicId, deviceId };
}

export async function sealDeviceEnvelope(
  me: SessionCreds,
  seed: Uint8Array,
  peer: string,
  plaintext: Uint8Array,
  aad: Uint8Array,
  targets: Array<{ deviceId: string; vk: Uint8Array }>,
  lookupPrekey: (deviceId: string, vk: Uint8Array) => Promise<Uint8Array | null>,
): Promise<SealedEnvelope | null> {
  if (targets.length === 0) return null;
  const unique = new Set(targets.map((t) => t.deviceId));
  if (unique.size !== targets.length) return null;

  const prekeys = new Map<string, Uint8Array>();
  for (const target of targets) {
    const pair = sessionKey(me, peer, target.deviceId, target.vk);
    const existing = readState(pair);
    if (existing.length === 0) {
      const fresh = await lookupPrekey(target.deviceId, target.vk);
      if (!fresh) return null;
      prekeys.set(target.deviceId, fresh);
    } else {
      prekeys.set(target.deviceId, new Uint8Array());
    }
  }

  const cek = crypto.getRandomValues(new Uint8Array(32));
  const iv = crypto.getRandomValues(new Uint8Array(12));
  try {
    const sealed = await aesGcm('encrypt', cek, iv, aad, plaintext);
    const payload = new Uint8Array(iv.length + sealed.length);
    payload.set(iv, 0);
    payload.set(sealed, iv.length);
    const digest = await sha256(payload);
    const wraps: DeviceWrap[] = [];
    for (const target of targets) {
      const pair = sessionKey(me, peer, target.deviceId, target.vk);
      const state = readState(pair);
      const packet = step(
        pair,
        true,
        state,
        prekeys.get(target.deviceId) ?? new Uint8Array(),
        seed,
        binding(me.publicId, me.deviceId, peer, target.deviceId, digest),
        cek,
      );
      if (!packet) return null;
      wraps.push({ targetDeviceId: target.deviceId, wrappedCekB64: b64(packet) });
    }
    return { ciphertextB64: b64(payload), wraps };
  } finally {
    cek.fill(0);
  }
}

export async function openDeviceEnvelope(
  me: SessionCreds,
  peer: string,
  device: string,
  vk: Uint8Array,
  wrapB64: string,
  ciphertextB64: string,
  aad: Uint8Array,
  localKemSecrets: Uint8Array[],
): Promise<Uint8Array | null> {
  if (wrapB64.length < 100 || wrapB64.length > 2800) return null;
  let packet: Uint8Array;
  let payload: Uint8Array;
  try {
    packet = fromB64(wrapB64);
    payload = fromB64(ciphertextB64);
  } catch {
    return null;
  }
  if (packet.length < 100 || packet.length > 2048) return null;
  if (packet[0] !== 0x44 || packet[1] !== 0x52 || packet[2] !== 0x31) return null;
  if (payload.length < 28) return null;

  const sid = hex(packet.subarray(3, 35));
  const pair = sessionKey(me, peer, device, vk);
  const digest = await sha256(payload);
  const bound = binding(peer, device, me.publicId, me.deviceId, digest);
  const receipt = hex(await sha256(concat(bound, packet)));
  const inbox = readInbox();
  if (inbox[receipt]) {
    return fromB64(inbox[receipt]);
  }

  const state = readState(pair, sid);
  let cek: Uint8Array | null = null;
  if (state.length > 0) {
    cek = step(pair, false, state, new Uint8Array(), vk, bound, packet);
  } else {
    for (const sk of localKemSecrets) {
      cek = step(pair, false, state, sk, vk, bound, packet);
      if (cek) break;
    }
  }
  if (!cek || cek.length !== 32) return null;

  try {
    const body = await aesGcm('decrypt', cek, payload.subarray(0, 12), aad, payload.subarray(12));
    inbox[receipt] = b64(body);
    writeInbox(inbox);
    return body;
  } catch {
    return null;
  } finally {
    cek.fill(0);
  }
}

function concat(a: Uint8Array, b: Uint8Array): Uint8Array {
  const out = new Uint8Array(a.length + b.length);
  out.set(a, 0);
  out.set(b, a.length);
  return out;
}

export { fromHex, hex as toHex };
