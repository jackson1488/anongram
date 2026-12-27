import { NativeCryptoBridge } from '../../core/crypto/NativeCryptoBridge';
import { base64ToBytes, bytesToBase64 } from '../../core/crypto/identity';
import { kvStore } from '../../core/storage/kvStore';
import { relayWsClient, type RelayWsEvent } from '../../core/network/RelayWsClient';
import { AuthRemoteApi } from '../auth/api/AuthRemoteApi';
import { authStore, type AnonIdentity } from '../auth/authStore';
import { chatStore } from '../chats/chatStore';
import { devicePolicy } from '../settings/devices/remote/data/devicePolicy';
import type { ChatMessage, MessageAttachment } from '../chats/models';
import {
  fromHex,
  openDeviceEnvelope,
  resolveSessionCreds,
  sealDeviceEnvelope,
  toHex,
} from './DeviceRatchets';

const SHIELD_LEVEL = 'dr_v1';
const KEY_KEM = 'dr.localKem.v1';
const KEY_KEM_PREV = 'dr.localKem.prev.v1';
const KEY_KEM_CREATED = 'dr.localKem.created.v1';
const KEY_KEM_PREV_UNTIL = 'dr.localKem.prevUntil.v1';
const KEY_PREKEY_PUBLISHED = 'dr.prekeyPublished.v1';
const KEY_SEQ = 'dr.sinceSeq.v1';
const PREKEY_LIFETIME_SECS = 6 * 86400;
const PREVIOUS_KEM_KEEP_SECS = 2 * 86400;
const STORED_KEM_LEN = 1600 + 32 + 3168;
const MAX_INLINE_MEDIA_BYTES = 6 * 1024 * 1024;

interface VerifiedKeys {
  version: number;
  keys: Record<string, string>;
  master: string;
}

interface TargetDevice {
  deviceId: string;
  vk: Uint8Array;
}

const passportCache = new Map<string, { at: number; keys: VerifiedKeys }>();
const prekeyCache = new Map<string, { until: number; bytes: Uint8Array }>();

function utf8(text: string): Uint8Array {
  return new TextEncoder().encode(text);
}

async function sha256Tag(input: string): Promise<string> {
  const digest = await crypto.subtle.digest('SHA-256', utf8(input).slice());
  return toHex(new Uint8Array(digest)).slice(0, 32);
}

function isMaster(identity: AnonIdentity): boolean {
  return Array.isArray(identity.seedPhrase) && identity.seedPhrase.length >= 12;
}

function loadEd25519Seed(identity: AnonIdentity): Uint8Array | null {
  if (isMaster(identity)) {
    const hex = NativeCryptoBridge.deriveMasterEd25519SeedHex(identity.seedPhrase.join(' '));
    return fromHex(hex);
  }
  if (identity.deviceSeedHex && /^[0-9a-f]{64}$/i.test(identity.deviceSeedHex)) {
    return fromHex(identity.deviceSeedHex);
  }
  return null;
}

function nowSecs(): number {
  return Math.floor(Date.now() / 1000);
}

function wireChatId(peerPublicId: string): string {
  const clean = peerPublicId.trim().toLowerCase().replace(/^dm_/, '').replace(/^p2p_/, '');
  return `dm_${clean}`;
}

function localChatId(raw: string): string {
  return raw.trim().toLowerCase().replace(/^dm_/, '').replace(/^p2p_/, '').replace(/^0x/, '');
}

function persistFreshKem(now: number): Uint8Array {
  const generated = NativeCryptoBridge.generateStoredKem();
  if (generated.length !== STORED_KEM_LEN) {
    throw new Error('invalid_stored_kem');
  }
  const previous = kvStore.getString(KEY_KEM, '');
  if (previous) {
    kvStore.setString(KEY_KEM_PREV, previous);
    kvStore.setNumber(KEY_KEM_PREV_UNTIL, now + PREVIOUS_KEM_KEEP_SECS);
  }
  kvStore.setString(KEY_KEM, bytesToBase64(generated));
  kvStore.setNumber(KEY_KEM_CREATED, now);
  kvStore.setString(KEY_PREKEY_PUBLISHED, '');
  return generated;
}

function loadLocalKem(): { current: Uint8Array; previous: Uint8Array | null } {
  const now = nowSecs();
  const created = kvStore.getNumber(KEY_KEM_CREATED, 0);
  const prevUntil = kvStore.getNumber(KEY_KEM_PREV_UNTIL, 0);
  if (prevUntil > 0 && now >= prevUntil) {
    kvStore.setString(KEY_KEM_PREV, '');
    kvStore.setNumber(KEY_KEM_PREV_UNTIL, 0);
  }

  let currentB64 = kvStore.getString(KEY_KEM, '');
  if (!currentB64 || created <= 0 || now >= created + PREKEY_LIFETIME_SECS) {
    persistFreshKem(now);
    currentB64 = kvStore.getString(KEY_KEM, '');
  }
  const current = base64ToBytes(currentB64);
  const prevB64 = kvStore.getString(KEY_KEM_PREV, '');
  return {
    current,
    previous: prevB64 ? base64ToBytes(prevB64) : null,
  };
}

