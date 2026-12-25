import type { ChatMessage } from '../../features/chats/models';
import {
  multiDeviceChatSyncManager,
  sendChatMessage,
  sendDeleteForAll,
} from '../../features/transfer/MultiDeviceChatSyncManager';

const HEX_PUBLIC_ID_RE = /^[0-9a-f]{32,64}$/i;

export function isHexPublicId(id: string): boolean {
  return HEX_PUBLIC_ID_RE.test(id.trim());
}

class RelayMessagingBridge {
  init(): void {
    multiDeviceChatSyncManager.init();
  }

  dispose(): void {
    // Sync manager stays bound to the relay client for the page lifetime.
  }

  sendChatMessage(recipientId: string, msg: ChatMessage): Promise<boolean> {
    if (!isHexPublicId(recipientId)) return Promise.resolve(false);
    return sendChatMessage(recipientId, msg);
  }

  sendDeleteForAll(recipientId: string, messageIds: string[]): boolean {
    if (messageIds.length === 0) return false;
    void sendDeleteForAll(recipientId, messageIds);
    return true;
  }
}

export const relayMessagingBridge = new RelayMessagingBridge();
