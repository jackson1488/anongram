import { i18nStore } from '../../../core/i18n/i18nStore';
import { clear, el } from '../../../core/ui/dom';
import { icons, tgIcons } from '../../../core/ui/icons';
import { openDialog } from '../../../core/ui/components';
import { showToast } from '../../../core/ui/toast';
import { blockedUsersStore } from '../../chats/user_profile/data/BlockedUsersStore';
import { chatStore } from '../../chats/chatStore';
import { contactsStore } from '../../contacts/ContactsStore';
import { denyIf, devicePolicy } from '../devices/remote/data/devicePolicy';
import { localDevicePermissionsStore } from '../devices/remote/data/LocalDevicePermissionsStore';
import { normalizePeerId } from './data/PrivacyPolicyStore';
import { PrivacyI18n } from './i18n/PrivacyI18n';

interface BlockCandidate {
  peerId: string;
  title: string;
  subtitle: string;
}

function contactPeerId(fingerprint: string, id: string): string {
  const fp = normalizePeerId(fingerprint);
  if (/^[0-9a-f]{16,}$/.test(fp)) return fp;
  return normalizePeerId(id);
}

function displayForPeer(peerId: string): BlockCandidate {
  const pid = normalizePeerId(peerId);
  const contact = contactsStore.getAll().find((c) => contactPeerId(c.fingerprint, c.id) === pid || normalizePeerId(c.id) === pid);
  const thread = chatStore.getThread(pid);
  const title = contact?.name?.trim() || thread?.title?.trim() || `Anon ${pid.slice(0, 6).toUpperCase()}`;
  const subtitle = contact?.handle?.trim()
    ? `@${contact.handle.replace(/^@/, '')}`
    : `ID: ${pid.slice(0, 8)}…${pid.slice(-6)}`;
  return { peerId: pid, title, subtitle };
}

function collectCandidates(blocked: ReadonlySet<string>): BlockCandidate[] {
  const map = new Map<string, BlockCandidate>();
  for (const contact of contactsStore.getAll()) {
    const pid = contactPeerId(contact.fingerprint, contact.id);
    if (pid.length < 8 || blocked.has(pid)) continue;
    map.set(pid, displayForPeer(pid));
  }
  for (const thread of chatStore.threads) {
    if (thread.isSavedMessages || thread.isOtpBurn || thread.id.startsWith('group_') || thread.id.startsWith('otp_')) continue;
    const pid = normalizePeerId(thread.id);
    if (!pid || blocked.has(pid) || map.has(pid)) continue;
    map.set(pid, displayForPeer(pid));
  }
  return [...map.values()].sort((a, b) => a.title.localeCompare(b.title));
}

export function createBlockedUsersScreen(): HTMLElement {
  const root = el('div', { class: 'ag-settings-content ag-privacy-screen' });

  const render = () => {
    clear(root);
    const s = PrivacyI18n.current;
    const canEdit = devicePolicy().canEditPrivacy;
    const ids = [...blockedUsersStore.getBlockedIds()].map(normalizePeerId).filter(Boolean);

    if (!canEdit) {
      root.appendChild(
        el('div', { class: 'ag-privacy-lock' }, icons.lock(18), el('span', null, s.restrictedBanner)),
      );
    } else {
      root.appendChild(
        el(
          'button',
          {
            class: 'ag-privacy-block-btn',
            type: 'button',
            onClick: () => openBlockPicker(render),
          },
          tgIcons.userPlus(18),
          el('span', null, s.blockUserAction),
        ),
      );
    }

    if (ids.length === 0) {
      root.appendChild(
        el(
          'div',
          { class: 'ag-card ag-privacy-empty' },
          el('div', { class: 'ag-privacy-empty__icon' }, tgIcons.ban(24)),
          el('div', { class: 'ag-privacy-empty__title' }, s.blockedUsersEmptyTitle),
          el('div', { class: 'ag-privacy-empty__sub' }, s.blockedUsersEmptySubtitle),
        ),
      );
    } else {
      const card = el('div', { class: 'ag-card ag-privacy-card' });
      ids.sort().forEach((id) => {
        const entry = displayForPeer(id);
        card.appendChild(
          el(
            'div',
            { class: 'ag-privacy-blocked-row' },
            el('div', { class: 'ag-privacy-blocked-row__avatar' }, entry.title.slice(0, 1).toUpperCase()),
            el(
              'div',
              { class: 'ag-privacy-blocked-row__meta' },
              el('div', { class: 'ag-privacy-blocked-row__title' }, entry.title),
              el('div', { class: 'ag-privacy-blocked-row__sub' }, entry.subtitle),
            ),
            canEdit
              ? el(
                  'button',
                  {
                    class: 'ag-privacy-unblock',
                    type: 'button',
                    onClick: () => {
                      if (denyIf('canEditPrivacy', devicePolicy().canEditPrivacy)) return;
                      blockedUsersStore.unblock(entry.peerId);
                      showToast(s.userUnblockedToast);
                    },
                  },
                  s.unblockAction,
                )
              : null,
          ),
        );
      });
      root.appendChild(card);
    }

    root.appendChild(el('div', { class: 'ag-privacy-footer' }, s.blockedUsersFooter));
  };

  const unsubBlocked = blockedUsersStore.subscribe(render);
  const unsubPerms = localDevicePermissionsStore.subscribe(render);
  const unsubLang = i18nStore.subscribe(render);
  render();
  (root as unknown as { __cleanup?: () => void }).__cleanup = () => {
    unsubBlocked();
    unsubPerms();
    unsubLang();
  };
  return root;
}

function openBlockPicker(onBlocked: () => void): void {
  const s = PrivacyI18n.current;
  const blocked = blockedUsersStore.getBlockedIds();
  const candidates = collectCandidates(blocked);
  const wrap = el('div', { class: 'ag-privacy-picker' });
  const search = el('input', {
    class: 'ag-privacy-picker__search',
    type: 'search',
    placeholder: s.searchUsersPlaceholder,
  }) as HTMLInputElement;
  const list = el('div', { class: 'ag-privacy-picker__list' });
  wrap.appendChild(search);
  wrap.appendChild(list);

  const handle = openDialog({
    title: s.pickUserToBlockTitle,
    content: wrap,
    confirmLabel: s.done,
    cancelLabel: null,
  });

  const paint = () => {
    clear(list);
    const q = search.value.trim().toLowerCase();
    const filtered = candidates.filter(
      (item) => !q || item.title.toLowerCase().includes(q) || item.subtitle.toLowerCase().includes(q) || item.peerId.includes(q),
    );
    if (filtered.length === 0) {
      list.appendChild(el('div', { class: 'ag-privacy-footer' }, s.noUsersToBlockHint));
      return;
    }
    for (const item of filtered) {
      list.appendChild(
        el(
          'button',
          {
            class: 'ag-privacy-picker__row',
            type: 'button',
            onClick: () => {
              if (denyIf('canEditPrivacy', devicePolicy().canEditPrivacy)) return;
              blockedUsersStore.block(item.peerId);
              showToast(s.userBlockedToast);
              handle.close();
              onBlocked();
            },
          },
          el('div', { class: 'ag-privacy-blocked-row__avatar' }, item.title.slice(0, 1).toUpperCase()),
          el(
            'div',
            { class: 'ag-privacy-blocked-row__meta' },
            el('div', { class: 'ag-privacy-blocked-row__title' }, item.title),
            el('div', { class: 'ag-privacy-blocked-row__sub' }, item.subtitle),
          ),
        ),
      );
    }
  };
  search.addEventListener('input', paint);
  paint();
}