function localKemSecrets(): Uint8Array[] {
  const kem = loadLocalKem();
  const secrets = [kem.current.subarray(1600)];
  if (kem.previous && kem.previous.length > 1600) {
    secrets.push(kem.previous.subarray(1600));
  }
  return secrets;
}

function localKemPublic(): Uint8Array {
  return loadLocalKem().current.subarray(0, 1600);
}

async function verifiedDeviceKeys(publicId: string): Promise<VerifiedKeys | null> {
  const clean = publicId.trim().toLowerCase();
  const cached = passportCache.get(clean);
  if (cached && Date.now() - cached.at < 10_000) return cached.keys;
  try {
    const passport = await AuthRemoteApi.fetchPassport(clean);
    const blob = base64ToBytes(passport.blobBase64);
    const raw = NativeCryptoBridge.verifiedDevices(clean, blob);
    const parsed = JSON.parse(raw) as VerifiedKeys;
    const storedVersion = kvStore.getNumber(`dr.passportVersion.${clean}`, 0);
    if (parsed.version < storedVersion) return null;
    if (parsed.version > storedVersion) {
      kvStore.setNumber(`dr.passportVersion.${clean}`, parsed.version);
    }
    passportCache.set(clean, { at: Date.now(), keys: parsed });
    return parsed;
  } catch {
    return cached?.keys ?? null;
  }
}

async function fetchPeerTargets(peerPublicId: string): Promise<TargetDevice[]> {
  const keys = await verifiedDeviceKeys(peerPublicId);
  if (!keys) return [];
  try {
    const snapshot = await AuthRemoteApi.getAccountDevices(peerPublicId);
    const out: TargetDevice[] = [];
    for (const dev of snapshot.devices) {
      if (dev.revoked) continue;
      const deviceId = (dev.deviceIdHex || '').trim().toLowerCase();
      const pkHex = (keys.keys[deviceId] || dev.devicePkHex || '').trim().toLowerCase();
      if (!/^[0-9a-f]{32}$/.test(deviceId) || !/^[0-9a-f]{64}$/.test(pkHex)) continue;
      out.push({ deviceId, vk: fromHex(pkHex) });
    }
    return out;
  } catch {
    return Object.entries(keys.keys).map(([deviceId, pkHex]) => ({
      deviceId,
      vk: fromHex(pkHex),
    }));
  }
}

async function fetchSiblingTargets(identity: AnonIdentity): Promise<TargetDevice[]> {
  const me = resolveSessionCreds(identity);
  if (!me) return [];
  const keys = await verifiedDeviceKeys(me.publicId);
  if (!keys) return [];
  try {
    const snapshot = await AuthRemoteApi.getAccountDevices(me.publicId);
    return snapshot.devices
      .filter((dev) => !dev.revoked && dev.deviceIdHex.trim().toLowerCase() !== me.deviceId)
      .map((dev) => {
        const deviceId = dev.deviceIdHex.trim().toLowerCase();
        const pkHex = (keys.keys[deviceId] || dev.devicePkHex || '').trim().toLowerCase();
        return { deviceId, vk: fromHex(pkHex) };
      })
      .filter((t) => t.vk.length === 32);
  } catch {
    return [];
  }
}

async function fetchHybridPrekeyBytes(
  publicId: string,
  deviceId: string | null,
  vk: Uint8Array | null,
  masterVkHex: string,
): Promise<Uint8Array | null> {
  const clean = publicId.trim().toLowerCase();
  const now = Math.floor(Date.now() / 1000);
  const cacheId = deviceId ? `${clean}/${deviceId}/${vk ? toHex(vk) : ''}` : clean;
  const cached = prekeyCache.get(cacheId);
  if (cached && now < cached.until) return cached.bytes;

  try {
    if (!deviceId) {
      const json = await AuthRemoteApi.fetchPrekeys(clean);
      const raw = utf8(JSON.stringify(json));
      const verified = NativeCryptoBridge.verifiedPrekey(clean, raw);
      if (verified.length !== 1608) return null;
      const expiry = new DataView(verified.buffer, verified.byteOffset, 8).getBigInt64(0, false);
      const pk = verified.subarray(8);
      prekeyCache.set(cacheId, { until: Math.min(Number(expiry), now + 300), bytes: pk });
      return pk;
    }

    const json = await AuthRemoteApi.fetchLinkedPrekeys(clean, deviceId);
    const expiresAt = typeof json.expiresAt === 'number' ? json.expiresAt : Number(json.expiresAt);
    const pkB64 = typeof json.pk === 'string' ? json.pk : '';
    const proof = typeof json.proof === 'string' ? json.proof : '';
    if (!Number.isFinite(expiresAt) || expiresAt <= now || expiresAt > now + 604800) return null;
    const transcript = utf8(`ANONGRAM_LINKED_KEM_V1|${clean}|${deviceId}|${expiresAt}|${pkB64}`);
    const pkHex = vk ? toHex(vk) : '';
    if (!pkHex || !NativeCryptoBridge.verifyEd25519Hex(pkHex, transcript, proof)) return null;
    const bytes = base64ToBytes(pkB64);
    if (bytes.length !== 1600) return null;
    prekeyCache.set(cacheId, { until: Math.min(expiresAt, now + 300), bytes });
    return bytes;
  } catch {
    void masterVkHex;
    return null;
  }
}

