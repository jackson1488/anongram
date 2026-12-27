import { NativeCryptoBridge } from '../../../core/crypto/NativeCryptoBridge';
import { bytesToBase64 } from '../../../core/crypto/identity';
import { i18nStore } from '../../../core/i18n/i18nStore';
import { relayWsClient } from '../../../core/network/RelayWsClient';
import { kvStore } from '../../../core/storage/kvStore';
import { authStore } from '../../auth/authStore';
import { chatStore } from '../chatStore';
import type { ChatMessage, ChatThread } from '../models';
import { GroupRemoteApi, type GroupSnapshot } from './data/GroupRemoteApi';
import { openGroupEnvelope, sealGroupForMembers } from './crypto/GroupHybridCipher';

export const SESSION_KIND = 'group' as const;
const KEY_GROUPS = 'chats.groups.v1';
const PAIRWISE_LIMIT = 20;

type Listener = () => void;

function groupChatId(groupId: string): string {
  return `group_${groupId.trim().toLowerCase()}`;
}

export function isGroupChat(thread: ChatThread): boolean {
  return thread.id.startsWith('group_') || thread.id.startsWith('group-');
}

export function isGroupChatId(chatId: string): boolean {
  return chatId.startsWith('group_') || chatId.startsWith('group-');
}

class GroupStoreImpl {
  private groups = new Map<string, GroupSnapshot>();
  private listeners = new Set<Listener>();

  constructor() {
    const saved = kvStore.getJson<GroupSnapshot[]>(KEY_GROUPS, []);
    for (const g of saved) {
      if (g?.groupId) this.groups.set(g.groupId.toLowerCase(), g);
    }
  }

  subscribe(fn: Listener): () => void {
    this.listeners.add(fn);
    return () => this.listeners.delete(fn);
  }

  get(groupId: string): GroupSnapshot | undefined {
    return this.groups.get(groupId.trim().toLowerCase().replace(/^group_/, ''));
  }

  list(): GroupSnapshot[] {
    return [...this.groups.values()];
  }

  upsert(snapshot: GroupSnapshot): void {
    if (!snapshot.groupId) return;
    this.groups.set(snapshot.groupId.toLowerCase(), snapshot);
    kvStore.setJson(KEY_GROUPS, this.list());
    const memberCount = snapshot.members.length;
    chatStore.ensureChat(
      groupChatId(snapshot.groupId),
      snapshot.title || snapshot.groupId.slice(0, 8),
      '👥',
      '#6366F1',
      false,
    );
    const thread = chatStore.getThread(groupChatId(snapshot.groupId));
    if (thread) {
      const ru = i18nStore.language === 'ru';
      thread.statusText = ru
        ? `${memberCount} ${memberCount === 1 ? 'участник' : 'участников'}`
        : `${memberCount} ${memberCount === 1 ? 'member' : 'members'}`;
    }
    for (const fn of this.listeners) fn();
  }

  remove(groupId: string): void {
    this.groups.delete(groupId.trim().toLowerCase());
    kvStore.setJson(KEY_GROUPS, this.list());
    chatStore.deleteChat(groupChatId(groupId));
    for (const fn of this.listeners) fn();
  }

  async refreshMine(): Promise<void> {
    const groups = await GroupRemoteApi.fetchMyGroups();
    for (const g of groups) this.upsert(g);
  }
}

export const groupStore = new GroupStoreImpl();

async function fetchMemberPrekey(publicId: string): Promise<Uint8Array | null> {
  try {
    const { AuthRemoteApi } = await import('../../auth/api/AuthRemoteApi');
    const json = await AuthRemoteApi.fetchPrekeys(publicId);
    const raw = new TextEncoder().encode(JSON.stringify(json));
    const verified = NativeCryptoBridge.verifiedPrekey(publicId, raw);
    if (verified.length !== 1608) return null;
    return verified.subarray(8);
  } catch {
    return null;
  }
}

function localKemPair(): { pk: Uint8Array; sk: Uint8Array } | null {
  const storedB64 = kvStore.getString('dr.localKem.v1', '');
  if (!storedB64) return null;
  const stored = Uint8Array.from(atob(storedB64), (c) => c.charCodeAt(0));
  if (stored.length < 1600 + 32) return null;
  return { pk: stored.subarray(0, 1600), sk: stored.subarray(1600) };
}

