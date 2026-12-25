import { signDeviceAuthHex, signHybridAuth } from '../../../../core/crypto/identity';
import { AuthRemoteApi, getApiBaseUrl } from '../../../auth/api/AuthRemoteApi';
import { authStore } from '../../../auth/authStore';

export interface GroupMemberDto {
  publicId: string;
  displayName: string;
  role: string;
}

export interface GroupSnapshot {
  groupId: string;
  title: string;
  description: string;
  epoch: number;
  encryptionMode: string;
  members: GroupMemberDto[];
  invites: Array<{ code: string; label?: string }>;
}

function parseSnapshot(raw: Record<string, unknown>): GroupSnapshot {
  const membersRaw = Array.isArray(raw.members) ? raw.members : [];
  const invitesRaw = Array.isArray(raw.invites) ? raw.invites : [];
  return {
    groupId: typeof raw.groupId === 'string' ? raw.groupId : '',
    title: typeof raw.title === 'string' ? raw.title : '',
    description: typeof raw.description === 'string' ? raw.description : '',
    epoch: typeof raw.epoch === 'number' ? raw.epoch : 1,
    encryptionMode: typeof raw.encryptionMode === 'string' ? raw.encryptionMode : 'PAIRWISE',
    members: membersRaw
      .filter((m): m is Record<string, unknown> => Boolean(m && typeof m === 'object'))
      .map((m) => ({
        publicId: typeof m.publicId === 'string' ? m.publicId : '',
        displayName: typeof m.displayName === 'string' ? m.displayName : '',
        role: typeof m.role === 'string' ? m.role : 'MEMBER',
      })),
    invites: invitesRaw
      .filter((m): m is Record<string, unknown> => Boolean(m && typeof m === 'object'))
      .map((m) => ({
        code: typeof m.code === 'string' ? m.code : '',
        label: typeof m.label === 'string' ? m.label : undefined,
      })),
  };
}

async function signedPost(
  path: string,
  action: string,
  extra: string,
  body: Record<string, unknown>,
): Promise<Record<string, unknown>> {
  const identity = authStore.identity;
  if (!identity) throw new Error('no_session');
  const nonce = await AuthRemoteApi.fetchChallenge(identity.publicId, action);
  const deviceId = identity.deviceIdHex || identity.masterDeviceIdHex || identity.publicId.slice(0, 32);
  let ed25519Hex = '';
  let mldsaBase64 = '';
  if (identity.seedPhrase.length >= 12) {
    const sig = await signHybridAuth(identity.seedPhrase, action, identity.publicId, nonce, extra);
    ed25519Hex = sig.ed25519Hex;
    mldsaBase64 = sig.mldsaBase64;
  } else if (identity.deviceSeedHex) {
    ed25519Hex = signDeviceAuthHex(identity.deviceSeedHex, action, identity.publicId, nonce, extra);
  } else {
    throw new Error('no_signing_material');
  }
  const res = await fetch(`${getApiBaseUrl()}${path}`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
    body: JSON.stringify({
      publicId: identity.publicId,
      deviceId,
      nonce,
      signature: { ed25519Hex, mldsaBase64: mldsaBase64 || undefined },
      ...body,
    }),
  });
  const json = (await res.json()) as Record<string, unknown>;
  if (!res.ok) {
    throw new Error(typeof json.error === 'string' ? json.error : `http_${res.status}`);
  }
  return json;
}

export const GroupRemoteApi = {
  async createGroup(title: string, memberIds: string[]): Promise<GroupSnapshot> {
    const groupId = Array.from(crypto.getRandomValues(new Uint8Array(16)), (b) =>
      b.toString(16).padStart(2, '0'),
    ).join('');
    const json = await signedPost('/api/v1/groups/create', 'group_create', title.trim(), {
      groupId,
      title: title.trim(),
      description: '',
      memberIds,
      permissionsJson: '{}',
      appearanceJson: '{}',
    });
    return parseSnapshot((json.group as Record<string, unknown>) ?? json);
  },

  async fetchMyGroups(): Promise<GroupSnapshot[]> {
    const json = await signedPost('/api/v1/groups/my', 'group_list', '', {});
    const arr = Array.isArray(json.groups) ? json.groups : [];
    return arr
      .filter((g): g is Record<string, unknown> => Boolean(g && typeof g === 'object'))
      .map(parseSnapshot);
  },

  async fetchSnapshot(groupId: string): Promise<GroupSnapshot> {
    const json = await signedPost('/api/v1/groups/snapshot', 'group_snapshot', groupId, { groupId });
    return parseSnapshot((json.group as Record<string, unknown>) ?? json);
  },

  async joinByInvite(code: string): Promise<GroupSnapshot> {
    const clean = code.trim().replace(/^\+/, '');
    const json = await signedPost('/api/v1/groups/invite/join', 'group_invite_join', clean, { code: clean });
    return parseSnapshot((json.group as Record<string, unknown>) ?? json);
  },

  async createInvite(groupId: string): Promise<GroupSnapshot> {
    const json = await signedPost('/api/v1/groups/invite/create', 'group_invite_create', groupId, {
      groupId,
      label: '',
      isPrimary: true,
      requiresApproval: false,
      maxUses: 0,
      expiresAt: 0,
    });
    return parseSnapshot((json.group as Record<string, unknown>) ?? json);
  },
};
