import { i18nStore } from '../../../../core/i18n/i18nStore';
import { el } from '../../../../core/ui/dom';
import { showToast } from '../../../../core/ui/toast';
import { contactsStore } from '../../../contacts/ContactsStore';
import { GroupRemoteApi } from '../data/GroupRemoteApi';
import { groupStore } from '../GroupChatSession';

export function openGroupCreateOverlay(onOpenChat: (chatId: string) => void): void {
  const ru = i18nStore.language === 'ru';
  const overlay = el('div', { class: 'ag-modal-overlay' });
  const titleIn = el('input', {
    class: 'ag-input',
    placeholder: ru ? 'Название группы' : 'Group name',
  }) as HTMLInputElement;
  const inviteIn = el('input', {
    class: 'ag-input',
    placeholder: ru ? 'Код приглашения' : 'Invite code',
  }) as HTMLInputElement;
  const selected = new Set<string>();
  const list = el('div', { class: 'ag-settings-group' });
  for (const c of contactsStore.getAll()) {
    const pid = (c.fingerprint || c.id).trim().toLowerCase();
    if (!/^[0-9a-f]{32,64}$/.test(pid)) continue;
    list.appendChild(
      el(
        'button',
        {
          class: 'ag-settings-row',
          type: 'button',
          onClick: (e: Event) => {
            if (selected.has(pid)) selected.delete(pid);
            else selected.add(pid);
            (e.currentTarget as HTMLElement).classList.toggle('is-active', selected.has(pid));
          },
        },
        el('span', { class: 'ag-settings-row__label' }, c.name),
      ),
    );
  }

  overlay.appendChild(
    el(
      'div',
      { class: 'ag-card ag-settings-card', style: 'max-width:420px;width:92vw;' },
      el('div', { class: 'ag-section-label' }, ru ? 'Новая группа' : 'New group'),
      titleIn,
      list,
      el(
        'button',
        {
          class: 'ag-pill-btn ag-pill-btn--primary',
          type: 'button',
          onClick: () => {
            void (async () => {
              try {
                const snap = await GroupRemoteApi.createGroup(titleIn.value, [...selected]);
                groupStore.upsert(snap);
                overlay.remove();
                onOpenChat(`group_${snap.groupId}`);
              } catch (err) {
                showToast(err instanceof Error ? err.message : ru ? 'Не удалось создать группу' : 'Failed to create group');
              }
            })();
          },
        },
        ru ? 'Создать' : 'Create',
      ),
      el('div', { class: 'ag-section-label' }, ru ? 'Войти по приглашению' : 'Join with invite'),
      inviteIn,
      el(
        'button',
        {
          class: 'ag-pill-btn ag-pill-btn--secondary',
          type: 'button',
          onClick: () => {
            void (async () => {
              try {
                const snap = await GroupRemoteApi.joinByInvite(inviteIn.value);
                groupStore.upsert(snap);
                overlay.remove();
                onOpenChat(`group_${snap.groupId}`);
              } catch (err) {
                showToast(err instanceof Error ? err.message : ru ? 'Не удалось войти' : 'Failed to join');
              }
            })();
          },
        },
        ru ? 'Войти' : 'Join',
      ),
      el(
        'button',
        { class: 'ag-pill-btn ag-pill-btn--ghost', type: 'button', onClick: () => overlay.remove() },
        ru ? 'Закрыть' : 'Close',
      ),
    ),
  );
  overlay.addEventListener('click', (e) => {
    if (e.target === overlay) overlay.remove();
  });
  document.body.appendChild(overlay);
}