export async function publishCurrentPrekey(): Promise<void> {
  const identity = authStore.identity;
  if (!identity) return;
  const me = resolveSessionCreds(identity);
  if (!me) return;
  const pk = localKemPublic();
  const pkTag = toHex(pk);
  if (kvStore.getString(KEY_PREKEY_PUBLISHED, '') === pkTag) return;

  const expiry = Math.floor(Date.now() / 1000) + PREKEY_LIFETIME_SECS;
  const nonce = await AuthRemoteApi.fetchChallenge(me.publicId, 'update_prekeys');

  if (!isMaster(identity)) {
    const seed = loadEd25519Seed(identity);
    if (!seed) return;
    const encoded = bytesToBase64(pk);
    const transcript = `ANONGRAM_LINKED_KEM_V1|${me.publicId}|${me.deviceId}|${expiry}|${encoded}`;
    const challenge = utf8(`ANONGRAM_AUTH_V1|update_prekeys|${me.publicId}|${nonce}|${transcript}`);
    await AuthRemoteApi.publishLinkedPrekeys({
      publicId: me.publicId,
      deviceId: me.deviceId,
      expiresAt: expiry,
      pk: encoded,
      nonce,
      proof: NativeCryptoBridge.signEd25519Hex(identity.deviceSeedHex || '', utf8(transcript)),
      auth: NativeCryptoBridge.signEd25519Hex(identity.deviceSeedHex || '', challenge),
    });
    kvStore.setString(KEY_PREKEY_PUBLISHED, pkTag);
    seed.fill(0);
    return;
  }

  const x25519Hex = toHex(pk.subarray(0, 32));
  const mlkemB64 = bytesToBase64(pk.subarray(32));
  const extra = `${x25519Hex}:${mlkemB64}:${expiry}`;
  const challengeMsg = utf8(`ANONGRAM_AUTH_V1|update_prekeys|${me.publicId}|${nonce}|${extra}`);
  const prekeyMsg = utf8(`ANONGRAM_PREKEY_V1|${me.publicId}|${x25519Hex}|${mlkemB64}|${expiry}`);
  const signature = NativeCryptoBridge.signChallenge(identity.seedPhrase.join(' '), challengeMsg);
  const prekeySignature = NativeCryptoBridge.signChallenge(identity.seedPhrase.join(' '), prekeyMsg);
  await AuthRemoteApi.publishPrekeys({
    publicId: me.publicId,
    x25519Hex,
    mlkemBase64: mlkemB64,
    expiresAt: expiry,
    nonce,
    signature: {
      ed25519Hex: signature.ed25519Hex,
      mldsaBase64: signature.mldsaBase64,
    },
    prekeySignature: {
      ed25519Hex: prekeySignature.ed25519Hex,
      mldsaBase64: prekeySignature.mldsaBase64,
    },
  });
  kvStore.setString(KEY_PREKEY_PUBLISHED, pkTag);
}

function encodeAttachmentPayload(attachment?: MessageAttachment): Record<string, unknown> | undefined {
  if (!attachment) return undefined;
  if (attachment.type === 'voice') {
    const durationSec = attachment.durationSec ?? 0;
    const mm = String(Math.floor(durationSec / 60)).padStart(1, '0');
    const ss = String(durationSec % 60).padStart(2, '0');
    return {
      type: 'voice',
      durationLabel: `${mm}:${ss}`,
      waveform: [],
      isVoiceListened: false,
    };
  }
  if (attachment.type === 'video_circle') {
    const durationSec = attachment.durationSec ?? 0;
    return {
      type: 'video_circle',
      durationLabel: `0:${String(durationSec).padStart(2, '0')}`,
      colorSeed: 0,
    };
  }
  return {
    type: attachment.type,
    title: attachment.title,
    subtitle: attachment.subtitle,
    durationSec: attachment.durationSec,
  };
}

function dataUrlToBytes(dataUrl: string): { mime: string; bytes: Uint8Array } | null {
  const match = dataUrl.match(/^data:([^;,]+)?(;base64)?,(.*)$/);
  if (!match) return null;
  const mime = match[1] || 'application/octet-stream';
  if (match[2]) {
    return { mime, bytes: base64ToBytes(match[3]) };
  }
  return { mime, bytes: utf8(decodeURIComponent(match[3])) };
}

function buildMediaBlobs(msg: ChatMessage): Array<Record<string, unknown>> {
  const preview = msg.attachment?.previewUrl;
  if (!preview || !preview.startsWith('data:')) return [];
  const decoded = dataUrlToBytes(preview);
  if (!decoded || decoded.bytes.length === 0 || decoded.bytes.length > MAX_INLINE_MEDIA_BYTES) return [];
  const category =
    msg.attachment?.type === 'voice' ? 'voice' : msg.attachment?.type === 'video_circle' ? 'video' : 'files';
  return [
    {
      fileId: msg.id,
      category,
      mimeType: decoded.mime,
      durationMs: (msg.attachment?.durationSec ?? 0) * 1000,
      b64: bytesToBase64(decoded.bytes),
    },
  ];
}

