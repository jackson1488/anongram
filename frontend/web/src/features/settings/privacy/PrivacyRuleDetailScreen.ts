import { i18nStore } from '../../../core/i18n/i18nStore';
import { clear, el } from '../../../core/ui/dom';
import { openDialog } from '../../../core/ui/components';
import { showToast } from '../../../core/ui/toast';
import { contactsStore } from '../../contacts/ContactsStore';
import { denyIf, devicePolicy } from '../devices/remote/data/devicePolicy';
import type { SettingsRoute } from '../navigation/SettingsRoute';
import {
  normalizePeerId,
  privacyPolicyStore,
  type PrivacyAudience,
  type PrivacyRuleKey,
} from './data/PrivacyPolicyStore';
import { audienceLabel, PrivacyI18n, ruleTitle } from './i18n/PrivacyI18n';
import { publishPrivacySync, stripPassportFieldIfNobody } from './privacyActions';

const ROUTE_TO_RULE: Partial<Record<SettingsRoute, PrivacyRuleKey>> = {
  privacyLastSeen: 'LAST_SEEN',
  privacyTyping: 'TYPING',
  privacyProfilePhotos: 'PROFILE_PHOTOS',
  privacyCalls: 'CALLS',
  privacyVoice: 'VOICE_MESSAGES',
  privacyVideo: 'VIDEO_MESSAGES',
  privacyBirthday: 'BIRTHDAY',
  privacyBio: 'BIO',
  privacyInvites: 'INVITES',
};

export function privacyRuleFromRoute(route: SettingsRoute): PrivacyRuleKey | null {
  return ROUTE_TO_RULE[route] ?? null;
}

