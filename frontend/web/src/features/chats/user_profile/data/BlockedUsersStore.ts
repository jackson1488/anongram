import { kvStore } from '../../../../core/storage/kvStore';
import { denyIf, devicePolicy } from '../../../settings/devices/remote/data/devicePolicy';
import type { AutoDeleteConfig } from '../model/UserProfileModels';

function normalizePeerId(raw: string): string {
  return raw.trim().toLowerCase().replace(/^dm_/, '').replace(/^p2p_/, '');
}

const KEY_BLOCKED_IDS = 'user_profile.blocked_ids.v1';
const KEY_MUTED_IDS = 'user_profile.muted_ids.v1';
const KEY_AUTO_DELETE = 'user_profile.auto_delete.v1';

type StoreListener = () => void;

class BlockedUsersStoreImpl {
  private blockedIds: Set<string>;
  private mutedIds: Set<string>;
  private autoDeleteMap: Record<string, AutoDeleteConfig>;
  private listeners = new Set<StoreListener>();

  constructor() {
    this.blockedIds = new Set(kvStore.getJson<string[]>(KEY_BLOCKED_IDS, []).map(normalizePeerId).filter(Boolean));
    this.mutedIds = new Set(kvStore.getJson<string[]>(KEY_MUTED_IDS, []));
    this.autoDeleteMap = kvStore.getJson<Record<string, AutoDeleteConfig>>(KEY_AUTO_DELETE, {});
  }

  getBlockedIds(): ReadonlySet<string> {
    return this.blockedIds;
  }

  applyFromSync(peerId: string, blocked: boolean): void {
    const id = normalizePeerId(peerId);
    if (!id) return;
    if (blocked) this.blockedIds.add(id);
    else this.blockedIds.delete(id);
    this.persistBlocked();
    this.emit();
  }

  isBlocked(peerId: string): boolean {
    return this.blockedIds.has(normalizePeerId(peerId));
  }

  block(peerId: string): void {
    if (denyIf('canEditPrivacy', devicePolicy().canEditPrivacy)) return;
    const id = normalizePeerId(peerId);
    if (!id || this.blockedIds.has(id)) return;
    this.blockedIds.add(id);
    this.persistBlocked();
    this.emit();
    void import('../../../transfer/MultiDeviceChatSyncManager').then(({ publishSiblingControl }) =>
      publishSiblingControl({ kind: 'blacklist_sync', action: 'block', peerId: id, updatedAtMs: Date.now() }),
    );
  }

  unblock(peerId: string): void {
    if (denyIf('canEditPrivacy', devicePolicy().canEditPrivacy)) return;
    const id = normalizePeerId(peerId);
    if (!id || !this.blockedIds.has(id)) return;
    this.blockedIds.delete(id);
    this.persistBlocked();
    this.emit();
    void import('../../../transfer/MultiDeviceChatSyncManager').then(({ publishSiblingControl }) =>
      publishSiblingControl({ kind: 'blacklist_sync', action: 'unblock', peerId: id, updatedAtMs: Date.now() }),
    );
  }

  toggle(peerId: string): boolean {
    const willBlock = !this.isBlocked(peerId);
    if (willBlock) {
      this.block(peerId);
    } else {
      this.unblock(peerId);
    }
    return this.isBlocked(peerId);
  }

  isMuted(chatId: string): boolean {
    return this.mutedIds.has(chatId);
  }

  setMuted(chatId: string, muted: boolean): void {
    const has = this.mutedIds.has(chatId);
    if (has === muted) return;
    if (muted) this.mutedIds.add(chatId);
    else this.mutedIds.delete(chatId);
    kvStore.setJson(KEY_MUTED_IDS, Array.from(this.mutedIds));
    this.emit();
  }

  toggleMute(chatId: string): boolean {
    const next = !this.mutedIds.has(chatId);
    this.setMuted(chatId, next);
    return next;
  }

  getAutoDelete(chatId: string): AutoDeleteConfig {
    return this.autoDeleteMap[chatId] ?? { preset: 'off', seconds: 0 };
  }

  setAutoDelete(chatId: string, config: AutoDeleteConfig): void {
    this.autoDeleteMap = { ...this.autoDeleteMap, [chatId]: config };
    kvStore.setJson(KEY_AUTO_DELETE, this.autoDeleteMap);
    this.emit();
  }

  subscribe(fn: StoreListener): () => void {
    this.listeners.add(fn);
    return () => this.listeners.delete(fn);
  }

  private persistBlocked(): void {
    kvStore.setJson(KEY_BLOCKED_IDS, Array.from(this.blockedIds));
  }

  private emit(): void {
    for (const fn of this.listeners) fn();
  }
}

export const blockedUsersStore = new BlockedUsersStoreImpl();