function buildUpsertBody(identity: AnonIdentity, chatId: string, msg: ChatMessage): Record<string, unknown> {
  const wireId = wireChatId(chatId);
  const payloadRaw = JSON.stringify({
    attachment: encodeAttachmentPayload(msg.attachment),
    replyTo: msg.replyTo,
  });
  const body: Record<string, unknown> = {
    kind: 'chat_msg_upsert',
    chatId: wireId,
    senderMeta: {
      publicId: identity.publicId,
      name: identity.displayName,
      handle: identity.username,
    },
    msg: {
      id: msg.id,
      direction: 'OUTGOING',
      text: msg.text,
      epochMs: msg.createdAt,
      statusOrd: 1,
      isEdited: Boolean(msg.isEdited),
      payloadRaw,
      replyToId: msg.replyTo?.messageId,
    },
  };
  const blobs = buildMediaBlobs(msg);
  if (blobs.length > 0) body.mediaBlobs = blobs;
  return body;
}

async function sendEncryptedBody(
  recipientPublicId: string,
  body: Record<string, unknown>,
  aadPrefix: string,
  targets: TargetDevice[],
): Promise<boolean> {
  const identity = authStore.identity;
  if (!identity) return false;
  const me = resolveSessionCreds(identity);
  const seed = loadEd25519Seed(identity);
  if (!me || !seed || targets.length === 0) return false;
  const keys = await verifiedDeviceKeys(recipientPublicId === me.publicId ? me.publicId : recipientPublicId);
  const selfKeys = recipientPublicId === me.publicId ? keys : await verifiedDeviceKeys(me.publicId);
  const peerKeys = recipientPublicId === me.publicId ? selfKeys : keys;
  if (!peerKeys) {
    seed.fill(0);
    return false;
  }

  const verified = targets.filter((t) => (peerKeys.keys[t.deviceId] || '').toLowerCase() === toHex(t.vk));
  if (verified.length === 0) {
    seed.fill(0);
    return false;
  }

  const aad = utf8(`${aadPrefix}|${recipientPublicId}`);
  const plain = utf8(JSON.stringify(body));
  try {
    const sealed = await sealDeviceEnvelope(me, seed, recipientPublicId, plain, aad, verified, async (deviceId, vk) => {
      const isMasterTarget = peerKeys.master.toLowerCase() === toHex(vk);
      return fetchHybridPrekeyBytes(
        recipientPublicId,
        isMasterTarget ? null : deviceId,
        vk,
        peerKeys.master,
      );
    });
    if (!sealed) return false;
    const frame: Record<string, unknown> = {
      type: 'multi_envelope',
      clientMsgId: crypto.randomUUID(),
      recipientId: recipientPublicId,
      shieldLevel: SHIELD_LEVEL,
      ciphertextB64: sealed.ciphertextB64,
      wraps: sealed.wraps,
    };
    if (body.kind === 'chat_msg_upsert') {
      const msgId = (body.msg as { id?: string } | undefined)?.id ?? '';
      const chatId = typeof body.chatId === 'string' ? body.chatId : '';
      if (chatId && msgId) frame.clientMsgTag = await sha256Tag(`msg|${chatId}|${msgId}`);
      if (chatId) frame.chatTag = await sha256Tag(`chat|${chatId}`);
    }
    if (relayWsClient.send(frame)) return true;
    return sendEnvelopeHttpFallback(identity, frame);
  } finally {
    seed.fill(0);
  }
}

async function signRelayAction(
  identity: AnonIdentity,
  action: 'relay_send' | 'relay_pull',
  frameType = '',
): Promise<{ nonce: string; ed25519Hex: string; mldsaBase64: string; deviceIdHex: string } | null> {
  const me = resolveSessionCreds(identity);
  if (!me) return null;
  const master = isMaster(identity);
  const deviceIdHex = master && frameType !== 'group_envelope' ? '' : me.deviceId;
  const actorTag = deviceIdHex || 'master';
  const nonce = await AuthRemoteApi.fetchChallenge(me.publicId, action);
  if (master) {
    const { signHybridAuth } = await import('../../core/crypto/identity');
    const sig = await signHybridAuth(identity.seedPhrase, action, me.publicId, nonce, actorTag);
    return { nonce, ed25519Hex: sig.ed25519Hex, mldsaBase64: sig.mldsaBase64, deviceIdHex };
  }
  if (!identity.deviceSeedHex) return null;
  const { signDeviceAuthHex } = await import('../../core/crypto/identity');
  return {
    nonce,
    ed25519Hex: signDeviceAuthHex(identity.deviceSeedHex, action, me.publicId, nonce, actorTag),
    mldsaBase64: '',
    deviceIdHex,
  };
}

