import { kvStore } from '../../../../core/storage/kvStore';
import { contactsStore } from '../../../contacts/ContactsStore';

export type PrivacyAudience = 'EVERYBODY' | 'CONTACTS' | 'NOBODY';

export type PrivacyRuleKey =
  | 'LAST_SEEN'
  | 'TYPING'
  | 'PROFILE_PHOTOS'
  | 'CALLS'
  | 'VOICE_MESSAGES'
  | 'VIDEO_MESSAGES'
  | 'BIRTHDAY'
  | 'BIO'
  | 'INVITES';

export interface PrivacyRuleConfig {
  audience: PrivacyAudience;
  alwaysAllow: string[];
  alwaysDeny: string[];
}

export interface PrivacyPolicyState {
  rules: Record<PrivacyRuleKey, PrivacyRuleConfig>;
  hideReadTime: boolean;
  readReceiptsEnabled: boolean;
  callsP2pAudience: PrivacyAudience;
  inactivityMonths: number;
}

const KEY_POLICY = 'privacy.policy.v1';

export const PRIVACY_RULE_DB_KEYS: Record<PrivacyRuleKey, string> = {
  LAST_SEEN: 'last_seen',
  TYPING: 'typing_status',
  PROFILE_PHOTOS: 'profile_photos',
  CALLS: 'calls',
  VOICE_MESSAGES: 'voice_messages',
  VIDEO_MESSAGES: 'video_messages',
  BIRTHDAY: 'birthday',
  BIO: 'bio',
  INVITES: 'invites',
};

const RULE_KEYS = Object.keys(PRIVACY_RULE_DB_KEYS) as PrivacyRuleKey[];

type Listener = () => void;

export function normalizePeerId(raw: string): string {
  return raw.trim().toLowerCase().replace(/^dm_/, '').replace(/^p2p_/, '');
}

function defaultRule(): PrivacyRuleConfig {
  return { audience: 'EVERYBODY', alwaysAllow: [], alwaysDeny: [] };
}

function defaultState(): PrivacyPolicyState {
  const rules = {} as Record<PrivacyRuleKey, PrivacyRuleConfig>;
  for (const key of RULE_KEYS) rules[key] = defaultRule();
  return {
    rules,
    hideReadTime: false,
    readReceiptsEnabled: true,
    callsP2pAudience: 'CONTACTS',
    inactivityMonths: 12,
  };
}

function parseAudience(raw: unknown, fallback: PrivacyAudience): PrivacyAudience {
  return raw === 'EVERYBODY' || raw === 'CONTACTS' || raw === 'NOBODY' ? raw : fallback;
}

function parseIdList(raw: unknown): string[] {
  if (!Array.isArray(raw)) return [];
  const out: string[] = [];
  for (const item of raw) {
    if (typeof item !== 'string') continue;
    const id = normalizePeerId(item);
    if (id && !out.includes(id)) out.push(id);
  }
  return out;
}

function parseState(raw: unknown): PrivacyPolicyState {
  const base = defaultState();
  if (!raw || typeof raw !== 'object') return base;
  const obj = raw as Record<string, unknown>;
  const rulesRaw = obj.rules && typeof obj.rules === 'object' ? (obj.rules as Record<string, unknown>) : {};
  for (const key of RULE_KEYS) {
    const item = rulesRaw[key] ?? rulesRaw[PRIVACY_RULE_DB_KEYS[key]];
    if (!item || typeof item !== 'object') continue;
    const rec = item as Record<string, unknown>;
    base.rules[key] = {
      audience: parseAudience(rec.audience, 'EVERYBODY'),
      alwaysAllow: parseIdList(rec.alwaysAllow),
      alwaysDeny: parseIdList(rec.alwaysDeny),
    };
  }
  if (typeof obj.hideReadTime === 'boolean') base.hideReadTime = obj.hideReadTime;
  if (typeof obj.readReceiptsEnabled === 'boolean') base.readReceiptsEnabled = obj.readReceiptsEnabled;
  base.callsP2pAudience = parseAudience(obj.callsP2pAudience, 'CONTACTS');
  if (typeof obj.inactivityMonths === 'number' && Number.isFinite(obj.inactivityMonths)) {
    base.inactivityMonths = Math.min(24, Math.max(1, Math.round(obj.inactivityMonths)));
  }
  return base;
}

class PrivacyPolicyStoreImpl {
  private state: PrivacyPolicyState = parseState(kvStore.getJson<unknown>(KEY_POLICY, null));
  private listeners = new Set<Listener>();

  current(): PrivacyPolicyState {
    return this.state;
  }

  ruleOf(key: PrivacyRuleKey): PrivacyRuleConfig {
    return this.state.rules[key] ?? defaultRule();
  }

  subscribe(fn: Listener): () => void {
    this.listeners.add(fn);
    return () => this.listeners.delete(fn);
  }

  reload(): void {
    this.state = parseState(kvStore.getJson<unknown>(KEY_POLICY, null));
    this.emit();
  }