export function createPrivacyRuleDetailScreen(route: SettingsRoute, onSaved: () => void): HTMLElement {
  const ruleKey = privacyRuleFromRoute(route) ?? 'LAST_SEEN';
  const root = el('div', { class: 'ag-settings-content ag-privacy-screen' });
  const initial = privacyPolicyStore.ruleOf(ruleKey);
  let selectedAudience: PrivacyAudience = initial.audience;
  let alwaysAllow = [...initial.alwaysAllow];
  let alwaysDeny = [...initial.alwaysDeny];
  let hideReadTime = privacyPolicyStore.current().hideReadTime;
  let callsP2p = privacyPolicyStore.current().callsP2pAudience;

  const save = () => {
    if (denyIf('canEditPrivacy', devicePolicy().canEditPrivacy)) return;
    privacyPolicyStore.updateRule(
      ruleKey,
      selectedAudience,
      alwaysAllow,
      alwaysDeny,
      ruleKey === 'LAST_SEEN' ? hideReadTime : undefined,
      ruleKey === 'CALLS' ? callsP2p : undefined,
    );
    publishPrivacySync();
    void stripPassportFieldIfNobody(ruleKey);
    showToast(PrivacyI18n.current.savedBanner);
    onSaved();
  };

  (root as unknown as { __privacySave?: () => void }).__privacySave = save;

  const render = () => {
    clear(root);
    const s = PrivacyI18n.current;
    const isVisibility = ruleKey === 'LAST_SEEN' || ruleKey === 'TYPING' || ruleKey === 'PROFILE_PHOTOS' || ruleKey === 'BIRTHDAY' || ruleKey === 'BIO';
    const question =
      ruleKey === 'LAST_SEEN' ? s.questionLastSeen
        : ruleKey === 'TYPING' ? s.questionTyping
          : ruleKey === 'PROFILE_PHOTOS' ? s.questionProfilePhotos
            : ruleKey === 'CALLS' ? s.questionCalls
              : ruleKey === 'VOICE_MESSAGES' ? s.questionVoiceMessages
                : ruleKey === 'VIDEO_MESSAGES' ? s.questionVideoMessages
                  : ruleKey === 'BIRTHDAY' ? s.questionBirthday
                    : ruleKey === 'BIO' ? s.questionBio
                      : s.questionInvites;
    const description =
      ruleKey === 'LAST_SEEN' ? s.descLastSeen
        : ruleKey === 'TYPING' ? s.descTyping
          : ruleKey === 'PROFILE_PHOTOS' ? s.descProfilePhotos
            : ruleKey === 'CALLS' ? s.descCalls
              : ruleKey === 'VOICE_MESSAGES' ? s.descVoiceMessages
                : ruleKey === 'VIDEO_MESSAGES' ? s.descVideoMessages
                  : ruleKey === 'BIRTHDAY' ? s.descBirthday
                    : ruleKey === 'BIO' ? s.descBio
                      : s.descInvites;

    const audienceCard = el('div', { class: 'ag-card ag-privacy-card' }, el('div', { class: 'ag-privacy-card__header' }, question));
    (['EVERYBODY', 'CONTACTS', 'NOBODY'] as PrivacyAudience[]).forEach((aud) => {
      audienceCard.appendChild(
        el(
          'button',
          {
            class: 'ag-privacy-row',
            type: 'button',
            onClick: () => {
              selectedAudience = aud;
              render();
            },
          },
          el('span', { class: 'ag-privacy-row__label' }, audienceLabel(aud, s)),
          el('span', { class: `ag-privacy-radio ${selectedAudience === aud ? 'is-on' : ''}` }),
        ),
      );
    });
    root.appendChild(audienceCard);
    root.appendChild(el('div', { class: 'ag-privacy-footer' }, description));

    const exceptions = el('div', { class: 'ag-card ag-privacy-card' }, el('div', { class: 'ag-privacy-card__header' }, s.addExceptions));
    if (selectedAudience !== 'EVERYBODY') {
      exceptions.appendChild(
        el(
          'button',
          {
            class: 'ag-privacy-row',
            type: 'button',
            onClick: () => openExceptionPicker('ALLOW'),
          },
          el('span', { class: 'ag-privacy-row__label' }, isVisibility ? s.alwaysShow : s.alwaysAllow),
          el('span', { class: 'ag-privacy-row__value' }, alwaysAllow.length ? s.exceptionsCount(alwaysAllow.length) : s.addAction),
        ),
      );
    }
    if (selectedAudience !== 'NOBODY') {
      exceptions.appendChild(
        el(
          'button',
          {
            class: 'ag-privacy-row',
            type: 'button',
            onClick: () => openExceptionPicker('DENY'),
          },
          el('span', { class: 'ag-privacy-row__label' }, isVisibility ? s.alwaysHide : s.alwaysDeny),
          el('span', { class: 'ag-privacy-row__value' }, alwaysDeny.length ? s.exceptionsCount(alwaysDeny.length) : s.addAction),
        ),
      );
    }
    root.appendChild(exceptions);
    root.appendChild(el('div', { class: 'ag-privacy-footer' }, s.descExceptions));

    if (ruleKey === 'LAST_SEEN') {
      root.appendChild(
        el(
          'div',
          { class: 'ag-card ag-privacy-card' },
          el(
            'button',
            {
              class: 'ag-privacy-row',
              type: 'button',
              onClick: () => {
                hideReadTime = !hideReadTime;
                render();
              },
            },
            el('span', { class: 'ag-privacy-row__label' }, s.hideReadTimeTitle),
            el('div', { class: `ag-switch ${hideReadTime ? 'is-on' : ''}` }, el('div', { class: 'ag-switch__thumb' })),
          ),
        ),
      );
      root.appendChild(el('div', { class: 'ag-privacy-footer' }, s.hideReadTimeSubtitle));
    }

    if (ruleKey === 'CALLS') {
      root.appendChild(
        el(
          'div',
          { class: 'ag-card ag-privacy-card' },
          el('div', { class: 'ag-privacy-card__header' }, s.callsP2pSection),
          el(
            'button',
            {
              class: 'ag-privacy-row',
              type: 'button',
              onClick: () => openP2pDialog(),
            },
            el('span', { class: 'ag-privacy-row__label' }, s.usePeerToPeer),
            el('span', { class: 'ag-privacy-row__value' }, audienceLabel(callsP2p, s)),
          ),
        ),
      );
    }
  };

  const openExceptionPicker = (mode: 'ALLOW' | 'DENY') => {
    const s = PrivacyI18n.current;
    const contacts = contactsStore.getAll();
    const current = mode === 'ALLOW' ? alwaysAllow : alwaysDeny;
    const list = el('div', { class: 'ag-privacy-choice-list' });
    if (contacts.length === 0) {
      list.appendChild(el('div', { class: 'ag-privacy-footer' }, s.noContactsHint));
    } else {
      for (const contact of contacts) {
        const pid = normalizePeerId(contact.fingerprint || contact.id);
        const checked = current.includes(pid);
        list.appendChild(
          el(
            'button',
            {
              class: `ag-privacy-choice ${checked ? 'is-active' : ''}`,
              type: 'button',
              onClick: (e: Event) => {
                const btn = e.currentTarget as HTMLElement;
                const nowChecked = !btn.classList.contains('is-active');
                btn.classList.toggle('is-active', nowChecked);
                btn.querySelector('.ag-privacy-check')?.classList.toggle('is-on', nowChecked);
                if (mode === 'ALLOW') {
                  alwaysAllow = nowChecked ? [...alwaysAllow.filter((id) => id !== pid), pid] : alwaysAllow.filter((id) => id !== pid);
                  alwaysDeny = alwaysDeny.filter((id) => id !== pid);
                } else {
                  alwaysDeny = nowChecked ? [...alwaysDeny.filter((id) => id !== pid), pid] : alwaysDeny.filter((id) => id !== pid);
                  alwaysAllow = alwaysAllow.filter((id) => id !== pid);
                }
              },
            },
            el('span', { class: `ag-privacy-check ${checked ? 'is-on' : ''}` }),
            contact.name,
          ),
        );
      }
    }
    openDialog({
      title: s.pickContactsTitle,
      content: list,
      confirmLabel: s.done,
      cancelLabel: null,
      onConfirm: () => render(),
    });
  };

  const openP2pDialog = () => {
    const s = PrivacyI18n.current;
    const list = el('div', { class: 'ag-privacy-choice-list' });
    const handle = openDialog({
      title: s.usePeerToPeer,
      content: list,
      confirmLabel: s.done,
      cancelLabel: null,
    });
    (['EVERYBODY', 'CONTACTS', 'NOBODY'] as PrivacyAudience[]).forEach((aud) => {
      list.appendChild(
        el(
          'button',
          {
            class: `ag-privacy-choice ${callsP2p === aud ? 'is-active' : ''}`,
            type: 'button',
            onClick: () => {
              callsP2p = aud;
              handle.close();
              render();
            },
          },
          el('span', { class: `ag-privacy-radio ${callsP2p === aud ? 'is-on' : ''}` }),
          audienceLabel(aud, s),
        ),
      );
    });
  };

  const unsubLang = i18nStore.subscribe(render);
  render();
  (root as unknown as { __cleanup?: () => void; __privacyTitle?: () => string }).__cleanup = unsubLang;
  (root as unknown as { __privacyTitle?: () => string }).__privacyTitle = () => ruleTitle(ruleKey);
  return root;
}