async function sendEnvelopeHttpFallback(identity: AnonIdentity, frame: Record<string, unknown>): Promise<boolean> {
  try {
    const signed = await signRelayAction(identity, 'relay_send', typeof frame.type === 'string' ? frame.type : '');
    if (!signed) return false;
    await AuthRemoteApi.sendRelayEnvelope({
      publicId: identity.publicId.trim().toLowerCase(),
      deviceIdHex: signed.deviceIdHex,
      envelope: frame,
      nonce: signed.nonce,
      ed25519Hex: signed.ed25519Hex,
      mldsaBase64: signed.mldsaBase64,
    });
    return true;
  } catch {
    return false;
  }
}

let pullInFlight = false;

export async function pullMissedEnvelopes(): Promise<void> {
  const identity = authStore.identity;
  if (!identity || pullInFlight) return;
  pullInFlight = true;
  try {
    let pendingAcks: number[] | undefined;
    let pages = 0;
    while (pages < 25) {
      pages += 1;
      const signed = await signRelayAction(identity, 'relay_pull');
      if (!signed) return;
      const page = await AuthRemoteApi.pullRelayEnvelopes({
        publicId: identity.publicId.trim().toLowerCase(),
        deviceIdHex: signed.deviceIdHex,
        nonce: signed.nonce,
        ed25519Hex: signed.ed25519Hex,
        mldsaBase64: signed.mldsaBase64,
        sinceSeq: 0,
        ackSeqs: pendingAcks,
      });
      pendingAcks = undefined;
      if (page.envelopes.length === 0) break;
      const acked: number[] = [];
      for (const envelope of page.envelopes) {
        const event = { type: 'envelope', ...envelope } as RelayWsEvent;
        let processed = false;
        if (typeof event.groupId === 'string') {
          relayWsClient.dispatchLocal(event);
          processed = true;
        } else {
          processed = await handleEnvelope(event);
        }
        if (processed && typeof event.serverSeq === 'number' && event.serverSeq > 0) {
          acked.push(event.serverSeq);
        }
      }
      if (acked.length === 0) break;
      if (relayWsClient.getStatus() === 'connected') {
        relayWsClient.send({ type: 'ack_envelopes', seqs: acked });
      } else {
        pendingAcks = acked;
      }
      if (!page.hasMore) break;
    }
    if (pendingAcks && pendingAcks.length > 0) {
      const signed = await signRelayAction(identity, 'relay_pull');
      if (!signed) return;
      await AuthRemoteApi.pullRelayEnvelopes({
        publicId: identity.publicId.trim().toLowerCase(),
        deviceIdHex: signed.deviceIdHex,
        nonce: signed.nonce,
        ed25519Hex: signed.ed25519Hex,
        mldsaBase64: signed.mldsaBase64,
        sinceSeq: 0,
        ackSeqs: pendingAcks,
      });
    }
  } catch {
    // Socket sync remains the primary path.
  } finally {
    pullInFlight = false;
  }
}

export async function sendRelayFrame(frame: Record<string, unknown>): Promise<boolean> {
  if (relayWsClient.send(frame)) return true;
  const identity = authStore.identity;
  if (!identity) return false;
  return sendEnvelopeHttpFallback(identity, frame);
}

export async function sendChatMessage(recipientId: string, msg: ChatMessage): Promise<boolean> {
  const identity = authStore.identity;
  if (!identity) return false;
  const clean = recipientId.trim().toLowerCase();
  const body = buildUpsertBody(identity, clean, msg);
  const peerTargets = await fetchPeerTargets(clean);
  const siblingTargets = await fetchSiblingTargets(identity);
  let peerOk = false;
  if (peerTargets.length > 0) {
    peerOk = await sendEncryptedBody(clean, body, 'anongram/p2p-sync/v1', peerTargets);
  }
  if (siblingTargets.length > 0) {
    const selfBody = { ...body, chatId: wireChatId(clean) };
    void sendEncryptedBody(identity.publicId.toLowerCase(), selfBody, 'anongram/md-sync/v1', siblingTargets);
  }
  return peerOk;
}

export async function sendDeleteForAll(recipientId: string, messageIds: string[]): Promise<boolean> {
  const identity = authStore.identity;
  if (!identity || messageIds.length === 0) return false;
  const clean = recipientId.trim().toLowerCase();
  const peerTargets = await fetchPeerTargets(clean);
  let ok = false;
  for (const messageId of messageIds) {
    const body = { kind: 'chat_msg_delete_everyone', chatId: wireChatId(clean), messageId };
    if (peerTargets.length > 0) {
      ok = (await sendEncryptedBody(clean, body, 'anongram/p2p-sync/v1', peerTargets)) || ok;
    }
  }
  return ok;
}

export async function publishSiblingControl(body: Record<string, unknown>): Promise<boolean> {
  const identity = authStore.identity;
  if (!identity) return false;
  if (body.kind === 'chat_draft_sync' && !devicePolicy().canSyncDrafts && !isMaster(identity)) {
    return false;
  }
  const siblings = await fetchSiblingTargets(identity);
  if (siblings.length === 0) return false;
  return sendEncryptedBody(identity.publicId.toLowerCase(), body, 'anongram/md-sync/v1', siblings);
}

