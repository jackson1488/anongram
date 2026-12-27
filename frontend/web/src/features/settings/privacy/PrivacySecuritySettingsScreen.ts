import { i18nStore } from '../../../core/i18n/i18nStore';
import { clear, el } from '../../../core/ui/dom';
import { icons } from '../../../core/ui/icons';
import { openDialog } from '../../../core/ui/components';
import { showToast } from '../../../core/ui/toast';
import { blockedUsersStore } from '../../chats/user_profile/data/BlockedUsersStore';
import { devicePolicy, denyIf } from '../devices/remote/data/devicePolicy';
import { localDevicePermissionsStore } from '../devices/remote/data/LocalDevicePermissionsStore';
import type { SettingsRoute } from '../navigation/SettingsRoute';
import { privacyPolicyStore, type PrivacyRuleKey } from './data/PrivacyPolicyStore';
import { audienceLabel, PrivacyI18n } from './i18n/PrivacyI18n';
import { publishInactivityTtl, publishPrivacySync } from './privacyActions';

const RULE_ROUTES: Record<PrivacyRuleKey, SettingsRoute> = {
  LAST_SEEN: 'privacyLastSeen',
  TYPING: 'privacyTyping',
  PROFILE_PHOTOS: 'privacyProfilePhotos',
  CALLS: 'privacyCalls',
  VOICE_MESSAGES: 'privacyVoice',
  VIDEO_MESSAGES: 'privacyVideo',
  BIRTHDAY: 'privacyBirthday',
  BIO: 'privacyBio',
  INVITES: 'privacyInvites',
};

function privacyRow(label: string, value: string, onClick: () => void, disabled = false): HTMLElement {
  return el(
    'button',
    {
      class: 'ag-privacy-row',
      type: 'button',
      disabled,
      onClick,
    },
    el('span', { class: 'ag-privacy-row__label' }, label),
    el('span', { class: 'ag-privacy-row__value' }, value),
  );
}

