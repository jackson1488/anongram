import { kvStore } from '../../../../../core/storage/kvStore';
import type { DeviceRemotePolicy } from '../domain/RemoteDevicePolicyModels';

const KEY_QUEUE = 'device.policy.pending.v1';

export interface PendingPolicyEntry {
  publicId: string;
  targetDeviceIdHex: string;
  targetDevicePkHex: string;
  policy: DeviceRemotePolicy;
}

function entryKey(publicId: string, deviceId: string): string {
  return `${publicId.trim().toLowerCase()}:${deviceId.trim().toLowerCase()}`;
}

function readAll(): Record<string, PendingPolicyEntry> {
  const raw = kvStore.getJson<Record<string, PendingPolicyEntry>>(KEY_QUEUE, {});
  return raw && typeof raw === 'object' ? raw : {};
}

export const pendingDevicePolicyQueue = {
  list(publicId: string): PendingPolicyEntry[] {
    const scope = publicId.trim().toLowerCase();
    return Object.values(readAll()).filter((entry) => entry.publicId === scope);
  },

  get(publicId: string, deviceId: string): DeviceRemotePolicy | null {
    return readAll()[entryKey(publicId, deviceId)]?.policy ?? null;
  },

  enqueue(entry: PendingPolicyEntry): void {
    const all = readAll();
    all[entryKey(entry.publicId, entry.targetDeviceIdHex)] = {
      ...entry,
      publicId: entry.publicId.trim().toLowerCase(),
      targetDeviceIdHex: entry.targetDeviceIdHex.trim().toLowerCase(),
      targetDevicePkHex: entry.targetDevicePkHex.trim().toLowerCase(),
    };
    kvStore.setJson(KEY_QUEUE, all);
  },

  remove(publicId: string, deviceId: string): void {
    const all = readAll();
    delete all[entryKey(publicId, deviceId)];
    kvStore.setJson(KEY_QUEUE, all);
  },
};