function applySyncBody(body: Record<string, unknown>, isSelfSync: boolean, senderId: string): void {
  const kind = typeof body.kind === 'string' ? body.kind : '';
  const chatId =
    typeof body.chatId === 'string' && body.chatId
      ? localChatId(body.chatId)
      : isSelfSync
        ? ''
        : senderId;
  if (kind === 'chat_read_sync' && chatId) {
    chatStore.applyRemoteRead(chatId);
    return;
  }
  if (kind === 'chat_pin_sync' && chatId) {
    const ids = Array.isArray(body.pinnedIds) ? body.pinnedIds.filter((id): id is string => typeof id === 'string') : [];
    void import('../chats/ui/components/PinnedMessageBar').then(({ pinnedMessageStore }) => {
      pinnedMessageStore.applyRemotePin(chatId, ids[0] ?? null);
    });
    return;
  }
  if (kind === 'chat_msg_delete' && chatId && Array.isArray(body.messageIds)) {
    chatStore.applyRemoteDelete(
      chatId,
      body.messageIds.filter((id): id is string => typeof id === 'string'),
    );
    return;
  }
  if ((kind === 'chat_clear_history' || kind === 'chat_history_clear') && chatId) {
    chatStore.applyRemoteClear(chatId);
    return;
  }
  if (kind === 'history_gap_request' && isSelfSync) {
    const identity = authStore.identity;
    if (identity && Array.isArray(identity.seedPhrase) && identity.seedPhrase.length >= 12) {
      const snap = chatStore.exportTransferSnapshot();
      void publishSiblingControl({
        kind: 'history_page_v1',
        items: snap.threads
          .filter((t) => !t.id.startsWith('otp_'))
          .map((t) => ({ chat: t, messages: snap.messagesByChat[t.id] ?? [] })),
      });
    }
    return;
  }
  if (kind === 'chat_archive_sync') {
    const archived = Boolean(body.isArchived);
    const ids = new Set<string>();
    if (chatId) ids.add(chatId);
    if (Array.isArray(body.chatIds)) {
      for (const id of body.chatIds) {
        if (typeof id === 'string' && id.trim()) ids.add(localChatId(id));
      }
    }
    for (const id of ids) chatStore.applyRemoteArchive(id, archived);
    return;
  }
  if (kind === 'chat_draft_sync' && isSelfSync && chatId && devicePolicy().canSyncDrafts) {
    void import('../drafts/draftsStore').then(({ draftsStore }) => {
      const text = typeof body.text === 'string' ? body.text : '';
      draftsStore.applyRemoteDraft(
        chatId,
        text,
        typeof body.replyToMessageId === 'string' ? body.replyToMessageId : undefined,
      );
    });
    return;
  }
  if (kind === 'contact_upsert' && isSelfSync && body.contact && typeof body.contact === 'object') {
    void import('../contacts/ContactsStore').then(({ contactsStore }) => {
      contactsStore.importTransferredContacts([body.contact]);
    });
    return;
  }
  if (kind === 'contact_delete' && isSelfSync && Array.isArray(body.ids)) {
    void import('../contacts/ContactsStore').then(({ contactsStore }) => {
      for (const id of body.ids as unknown[]) {
        if (typeof id === 'string') contactsStore.applyRemoteDelete(id);
      }
    });
    return;
  }
  if (kind === 'blacklist_sync' && isSelfSync) {
    const peerId = typeof body.peerId === 'string' ? body.peerId : '';
    if (!peerId) return;
    void import('../chats/user_profile/data/BlockedUsersStore').then(({ blockedUsersStore }) => {
      blockedUsersStore.applyFromSync(peerId, body.action === 'block');
    });
    return;
  }
  if (kind === 'history_page_v1' && isSelfSync && Array.isArray(body.items)) {
    const chats: unknown[] = [];
    const messagesByChat: Record<string, unknown[]> = {};
    for (const item of body.items) {
      if (!item || typeof item !== 'object') continue;
      const rec = item as Record<string, unknown>;
      const chat = rec.chat && typeof rec.chat === 'object' ? (rec.chat as Record<string, unknown>) : rec;
      const id = typeof chat.id === 'string' ? chat.id : typeof rec.chatId === 'string' ? rec.chatId : '';
      if (!id) continue;
      chats.push(chat);
      messagesByChat[id] = Array.isArray(rec.messages) ? rec.messages : [];
    }
    chatStore.importTransferredChats(chats, messagesByChat);
  }
}

