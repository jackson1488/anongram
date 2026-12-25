import { i18nStore } from '../../../core/i18n/i18nStore';
import { clear, el } from '../../../core/ui/dom';
import { blockedUsersStore } from '../../chats/user_profile/data/BlockedUsersStore';
import { chatStore } from '../../chats/chatStore';

export function createBlockedUsersScreen(): HTMLElement {
  const root = el('div', { class: 'ag-settings-content' });
  const render = () => {
    clear(root);
    const ru = i18nStore.language === 'ru';
    const ids = [...blockedUsersStore.getBlockedIds()];
    const card = el(
      'div',
      { class: 'ag-card ag-settings-card' },
      el('div', { class: 'ag-section-label' }, ru ? 'Заблокированные' : 'Blocked users'),
    );
    if (ids.length === 0) {
      card.appendChild(
        el('div', { style: 'font-size:13px;color:var(--ag-text-secondary);' }, ru ? 'Список пуст' : 'No blocked users'),
      );
    } else {
      for (const id of ids) {
        const title = chatStore.getThread(id)?.title ?? id.slice(0, 10);
        card.appendChild(
          el(
            'div',
            { class: 'ag-settings-row' },
            el('span', { class: 'ag-settings-row__label' }, title),
            el(
              'button',
              {
                class: 'ag-chip',
                type: 'button',
                onClick: () => blockedUsersStore.unblock(id),
              },
              ru ? 'Разблокировать' : 'Unblock',
            ),
          ),
        );
      }
    }
    root.appendChild(card);
  };
  const unsub = blockedUsersStore.subscribe(render);
  render();
  (root as unknown as { __cleanup?: () => void }).__cleanup = unsub;
  return root;
}