export function createPrivacySecuritySettingsScreen(onNavigate?: (route: SettingsRoute) => void): HTMLElement {
  const root = el('div', { class: 'ag-settings-content ag-privacy-screen' });
  privacyPolicyStore.reload();

  const render = () => {
    clear(root);
    const s = PrivacyI18n.current;
    const policy = privacyPolicyStore.current();
    const canEdit = devicePolicy().canEditPrivacy;
    const blockedCount = blockedUsersStore.getBlockedIds().size;

    if (!canEdit) {
      root.appendChild(
        el(
          'div',
          { class: 'ag-privacy-lock' },
          icons.lock(18),
          el('span', null, s.restrictedBanner),
        ),
      );
    }

    root.appendChild(
      el(
        'div',
        { class: 'ag-card ag-privacy-card' },
        privacyRow(s.blockedUsersTitle, s.blockedUsersCount(blockedCount), () => onNavigate?.('blockedUsers')),
      ),
    );

    const openRule = (key: PrivacyRuleKey) => {
      if (denyIf('canEditPrivacy', canEdit)) return;
      onNavigate?.(RULE_ROUTES[key]);
    };

    root.appendChild(
      el(
        'div',
        { class: 'ag-card ag-privacy-card' },
        el('div', { class: 'ag-privacy-card__header' }, s.sectionPrivacy),
        privacyRow(s.lastSeen, audienceLabel(policy.rules.LAST_SEEN.audience, s), () => openRule('LAST_SEEN'), !canEdit),
        privacyRow(s.typingStatus, audienceLabel(policy.rules.TYPING.audience, s), () => openRule('TYPING'), !canEdit),
        privacyRow(s.profilePhotos, audienceLabel(policy.rules.PROFILE_PHOTOS.audience, s), () => openRule('PROFILE_PHOTOS'), !canEdit),
        privacyRow(s.forwarding, s.forwardingAlwaysAnonymous, () => showToast(s.forwardingAlwaysAnonymous)),
        privacyRow(s.calls, audienceLabel(policy.rules.CALLS.audience, s), () => openRule('CALLS'), !canEdit),
        privacyRow(s.voiceMessages, audienceLabel(policy.rules.VOICE_MESSAGES.audience, s), () => openRule('VOICE_MESSAGES'), !canEdit),
        privacyRow(s.videoMessages, audienceLabel(policy.rules.VIDEO_MESSAGES.audience, s), () => openRule('VIDEO_MESSAGES'), !canEdit),
        privacyRow(s.birthday, audienceLabel(policy.rules.BIRTHDAY.audience, s), () => openRule('BIRTHDAY'), !canEdit),
        privacyRow(s.bio, audienceLabel(policy.rules.BIO.audience, s), () => openRule('BIO'), !canEdit),
        privacyRow(s.invites, audienceLabel(policy.rules.INVITES.audience, s), () => openRule('INVITES'), !canEdit),
      ),
    );
    root.appendChild(el('div', { class: 'ag-privacy-footer' }, s.zeroKnowledgeFooter));

    const receiptsSwitch = el('div', {
      class: `ag-switch ${policy.readReceiptsEnabled ? 'is-on' : ''}`,
    }, el('div', { class: 'ag-switch__thumb' }));
    root.appendChild(
      el(
        'div',
        { class: 'ag-card ag-privacy-card' },
        el(
          'button',
          {
            class: 'ag-privacy-row',
            type: 'button',
            disabled: !canEdit,
            onClick: () => {
              if (denyIf('canEditPrivacy', canEdit)) return;
              privacyPolicyStore.updateReadReceiptsEnabled(!privacyPolicyStore.current().readReceiptsEnabled);
              publishPrivacySync();
              render();
            },
          },
          el('span', { class: 'ag-privacy-row__label ag-privacy-row__label--accent' }, s.readStatusTitle),
          receiptsSwitch,
        ),
      ),
    );
    root.appendChild(el('div', { class: 'ag-privacy-footer' }, s.readStatusSubtitle));

    root.appendChild(
      el(
        'div',
        { class: 'ag-card ag-privacy-card' },
        el('div', { class: 'ag-privacy-card__header ag-privacy-card__header--danger' }, s.sectionDeleteAccount),
        privacyRow(s.ifAwayFor, s.monthsFormat(policy.inactivityMonths), () => {
          if (denyIf('canEditPrivacy', canEdit)) return;
          openInactivityDialog(render);
        }, !canEdit),
      ),
    );
    root.appendChild(el('div', { class: 'ag-privacy-footer' }, s.deleteAccountFooter));
  };

  const unsubPolicy = privacyPolicyStore.subscribe(render);
  const unsubBlocked = blockedUsersStore.subscribe(render);
  const unsubPerms = localDevicePermissionsStore.subscribe(render);
  const unsubLang = i18nStore.subscribe(render);
  render();
  (root as unknown as { __cleanup?: () => void }).__cleanup = () => {
    unsubPolicy();
    unsubBlocked();
    unsubPerms();
    unsubLang();
  };
  return root;
}

function openInactivityDialog(onSaved: () => void): void {
  const s = PrivacyI18n.current;
  const current = privacyPolicyStore.current().inactivityMonths;
  const list = el('div', { class: 'ag-privacy-choice-list' });
  const handle = openDialog({
    title: s.ifAwayFor,
    content: list,
    confirmLabel: s.done,
    cancelLabel: null,
  });
  for (const months of [1, 3, 6, 12]) {
    list.appendChild(
      el(
        'button',
        {
          class: `ag-privacy-choice ${current === months ? 'is-active' : ''}`,
          type: 'button',
          onClick: () => {
            privacyPolicyStore.updateInactivityMonths(months);
            publishPrivacySync();
            void publishInactivityTtl(months);
            handle.close();
            onSaved();
          },
        },
        el('span', { class: `ag-privacy-radio ${current === months ? 'is-on' : ''}` }),
        s.monthsFormat(months),
      ),
    );
  }
}