function decodeIncomingAttachment(
  payloadRaw: string,
  mediaBlobs: unknown,
): { text?: string; attachment?: MessageAttachment; replyTo?: ChatMessage['replyTo'] } {
  let parsed: Record<string, unknown> = {};
  try {
    parsed = JSON.parse(payloadRaw) as Record<string, unknown>;
  } catch {
    parsed = {};
  }
  const attRaw = parsed.attachment && typeof parsed.attachment === 'object' ? (parsed.attachment as Record<string, unknown>) : null;
  let attachment: MessageAttachment | undefined;
  if (attRaw && typeof attRaw.type === 'string') {
    const type = attRaw.type as MessageAttachment['type'];
    const durationLabel = typeof attRaw.durationLabel === 'string' ? attRaw.durationLabel : '';
    const parts = durationLabel.split(':').map((v) => Number(v));
    const durationSec =
      parts.length === 2 && parts.every((n) => Number.isFinite(n)) ? parts[0] * 60 + parts[1] : undefined;
    attachment = {
      type,
      title: type === 'voice' ? 'Voice' : type === 'video_circle' ? 'Video' : String(attRaw.title ?? type),
      durationSec,
    };
  }
  if (Array.isArray(mediaBlobs) && attachment) {
    const first = mediaBlobs.find((item) => item && typeof item === 'object') as Record<string, unknown> | undefined;
    if (first && typeof first.b64 === 'string') {
      const mime = typeof first.mimeType === 'string' ? first.mimeType : 'application/octet-stream';
      attachment.previewUrl = `data:${mime};base64,${first.b64}`;
      if (typeof first.durationMs === 'number' && first.durationMs > 0) {
        attachment.durationSec = Math.max(1, Math.round(first.durationMs / 1000));
      }
    }
  }
  return {
    attachment,
    replyTo:
      parsed.replyTo && typeof parsed.replyTo === 'object'
        ? (parsed.replyTo as ChatMessage['replyTo'])
        : undefined,
  };
}

async function handleEnvelope(event: RelayWsEvent): Promise<boolean> {
  const identity = authStore.identity;
  if (!identity) return false;
  const me = resolveSessionCreds(identity);
  if (!me) return false;

  const senderId = typeof event.senderId === 'string' ? event.senderId.trim().toLowerCase() : '';
  const senderDeviceId = typeof event.senderDeviceId === 'string' ? event.senderDeviceId.trim().toLowerCase() : '';
  const wrappedCekB64 = typeof event.wrappedCekB64 === 'string' ? event.wrappedCekB64 : '';
  const ciphertextB64 = typeof event.ciphertextB64 === 'string' ? event.ciphertextB64 : '';
  const shieldLevel = typeof event.shieldLevel === 'string' ? event.shieldLevel : '';
  const serverSeq = typeof event.serverSeq === 'number' ? event.serverSeq : undefined;

  if (!senderId || !ciphertextB64) return false;

  if (shieldLevel !== 'dr_v1' || !wrappedCekB64) {
    if (serverSeq !== undefined) {
      relayWsClient.send({ type: 'ack_envelopes', seqs: [serverSeq] });
    }
    return true;
  }

  const isSelfSync = senderId === me.publicId;
  const keys = await verifiedDeviceKeys(senderId);
  if (!keys) return false;
  let device = senderDeviceId;
  if (device === 'master') {
    device =
      Object.keys(keys.keys).find((id) => keys.keys[id] === keys.master) ??
      '';
  }
  const vkHex = keys.keys[device];
  if (!vkHex) return false;

  const aadPrefix = isSelfSync ? 'anongram/md-sync/v1' : 'anongram/p2p-sync/v1';
  const aadTarget = isSelfSync ? me.publicId : me.publicId;
  const aad = utf8(`${aadPrefix}|${aadTarget}`);
  const plain = await openDeviceEnvelope(
    me,
    senderId,
    device,
    fromHex(vkHex),
    wrappedCekB64,
    ciphertextB64,
    aad,
    localKemSecrets(),
  );
  if (!plain) return false;

  let body: Record<string, unknown>;
  try {
    body = JSON.parse(new TextDecoder().decode(plain)) as Record<string, unknown>;
  } catch {
    return false;
  }

  if (
    body.kind === 'chat_read_sync' ||
    body.kind === 'chat_pin_sync' ||
    body.kind === 'chat_archive_sync' ||
    body.kind === 'chat_draft_sync' ||
    body.kind === 'contact_upsert' ||
    body.kind === 'contact_delete' ||
    body.kind === 'blacklist_sync' ||
    body.kind === 'history_page_v1' ||
    body.kind === 'chat_msg_delete' ||
    body.kind === 'chat_clear_history' ||
    body.kind === 'chat_history_clear' ||
    body.kind === 'history_gap_request'
  ) {
    applySyncBody(body, isSelfSync, senderId);
  } else if (body.kind === 'chat_msg_delete_everyone' && typeof body.messageId === 'string') {
    chatStore.applyRemoteDelete(
      isSelfSync && typeof body.chatId === 'string' ? localChatId(body.chatId) : senderId,
      [body.messageId],
    );
  } else if (body.kind === 'chat_msg_upsert') {
    const msg = body.msg && typeof body.msg === 'object' ? (body.msg as Record<string, unknown>) : null;
    if (msg) {
      const chatId =
        isSelfSync && typeof body.chatId === 'string' && body.chatId
          ? localChatId(body.chatId)
          : senderId;
      const decoded = decodeIncomingAttachment(
        typeof msg.payloadRaw === 'string' ? msg.payloadRaw : '{}',
        body.mediaBlobs,
      );
      const senderMeta = body.senderMeta && typeof body.senderMeta === 'object' ? (body.senderMeta as Record<string, unknown>) : {};
      const direction = typeof msg.direction === 'string' ? msg.direction : '';
      chatStore.receiveRemoteMessage(chatId, {
        kind: 'chat_msg',
        id: msg.id,
        text: msg.text,
        createdAt: msg.epochMs,
        senderName: typeof senderMeta.name === 'string' ? senderMeta.name : undefined,
        replyTo: decoded.replyTo,
        attachment: decoded.attachment,
        isOutgoing: isSelfSync && direction === 'OUTGOING',
      });
    }
  }

  if (serverSeq !== undefined) {
    relayWsClient.send({ type: 'ack_envelopes', seqs: [serverSeq] });
    const last = kvStore.getNumber(KEY_SEQ, 0);
    if (serverSeq > last) kvStore.setNumber(KEY_SEQ, serverSeq);
  }
  return true;
}

