import { kvStore } from '../../../../../core/storage/kvStore';
import { i18nStore } from '../../../../../core/i18n/i18nStore';
import { showToast } from '../../../../../core/ui/toast';
import type { AnonIdentity } from '../../../../auth/authStore';
import {
  ALL_ALLOWED,
  DEFAULT_LINKED,
  policyFromUnknown,
  type DeviceRemotePolicy,
} from '../domain/RemoteDevicePolicyModels';

const KEY_PREFIX = 'device.policy.';

type Listener = (policy: DeviceRemotePolicy) => void;

interface AuthAccess {
  identity: AnonIdentity | null;
  subscribe: (fn: () => void) => () => void;
  logout: () => void;
}

let authAccess: AuthAccess | null = null;

function isMaster(identity: AnonIdentity | null): boolean {
  return Boolean(identity && Array.isArray(identity.seedPhrase) && identity.seedPhrase.length === 24);
}

function scopeOf(publicId: string): string {
  return publicId.trim().toLowerCase();
}

class LocalDevicePermissionsStoreImpl {
  private policy: DeviceRemotePolicy = { ...ALL_ALLOWED };
  private listeners = new Set<Listener>();
  private expiryTimer: number | null = null;
  private bound = false;

  bindAuth(access: AuthAccess): void {
    authAccess = access;
    if (this.bound) {
      this.refreshForActiveAccount();
      return;
    }
    this.bound = true;
    access.subscribe(() => this.refreshForActiveAccount());
    this.refreshForActiveAccount();
  }

  current(): DeviceRemotePolicy {
    return this.policy;
  }

  subscribe(fn: Listener): () => void {
    this.listeners.add(fn);
    return () => this.listeners.delete(fn);
  }

  refreshForActiveAccount(): void {
    const identity = authAccess?.identity ?? null;
    if (!identity || isMaster(identity)) {
      this.setPolicy({ ...ALL_ALLOWED });
      return;
    }
    const stored = kvStore.getJson<unknown>(KEY_PREFIX + scopeOf(identity.publicId), null);
    this.setPolicy(stored ? policyFromUnknown(stored, DEFAULT_LINKED) : { ...DEFAULT_LINKED });
  }

  applyRemotePolicy(publicId: string, raw: unknown): void {
    const identity = authAccess?.identity ?? null;
    if (!identity || isMaster(identity)) {
      this.setPolicy({ ...ALL_ALLOWED });
      return;
    }
    const scope = scopeOf(publicId || identity.publicId);
    if (!scope || scope !== scopeOf(identity.publicId)) return;
    const next = policyFromUnknown(raw, this.policy);
    const existing = policyFromUnknown(
      kvStore.getJson<unknown>(KEY_PREFIX + scope, null),
      DEFAULT_LINKED,
    );
    if (next.policyVersion > 0 && existing.policyVersion > 0 && next.policyVersion < existing.policyVersion) {
      return;
    }
    kvStore.setJson(KEY_PREFIX + scope, next);
    this.setPolicy(next);
  }

  private setPolicy(next: DeviceRemotePolicy): void {
    this.policy = next;
    this.armExpiry(next.sessionExpiresAtSec);
    for (const fn of this.listeners) fn(next);
  }

  private armExpiry(expiresAtSec: number): void {
    if (this.expiryTimer !== null) {
      window.clearTimeout(this.expiryTimer);
      this.expiryTimer = null;
    }
    if (!expiresAtSec || expiresAtSec <= 0) return;
    const delayMs = Math.max(0, expiresAtSec * 1000 - Date.now());
    this.expiryTimer = window.setTimeout(() => {
      this.expiryTimer = null;
      const identity = authAccess?.identity ?? null;
      if (identity && !isMaster(identity)) {
        showToast(
          i18nStore.language === 'ru'
            ? 'Срок сессии на этом устройстве истёк'
            : 'This device session has expired',
        );
        authAccess?.logout();
      }
    }, delayMs);
  }
}

export const localDevicePermissionsStore = new LocalDevicePermissionsStoreImpl();
