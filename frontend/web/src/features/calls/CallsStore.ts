import { kvStore } from '../../core/storage/kvStore';

export interface CallLogItem {
  id: string;
  peerName: string;
  avatarEmoji: string;
  direction: 'incoming' | 'outgoing' | 'missed';
  isVideo: boolean;
  timestampMs: number;
  durationSec: number;
  peerId?: string;
}

const KEY_CALL_LOGS = 'calls.history.v1';

export function formatDuration(sec: number): string {
  if (sec <= 0) return '';
  const m = Math.floor(sec / 60);
  const s = sec % 60;
  return `${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
}

class CallsStore {
  private logs: CallLogItem[];
  private listeners = new Set<() => void>();

  constructor() {
    const saved = kvStore.getJson<CallLogItem[] | null>(KEY_CALL_LOGS, null);
    this.logs = saved && Array.isArray(saved) ? saved.filter((item) => item && typeof item.id === 'string') : [];
  }

  private persist(): void {
    kvStore.setJson(KEY_CALL_LOGS, this.logs);
    for (const fn of this.listeners) fn();
  }

  subscribe(fn: () => void): () => void {
    this.listeners.add(fn);
    return () => this.listeners.delete(fn);
  }

  getLogs(): CallLogItem[] {
    return this.logs;
  }

  addCall(item: Omit<CallLogItem, 'id'>): void {
    const entry: CallLogItem = {
      ...item,
      id: `call_${Date.now().toString(36)}_${Math.random().toString(36).slice(2, 6)}`,
    };
    this.logs = [entry, ...this.logs];
    this.persist();
  }

  deleteCall(id: string): void {
    this.logs = this.logs.filter((c) => c.id !== id);
    this.persist();
  }

  clearAll(): void {
    this.logs = [];
    this.persist();
  }
}

export const callsStore = new CallsStore();