class MultiDeviceChatSyncManager {
  private unsubscribe: (() => void) | null = null;

  init(): void {
    if (this.unsubscribe) return;
    void pullMissedEnvelopes();
    this.unsubscribe = relayWsClient.subscribe((status, event) => {
      if ((event?.type === 'envelope' || event?.type === 'relay_envelope') && typeof event.groupId !== 'string') {
        void handleEnvelope(event);
      }
      if (event?.type === 'session_history_deleted') {
        void import('../settings/devices/DevicesSettingsScreen');
      }
      if (event?.type === 'self_privacy_sync') {
        const pid = typeof event.publicId === 'string' ? event.publicId.trim().toLowerCase() : '';
        const senderDeviceId = typeof event.senderDeviceId === 'string' ? event.senderDeviceId.trim().toLowerCase() : '';
        const identity = authStore.identity;
        const mine = (identity?.deviceIdHex || identity?.masterDeviceIdHex || '').trim().toLowerCase();
        if (identity && pid === identity.publicId.trim().toLowerCase() && senderDeviceId !== mine) {
          const policyJson = typeof event.policyJson === 'string' ? event.policyJson : '';
          void import('../settings/privacy/data/PrivacyPolicyStore').then(({ privacyPolicyStore }) => {
            if (policyJson) privacyPolicyStore.applyRemoteFullPolicyJson(policyJson);
            else {
              privacyPolicyStore.applyRemoteSelfPrivacy({
                hideLastSeen: typeof event.hideLastSeen === 'boolean' ? event.hideLastSeen : undefined,
                hideAvatar: typeof event.hideAvatar === 'boolean' ? event.hideAvatar : undefined,
                hideBio: typeof event.hideBio === 'boolean' ? event.hideBio : undefined,
                hideBirthday: typeof event.hideBirthday === 'boolean' ? event.hideBirthday : undefined,
                allowVoice: typeof event.allowVoice === 'boolean' ? event.allowVoice : undefined,
                allowVideo: typeof event.allowVideo === 'boolean' ? event.allowVideo : undefined,
                allowCalls: typeof event.allowCalls === 'boolean' ? event.allowCalls : undefined,
                allowTyping: typeof event.allowTyping === 'boolean' ? event.allowTyping : undefined,
              });
            }
          });
        }
      }
      if (event?.type === 'sync_complete' && event.hasMore === true) {
        this.requestSync();
      }
      if (status === 'connected' && event && (event.type === 'auth_ack' || event.type === 'auth_ok')) {
        void publishCurrentPrekey().catch(() => undefined);
        this.requestSync();
        void pullMissedEnvelopes();
        void import('../settings/devices/remote/ui/DeviceRemoteControlScreen').then(({ flushPendingDevicePolicies }) =>
          flushPendingDevicePolicies(),
        );
        const identity = authStore.identity;
        if (identity && !(Array.isArray(identity.seedPhrase) && identity.seedPhrase.length >= 12)) {
          void publishSiblingControl({ kind: 'history_gap_request', sinceEpochMs: 0 });
        }
        void import('../settings/devices/remote/data/LocalDevicePermissionsStore').then(
          ({ localDevicePermissionsStore }) => {
            if (event.policy) {
              localDevicePermissionsStore.applyRemotePolicy(
                authStore.identity?.publicId ?? '',
                event.policy,
              );
            } else {
              localDevicePermissionsStore.refreshForActiveAccount();
            }
          },
        );
      }
      if (event?.type === 'device_permissions_updated' && event.policy) {
        void import('../settings/devices/remote/data/LocalDevicePermissionsStore').then(
          ({ localDevicePermissionsStore }) => {
            const target = typeof event.deviceId === 'string' ? event.deviceId.trim().toLowerCase() : '';
            const identity = authStore.identity;
            const mine = (identity?.deviceIdHex || identity?.masterDeviceIdHex || '').trim().toLowerCase();
            if (!target || !mine || target === mine) {
              localDevicePermissionsStore.applyRemotePolicy(
                typeof event.publicId === 'string' ? event.publicId : identity?.publicId ?? '',
                event.policy,
              );
            }
          },
        );
      }
    });
  }

  requestSync(): void {
    const sinceSeq = kvStore.getNumber(KEY_SEQ, 0);
    if (!relayWsClient.send({ type: 'sync_since', sinceSeq })) {
      void pullMissedEnvelopes();
    }
  }
}

export const multiDeviceChatSyncManager = new MultiDeviceChatSyncManager();
