import type { MessageAttachment, ReplyPreview } from '../../features/chats/models';
import { chatStore } from '../../features/chats/chatStore';
import { relayWsClient, type RelayWsEvent } from './RelayWsClient';

const HEX_PUBLIC_ID_RE = /^[0-9a-f]{32,64}$/i;

export function isHexPublicId(id: string): boolean {
  return HEX_PUBLIC_ID_RE.test(id.trim());
}

function encodeUtf8Base64(text: string): string {
  const bytes = new TextEncoder().encode(text);
  let bin = '';
  for (let i = 0; i < bytes.length; i += 1) {
    bin += String.fromCharCode(bytes[i]);
  }
  return btoa(bin);
}

function decodeUtf8Base64(b64: string): string {
  const bin = atob(b64);
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i += 1) {
    bytes[i] = bin.charCodeAt(i);
  }
  return new TextDecoder().decode(bytes);
}

export function sendRelayMessage(recipientId: string, payload: Record<string, unknown>): boolean {
  const cleanRecipient = recipientId.trim();
  if (!isHexPublicId(cleanRecipient)) {
    return false;
  }
  const ciphertextB64 = encodeUtf8Base64(JSON.stringify(payload));
  return relayWsClient.send({
    type: 'envelope',
    recipientId: cleanRecipient,
    ciphertextB64,
    shieldLevel: 'pq_hybrid',
  });
}

export interface OutgoingRelayChatMessage {
  id: string;
  text: string;
  createdAt: number;
  replyTo?: ReplyPreview;
  attachment?: MessageAttachment;
}

class RelayMessagingBridge {
  private unsubscribe: (() => void) | null = null;

  init(): void {
    if (this.unsubscribe) return;
    this.unsubscribe = relayWsClient.subscribe((_status, event) => {
      if (event) {
        this.handleEvent(event);
      }
    });
  }

  dispose(): void {
    this.unsubscribe?.();
    this.unsubscribe = null;
  }

  sendChatMessage(recipientId: string, msg: OutgoingRelayChatMessage): boolean {
    const payload: Record<string, unknown> = {
      kind: 'chat_msg',
      id: msg.id,
      text: msg.text,
      createdAt: msg.createdAt,
    };
    if (msg.replyTo) payload.replyTo = msg.replyTo;
    if (msg.attachment) payload.attachment = msg.attachment;
    return sendRelayMessage(recipientId, payload);
  }

  sendDeleteForAll(recipientId: string, messageIds: string[]): boolean {
    if (messageIds.length === 0) return false;
    return sendRelayMessage(recipientId, {
      kind: 'delete_for_all',
      messageIds,
    });
  }

  private handleEvent(event: RelayWsEvent): void {
    if (event.type !== 'envelope' && event.type !== 'relay_envelope') {
      return;
    }

    const senderId =
      typeof event.senderId === 'string'
        ? event.senderId.trim()
        : typeof event.sender_id === 'string'
          ? event.sender_id.trim()
          : '';

    const ciphertextB64 =
      typeof event.ciphertextB64 === 'string'
        ? event.ciphertextB64
        : typeof event.ciphertext_b64 === 'string'
          ? event.ciphertext_b64
          : '';

    const serverSeq =
      typeof event.serverSeq === 'number' && Number.isFinite(event.serverSeq)
        ? event.serverSeq
        : typeof event.server_seq === 'number' && Number.isFinite(event.server_seq)
          ? event.server_seq
          : undefined;

    if (senderId && ciphertextB64) {
      this.processEnvelopePayload(senderId, ciphertextB64);
    }

    if (serverSeq !== undefined) {
      relayWsClient.send({ type: 'ack_envelopes', seqs: [serverSeq] });
    }
  }

  private processEnvelopePayload(senderId: string, ciphertextB64: string): void {
    let decoded: string;
    try {
      decoded = decodeUtf8Base64(ciphertextB64);
    } catch {
      return;
    }

    let parsed: unknown = null;
    try {
      parsed = JSON.parse(decoded);
    } catch {
      // Plain text fallback
      if (decoded.trim().length > 0) {
        chatStore.receiveRemoteMessage(senderId, { kind: 'chat_msg', text: decoded });
      }
      return;
    }

    if (!parsed || typeof parsed !== 'object') {
      if (decoded.trim().length > 0) {
        chatStore.receiveRemoteMessage(senderId, { kind: 'chat_msg', text: decoded });
      }
      return;
    }

    const record = parsed as Record<string, unknown>;
    if (record.kind === 'delete_for_all') {
      const ids = Array.isArray(record.messageIds)
        ? record.messageIds.filter((v): v is string => typeof v === 'string' && v.length > 0)
        : typeof record.messageId === 'string' && record.messageId.length > 0
          ? [record.messageId]
          : [];
      if (ids.length > 0) {
        chatStore.applyRemoteDelete(senderId, ids);
      }
      return;
    }

    if (record.kind === 'chat_msg' || typeof record.text === 'string') {
      chatStore.receiveRemoteMessage(senderId, record);
    }
  }
}

export const relayMessagingBridge = new RelayMessagingBridge();