export async function sendGroupMessage(chatId: string, msg: ChatMessage): Promise<boolean> {
  const identity = authStore.identity;
  if (!identity || identity.seedPhrase.length < 12) return false;
  const groupId = chatId.replace(/^group_/, '').replace(/^group-/, '');
  const group = groupStore.get(groupId) ?? (await GroupRemoteApi.fetchSnapshot(groupId));
  groupStore.upsert(group);
  const memberIds = group.members
    .map((m) => m.publicId.trim().toLowerCase())
    .filter((id) => id && id !== identity.publicId.toLowerCase());
  if (memberIds.length === 0 || memberIds.length > PAIRWISE_LIMIT) return false;

  const body = {
    kind: 'chat_msg_upsert',
    chatId: groupChatId(groupId),
    senderMeta: { publicId: identity.publicId, name: identity.displayName, handle: identity.username },
    msg: {
      id: msg.id,
      direction: 'OUTGOING',
      text: msg.text,
      epochMs: msg.createdAt,
      statusOrd: 1,
      isEdited: Boolean(msg.isEdited),
      payloadRaw: JSON.stringify({ attachment: msg.attachment ?? null, replyTo: msg.replyTo ?? null }),
    },
  };
  const targets: Array<{ recipientId: string; hybridPk: Uint8Array }> = [];
  for (const pid of memberIds) {
    const pk = await fetchMemberPrekey(pid);
    if (!pk) return false;
    targets.push({ recipientId: pid, hybridPk: pk });
  }
  const aad = new TextEncoder().encode(`anongram/group-sync/v2|${groupId}`);
  const sealed = await sealGroupForMembers(new TextEncoder().encode(JSON.stringify(body)), aad, targets);
  if (!sealed) return false;

  const transcript = `ANONGRAM_GROUP_V1|${groupId}|${identity.publicId}|${group.epoch}|pq_v2_pairwise|${sealed.ciphertextB64}`;
  const proof = NativeCryptoBridge.signChallenge(identity.seedPhrase.join(' '), new TextEncoder().encode(transcript));
  const signed = {
    epoch: group.epoch,
    ed: identity.masterVkHex || identity.ed25519PublicKey.replace(/^ed25519:/, ''),
    ml: identity.mldsaVkBase64 || '',
    sigEd: proof.ed25519Hex,
    sigMl: proof.mldsaBase64,
    ct: sealed.ciphertextB64,
  };
  const { sendRelayFrame } = await import('../../transfer/MultiDeviceChatSyncManager');
  return sendRelayFrame({
    type: 'group_envelope',
    groupId,
    clientMsgId: crypto.randomUUID(),
    shieldLevel: 'pq_v2_pairwise',
    epoch: group.epoch,
    ciphertextB64: bytesToBase64(new TextEncoder().encode(JSON.stringify(signed))),
    wraps: sealed.wraps,
  });
}

export async function handleGroupEnvelope(event: Record<string, unknown>): Promise<void> {
  const identity = authStore.identity;
  if (!identity) return;
  const groupId = typeof event.groupId === 'string' ? event.groupId.trim().toLowerCase() : '';
  const senderId = typeof event.senderId === 'string' ? event.senderId.trim().toLowerCase() : '';
  const level = typeof event.shieldLevel === 'string' ? event.shieldLevel : 'pq_v2_pairwise';
  const wrapped = typeof event.wrappedCekB64 === 'string' ? event.wrappedCekB64 : '';
  const ciphertextB64 = typeof event.ciphertextB64 === 'string' ? event.ciphertextB64 : '';
  if (!groupId || !senderId || !wrapped || !ciphertextB64) return;
  if (level !== 'pq_v2_pairwise') return;

  let signedRaw: Uint8Array;
  try {
    signedRaw = Uint8Array.from(atob(ciphertextB64), (c) => c.charCodeAt(0));
  } catch {
    return;
  }
  let verified: Uint8Array;
  try {
    verified = NativeCryptoBridge.verifiedGroup(senderId, groupId, level, signedRaw);
  } catch {
    return;
  }
  const innerCt = bytesToBase64(verified.subarray(4));
  const kem = localKemPair();
  if (!kem) return;
  const aad = new TextEncoder().encode(`anongram/group-sync/v2|${groupId}`);
  const plain = await openGroupEnvelope(identity.publicId, kem.sk, kem.pk, wrapped, innerCt, aad);
  if (!plain) return;
  let body: Record<string, unknown>;
  try {
    body = JSON.parse(new TextDecoder().decode(plain)) as Record<string, unknown>;
  } catch {
    return;
  }
  if (body.kind !== 'chat_msg_upsert' || !body.msg || typeof body.msg !== 'object') return;
  const msg = body.msg as Record<string, unknown>;
  const chatId = groupChatId(groupId);
  const group = groupStore.get(groupId);
  chatStore.ensureChat(chatId, group?.title || groupId.slice(0, 8), '👥', '#6366F1', false);
  chatStore.receiveRemoteMessage(chatId, {
    id: typeof msg.id === 'string' ? msg.id : undefined,
    text: typeof msg.text === 'string' ? msg.text : '',
    createdAt: typeof msg.epochMs === 'number' ? msg.epochMs : Date.now(),
    senderName: senderId.slice(0, 8),
    isOutgoing: senderId === identity.publicId.toLowerCase(),
  });
}

export function bindGroupRelay(): void {
  relayWsClient.subscribe((_status, event) => {
    if (!event) return;
    if ((event.type === 'envelope' || event.type === 'relay_envelope') && typeof event.groupId === 'string') {
      void handleGroupEnvelope(event);
    }
    if (event.type === 'group_updated' && event.group && typeof event.group === 'object') {
      const g = event.group as Record<string, unknown>;
      groupStore.upsert({
        groupId: typeof g.groupId === 'string' ? g.groupId : String(event.groupId ?? ''),
        title: typeof g.title === 'string' ? g.title : '',
        description: typeof g.description === 'string' ? g.description : '',
        epoch: typeof g.epoch === 'number' ? g.epoch : 1,
        encryptionMode: typeof g.encryptionMode === 'string' ? g.encryptionMode : 'PAIRWISE',
        members: Array.isArray(g.members)
          ? (g.members as Array<Record<string, unknown>>).map((m) => ({
              publicId: String(m.publicId ?? ''),
              displayName: String(m.displayName ?? ''),
              role: String(m.role ?? 'MEMBER'),
            }))
          : [],
        invites: [],
      });
    }
    if (event.type === 'group_deleted' || event.type === 'group_removed') {
      const gid = typeof event.groupId === 'string' ? event.groupId : '';
      if (gid) groupStore.remove(gid);
    }
    if (event.type === 'auth_ack' || event.type === 'auth_ok') {
      void groupStore.refreshMine().catch(() => undefined);
    }
  });
}
