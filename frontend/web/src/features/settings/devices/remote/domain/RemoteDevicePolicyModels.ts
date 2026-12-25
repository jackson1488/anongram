export interface DeviceRemotePolicy {
  canManageDevices: boolean;
  acceptCalls: boolean;
  canSend: boolean;
  canDeleteMessages: boolean;
  canClearHistory: boolean;
  canForwardMessages: boolean;
  canDeleteContacts: boolean;
  canEditContacts: boolean;
  canEditPrivacy: boolean;
  canEditProfile: boolean;
  canEditAvatars: boolean;
  canSyncDrafts: boolean;
  sessionExpiresAtSec: number;
  policyVersion: number;
}

export const MAX_TIMER_DAYS = 60;
export const MAX_TIMER_SECONDS = MAX_TIMER_DAYS * 86_400;

export const ALL_ALLOWED: DeviceRemotePolicy = {
  canManageDevices: true,
  acceptCalls: true,
  canSend: true,
  canDeleteMessages: true,
  canClearHistory: true,
  canForwardMessages: true,
  canDeleteContacts: true,
  canEditContacts: true,
  canEditPrivacy: true,
  canEditProfile: true,
  canEditAvatars: true,
  canSyncDrafts: true,
  sessionExpiresAtSec: 0,
  policyVersion: Number.MAX_SAFE_INTEGER,
};

export const DEFAULT_LINKED: DeviceRemotePolicy = {
  canManageDevices: false,
  acceptCalls: true,
  canSend: true,
  canDeleteMessages: true,
  canClearHistory: true,
  canForwardMessages: true,
  canDeleteContacts: true,
  canEditContacts: true,
  canEditPrivacy: true,
  canEditProfile: true,
  canEditAvatars: true,
  canSyncDrafts: false,
  sessionExpiresAtSec: 0,
  policyVersion: 0,
};

function asBool(value: unknown, fallback: boolean): boolean {
  return typeof value === 'boolean' ? value : fallback;
}

function asNum(value: unknown, fallback: number): number {
  return typeof value === 'number' && Number.isFinite(value) ? value : fallback;
}

export function policyFromUnknown(
  raw: unknown,
  fallback: DeviceRemotePolicy = DEFAULT_LINKED,
): DeviceRemotePolicy {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return { ...fallback };
  const obj = raw as Record<string, unknown>;
  const deleteFallback =
    typeof obj.canDeleteEveryone === 'boolean' ? obj.canDeleteEveryone : fallback.canDeleteMessages;
  return {
    canManageDevices: asBool(obj.canManageDevices, fallback.canManageDevices),
    acceptCalls: asBool(obj.acceptCalls, fallback.acceptCalls),
    canSend: asBool(obj.canSend, fallback.canSend),
    canDeleteMessages: asBool(obj.canDeleteMessages, deleteFallback),
    canClearHistory: asBool(obj.canClearHistory, fallback.canClearHistory),
    canForwardMessages: asBool(obj.canForwardMessages, fallback.canForwardMessages),
    canDeleteContacts: asBool(obj.canDeleteContacts, fallback.canDeleteContacts),
    canEditContacts: asBool(obj.canEditContacts, fallback.canEditContacts),
    canEditPrivacy: asBool(obj.canEditPrivacy, fallback.canEditPrivacy),
    canEditProfile: asBool(obj.canEditProfile, fallback.canEditProfile),
    canEditAvatars: asBool(obj.canEditAvatars, fallback.canEditAvatars),
    canSyncDrafts: asBool(obj.canSyncDrafts, fallback.canSyncDrafts),
    sessionExpiresAtSec: Math.max(0, asNum(obj.sessionExpiresAtSec, fallback.sessionExpiresAtSec)),
    policyVersion: Math.max(0, asNum(obj.policyVersion, fallback.policyVersion)),
  };
}

export function clampTimerDurationSec(days: number, hours: number, minutes: number, seconds: number): number {
  const total =
    Math.min(MAX_TIMER_DAYS, Math.max(0, days)) * 86_400 +
    Math.min(23, Math.max(0, hours)) * 3_600 +
    Math.min(59, Math.max(0, minutes)) * 60 +
    Math.min(59, Math.max(0, seconds));
  return Math.min(MAX_TIMER_SECONDS, Math.max(0, total));
}