  updateRule(
    key: PrivacyRuleKey,
    audience: PrivacyAudience,
    alwaysAllow: string[],
    alwaysDeny: string[],
    hideReadTime?: boolean,
    callsP2pAudience?: PrivacyAudience,
  ): void {
    this.state = {
      ...this.state,
      hideReadTime: hideReadTime ?? this.state.hideReadTime,
      callsP2pAudience: callsP2pAudience ?? this.state.callsP2pAudience,
      rules: {
        ...this.state.rules,
        [key]: {
          audience,
          alwaysAllow: parseIdList(alwaysAllow),
          alwaysDeny: parseIdList(alwaysDeny),
        },
      },
    };
    this.persist();
  }

  updateReadReceiptsEnabled(enabled: boolean): void {
    this.state = { ...this.state, readReceiptsEnabled: enabled };
    this.persist();
  }

  updateInactivityMonths(months: number): void {
    this.state = { ...this.state, inactivityMonths: Math.min(24, Math.max(1, Math.round(months))) };
    this.persist();
  }

  isPeerInContacts(peerPublicId: string): boolean {
    const pid = normalizePeerId(peerPublicId);
    if (!pid) return false;
    return contactsStore.getAll().some((c) => {
      const ids = [c.fingerprint, c.id].map(normalizePeerId);
      return ids.includes(pid);
    });
  }

  isAllowedForPeer(key: PrivacyRuleKey, peerPublicId: string, isPeerInContacts = this.isPeerInContacts(peerPublicId)): boolean {
    const cfg = this.ruleOf(key);
    const pid = normalizePeerId(peerPublicId);
    if (pid) {
      if (cfg.alwaysDeny.includes(pid)) return false;
      if (cfg.alwaysAllow.includes(pid)) return true;
    }
    if (cfg.audience === 'EVERYBODY') return true;
    if (cfg.audience === 'CONTACTS') return isPeerInContacts;
    return false;
  }

  shouldDeclineIncomingCall(peerPublicId: string): boolean {
    return !this.isAllowedForPeer('CALLS', peerPublicId);
  }

  shouldDeclineIncomingVoice(peerPublicId: string): boolean {
    return !this.isAllowedForPeer('VOICE_MESSAGES', peerPublicId);
  }

  shouldDeclineIncomingVideo(peerPublicId: string): boolean {
    return !this.isAllowedForPeer('VIDEO_MESSAGES', peerPublicId);
  }

  shouldStripFromServerPassport(key: PrivacyRuleKey): boolean {
    return this.ruleOf(key).audience === 'NOBODY';
  }

  exportSyncJson(): string {
    const rules: Record<string, unknown> = {};
    for (const key of RULE_KEYS) {
      const cfg = this.ruleOf(key);
      rules[PRIVACY_RULE_DB_KEYS[key]] = {
        audience: cfg.audience,
        alwaysAllow: cfg.alwaysAllow,
        alwaysDeny: cfg.alwaysDeny,
      };
    }
    return JSON.stringify({
      rules,
      readReceiptsEnabled: this.state.readReceiptsEnabled,
      inactivityMonths: this.state.inactivityMonths,
      hideReadTime: this.state.hideReadTime,
      callsP2pAudience: this.state.callsP2pAudience,
    });
  }

  applyRemoteFullPolicyJson(rawJson: string): void {
    const clean = rawJson.trim();
    if (!clean) return;
    try {
      this.state = parseState(JSON.parse(clean) as unknown);
      this.persist();
    } catch {
      // ignore malformed remote policy
    }
  }

  applyRemoteSelfPrivacy(flags: {
    hideLastSeen?: boolean;
    hideAvatar?: boolean;
    hideBio?: boolean;
    hideBirthday?: boolean;
    allowVoice?: boolean;
    allowVideo?: boolean;
    allowCalls?: boolean;
    allowTyping?: boolean;
  }): void {
    const next = { ...this.state, rules: { ...this.state.rules } };
    const applyFlag = (key: PrivacyRuleKey, hidden: boolean) => {
      const prev = next.rules[key] ?? defaultRule();
      const audience: PrivacyAudience = hidden ? 'NOBODY' : prev.audience === 'NOBODY' ? 'EVERYBODY' : prev.audience;
      next.rules[key] = { ...prev, audience };
    };
    if (flags.hideLastSeen !== undefined) applyFlag('LAST_SEEN', flags.hideLastSeen);
    if (flags.hideAvatar !== undefined) applyFlag('PROFILE_PHOTOS', flags.hideAvatar);
    if (flags.hideBio !== undefined) applyFlag('BIO', flags.hideBio);
    if (flags.hideBirthday !== undefined) applyFlag('BIRTHDAY', flags.hideBirthday);
    if (flags.allowVoice !== undefined) applyFlag('VOICE_MESSAGES', !flags.allowVoice);
    if (flags.allowVideo !== undefined) applyFlag('VIDEO_MESSAGES', !flags.allowVideo);
    if (flags.allowCalls !== undefined) applyFlag('CALLS', !flags.allowCalls);
    if (flags.allowTyping !== undefined) applyFlag('TYPING', !flags.allowTyping);
    this.state = next;
    this.persist();
  }

  private persist(): void {
    kvStore.setJson(KEY_POLICY, this.state);
    this.emit();
  }

  private emit(): void {
    for (const fn of this.listeners) fn();
  }
}

export const privacyPolicyStore = new PrivacyPolicyStoreImpl();
