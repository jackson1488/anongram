import { AuthRemoteApi } from '../../auth/api/AuthRemoteApi';
import { authStore } from '../../auth/authStore';
import { signDeviceAuthHex, signHybridAuth } from '../../../core/crypto/identity';
import { relayWsClient } from '../../../core/network/RelayWsClient';
import { privacyPolicyStore, type PrivacyRuleKey } from './data/PrivacyPolicyStore';

function signingIdentity(): {
  publicId: string;
  deviceIdHex: string;
  isMaster: boolean;
  actorTag: string;
} | null {
  const identity = authStore.identity;
  if (!identity) return null;
  const publicId = identity.publicId.trim().toLowerCase();
  if (!publicId) return null;
  const isMaster = Array.isArray(identity.seedPhrase) && identity.seedPhrase.length === 24;
  const rawDeviceId = (identity.deviceIdHex || identity.masterDeviceIdHex || '').trim().toLowerCase();
  const deviceIdHex = isMaster ? '' : rawDeviceId;
  const actorTag = deviceIdHex || 'master';
  return { publicId, deviceIdHex, isMaster, actorTag };
}

async function signAccountAction(
  action: string,
  extra: string,
): Promise<{ nonce: string; ed25519Hex: string; mldsaBase64: string; deviceIdHex: string } | null> {
  const identity = authStore.identity;
  const signedAs = signingIdentity();
  if (!identity || !signedAs) return null;
  const nonce = await AuthRemoteApi.fetchChallenge(signedAs.publicId, action);
  if (signedAs.isMaster) {
    const sig = await signHybridAuth(identity.seedPhrase, action, signedAs.publicId, nonce, extra);
    return { nonce, ed25519Hex: sig.ed25519Hex, mldsaBase64: sig.mldsaBase64, deviceIdHex: signedAs.deviceIdHex };
  }
  if (identity.deviceSeedHex && identity.deviceIdHex) {
    return {
      nonce,
      ed25519Hex: signDeviceAuthHex(identity.deviceSeedHex, action, signedAs.publicId, nonce, extra),
      mldsaBase64: '',
      deviceIdHex: identity.deviceIdHex.trim(),
    };
  }
  return null;
}

function privacyFlags() {
  return {
    hideLastSeen: privacyPolicyStore.ruleOf('LAST_SEEN').audience === 'NOBODY',
    hideAvatar: privacyPolicyStore.ruleOf('PROFILE_PHOTOS').audience === 'NOBODY',
    hideBio: privacyPolicyStore.ruleOf('BIO').audience === 'NOBODY',
    hideBirthday: privacyPolicyStore.ruleOf('BIRTHDAY').audience === 'NOBODY',
    allowVoice: privacyPolicyStore.ruleOf('VOICE_MESSAGES').audience !== 'NOBODY',
    allowVideo: privacyPolicyStore.ruleOf('VIDEO_MESSAGES').audience !== 'NOBODY',
    allowCalls: privacyPolicyStore.ruleOf('CALLS').audience !== 'NOBODY',
    allowTyping: privacyPolicyStore.ruleOf('TYPING').audience !== 'NOBODY',
    invitePolicy: privacyPolicyStore.ruleOf('INVITES').audience,
  };
}

async function pushPrivacyHttpFallback(): Promise<void> {
  const signedAs = signingIdentity();
  if (!signedAs) return;
  try {
    const signed = await signAccountAction('profile_sync', signedAs.actorTag);
    if (!signed) return;
    await AuthRemoteApi.updateAccountProfile({
      publicId: signedAs.publicId,
      deviceIdHex: signed.deviceIdHex,
      ...privacyFlags(),
      nonce: signed.nonce,
      ed25519Hex: signed.ed25519Hex,
      mldsaBase64: signed.mldsaBase64,
    });
  } catch {
    // Local privacy stays saved even if the relay is offline.
  }
}

export function publishPrivacySync(): void {
  const policy = privacyPolicyStore.current();
  const flags = privacyFlags();
  const sent = relayWsClient.send({
    type: 'privacy_sync',
    ...flags,
    policyJson: privacyPolicyStore.exportSyncJson(),
    readReceiptsEnabled: policy.readReceiptsEnabled,
    inactivityMonths: policy.inactivityMonths,
  });
  if (!sent) void pushPrivacyHttpFallback();
}

export async function stripPassportFieldIfNobody(key: PrivacyRuleKey): Promise<void> {
  if (!privacyPolicyStore.shouldStripFromServerPassport(key)) return;
  if (key === 'BIO') {
    authStore.updateProfile({ bio: '' });
    return;
  }
  if (key === 'PROFILE_PHOTOS') {
    authStore.updateProfile({ avatarUrl: '' });
  }
}

export async function publishInactivityTtl(months: number): Promise<void> {
  const signedAs = signingIdentity();
  if (!signedAs) return;
  const ttlSecs = months * 30 * 86400;
  try {
    const signed = await signAccountAction('set_inactivity_ttl', `${signedAs.actorTag}:${ttlSecs}`);
    if (!signed) return;
    await AuthRemoteApi.setInactivityTtl({
      publicId: signedAs.publicId,
      deviceIdHex: signed.deviceIdHex,
      inactivityTtlSecs: ttlSecs,
      nonce: signed.nonce,
      ed25519Hex: signed.ed25519Hex,
      mldsaBase64: signed.mldsaBase64,
    });
  } catch {
    // Local TTL stays saved even if the relay is offline.
  }
}
