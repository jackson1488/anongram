import { i18nStore } from '../../core/i18n/i18nStore';
import { clear, el } from '../../core/ui/dom';
import { icons } from '../../core/ui/icons';
import { showToast } from '../../core/ui/toast';
import { AuthRemoteApi } from '../auth/api/AuthRemoteApi';
import { chatStore } from '../chats/chatStore';
import { openQrHubOverlay } from '../qr/QrHubOverlay';
import { createContactDetailsView } from './ContactDetailsModal';
import { contactMonogram, contactsStore, type Contact } from './ContactsStore';
import { createNewContactView } from './NewContactScreen';
import { contactsT } from './i18n';
import './contacts.css';

type ModalMode =
  | { type: 'list' }
  | { type: 'new' }
  | { type: 'edit'; contact: Contact }
  | { type: 'details'; contact: Contact };

interface DirectoryHit {
  publicId: string;
  displayName: string;
  handle: string;
}

function parseDirectoryHits(raw: Array<Record<string, unknown>>): DirectoryHit[] {
  const hits: DirectoryHit[] = [];
  for (const item of raw) {
    const publicId = typeof item.publicId === 'string' ? item.publicId.trim() : '';
    if (!publicId) continue;
    const rawHandle =
      typeof item.handle === 'string' && item.handle.trim() && item.handle.trim().toLowerCase() !== 'null'
        ? item.handle.trim()
        : '';
    const handle = rawHandle ? (rawHandle.startsWith('@') ? rawHandle : `@${rawHandle}`) : '';
    const rawName = typeof item.displayName === 'string' ? item.displayName.trim() : '';
    const displayName = rawName || (handle ? handle.replace(/^@+/, '') : publicId.slice(0, 12));
    hits.push({ publicId, displayName, handle });
  }
  return hits;
}

export function openContactsOverlay(onOpenChat: (chatId: string) => void): void {
  const overlay = el('div', {
    class: 'ag-modal-overlay',
    onClick: (e: Event) => {
      if (e.target === overlay) closeOverlay();
    },
  });

  let query = '';
  let mode: ModalMode = { type: 'list' };
  let directoryResults: DirectoryHit[] = [];
  let directoryLoading = false;
  let directoryError = false;
  let searchTimer: number | null = null;
  let searchSeq = 0;
  const box = el('div', { class: 'ag-card ag-contacts-modal' });
  overlay.appendChild(box);

  let unsubContacts: (() => void) | null = null;
  let unsubI18n: (() => void) | null = null;

  const closeOverlay = () => {
    if (searchTimer !== null) {
      window.clearTimeout(searchTimer);
      searchTimer = null;
    }
    searchSeq += 1;
    unsubContacts?.();
    unsubI18n?.();
    overlay.remove();
  };

  const openChatForContact = (c: Contact, isOtp: boolean) => {
    const id = isOtp
      ? chatStore.ensureChat(`otp_${c.id}`, `${c.name} (OTP)`, '🔥', c.color, true)
      : chatStore.ensureChat(c.id, c.name, c.emoji || contactMonogram(c.name), c.color, false);
    closeOverlay();
    onOpenChat(id);
  };

  const openChatForDirectoryUser = (hit: DirectoryHit) => {
    const existing = chatStore.getThread(hit.publicId);
    if (existing?.isArchived) {
      chatStore.toggleArchive(existing.id);
    }
    const id = chatStore.ensureChat(
      hit.publicId,
      hit.displayName,
      contactMonogram(hit.displayName),
      '#6366F1',
      false,
    );
    closeOverlay();
    onOpenChat(id);
  };

  const render = () => {
    clear(box);
    const s = contactsT();

    if (mode.type === 'new') {
      box.appendChild(
        createNewContactView({
          onBack: () => {
            mode = { type: 'list' };
            render();
          },
          onSubmit: (input) => {
            contactsStore.addContact(input);
            showToast(s.createdToast);
            mode = { type: 'list' };
            render();
          },
        }),
      );
      return;
    }

    if (mode.type === 'edit') {
      const target = mode.contact;
      box.appendChild(
        createNewContactView({
          existing: target,
          onBack: () => {
            const latest = contactsStore.getById(target.id) ?? target;
            mode = { type: 'details', contact: latest };
            render();
          },
          onSubmit: (input) => {
            const updated = contactsStore.updateContact(target.id, input);
            showToast(s.updatedToast);
            mode = updated ? { type: 'details', contact: updated } : { type: 'list' };
            render();
          },
        }),
      );
      return;
    }

    if (mode.type === 'details') {
      const current = contactsStore.getById(mode.contact.id);
      if (!current) {
        mode = { type: 'list' };
        render();
        return;
      }
      box.appendChild(
        createContactDetailsView({
          contact: current,
          onBack: () => {
            mode = { type: 'list' };
            render();
          },
          onEdit: (c) => {
            mode = { type: 'edit', contact: c };
            render();
          },
          onOpenChat: openChatForContact,
          onDeleted: () => {
            mode = { type: 'list' };
            render();
          },
        }),
      );
      return;
    }

    // List mode (persistent search input)
    const list = el('div', { class: 'ag-contacts-list' });

    const renderList = () => {
      clear(list);
      const curStrings = contactsT();
      const items = contactsStore.search(query);
      const trimmedQuery = query.trim();
      const showDirectorySection = trimmedQuery.length >= 2;

      if (
        items.length === 0 &&
        (!showDirectorySection || (!directoryLoading && !directoryError && directoryResults.length === 0))
      ) {
        list.appendChild(
          el(
            'div',
            { style: 'text-align:center;padding:28px 12px;color:var(--ag-text-muted);font-size:13px;' },
            curStrings.emptyList,
          ),
        );
        return;
      }

      for (const c of items) {
        list.appendChild(
          el(
            'div',
            {
              class: 'ag-contact-row',
              onClick: () => {
                mode = { type: 'details', contact: c };
                render();
              },
            },
            el(
              'div',
              { class: 'ag-contact-avatar' },
              c.emoji || contactMonogram(c.name),
              c.isOnline ? el('span', { class: 'ag-contact-online-dot' }) : el('span', null),
            ),
            el(
              'div',
              { class: 'ag-contact-row__body' },
              el(
                'div',
                { class: 'ag-contact-row__name-wrap' },
                el('span', { class: 'ag-contact-row__name' }, c.name),
                c.isSasVerified ? el('span', { class: 'ag-contact-sas-badge' }, 'SAS') : el('span', null),
              ),
              el('div', { class: 'ag-contact-row__sub' }, `${c.fingerprint} • ${c.handle}`),
            ),
            el(
              'div',
              { class: 'ag-contact-row__actions' },
              el(
                'button',
                {
                  class: 'ag-chip',
                  onClick: (e: Event) => {
                    e.stopPropagation();
                    openChatForContact(c, false);
                  },
                },
                curStrings.chatBtn,
              ),
              el(
                'button',
                {
                  class: 'ag-chip',
                  title: curStrings.otpTooltip,
                  onClick: (e: Event) => {
                    e.stopPropagation();
                    openChatForContact(c, true);
                  },
                },
                icons.flame(13),
                curStrings.otpBtn,
              ),
            ),
          ),
        );
      }

      if (showDirectorySection && (directoryLoading || directoryError || directoryResults.length > 0)) {
        list.appendChild(el('div', { class: 'ag-contacts-section-title' }, curStrings.networkDirectoryTitle));

        if (directoryLoading) {
          list.appendChild(
            el(
              'div',
              { style: 'padding:10px 12px;color:var(--ag-text-muted);font-size:13px;' },
              curStrings.networkSearching,
            ),
          );
          return;
        }

        if (directoryError) {
          list.appendChild(
            el(
              'div',
              { style: 'padding:10px 12px;color:var(--ag-text-muted);font-size:13px;' },
              curStrings.networkSearchError,
            ),
          );
          return;
        }

        for (const hit of directoryResults) {
          const idPrefix = `${hit.publicId.slice(0, 12)}…`;
          const subText = hit.handle ? `${hit.handle} • ${idPrefix}` : idPrefix;
          list.appendChild(
            el(
              'div',
              {
                class: 'ag-contact-row',
                onClick: () => openChatForDirectoryUser(hit),
              },
              el('div', { class: 'ag-contact-avatar' }, contactMonogram(hit.displayName)),
              el(
                'div',
                { class: 'ag-contact-row__body' },
                el(
                  'div',
                  { class: 'ag-contact-row__name-wrap' },
                  el('span', { class: 'ag-contact-row__name' }, hit.displayName),
                ),
                el('div', { class: 'ag-contact-row__sub' }, subText),
              ),
              el(
                'div',
                { class: 'ag-contact-row__actions' },
                el(
                  'button',
                  {
                    class: 'ag-chip',
                    onClick: (e: Event) => {
                      e.stopPropagation();
                      openChatForDirectoryUser(hit);
                    },
                  },
                  curStrings.openDirectoryChat,
                ),
              ),
            ),
          );
        }
      }
    };

    const scheduleDirectorySearch = (rawQuery: string) => {
      if (searchTimer !== null) {
        window.clearTimeout(searchTimer);
        searchTimer = null;
      }
      const trimmed = rawQuery.trim();
      const seq = ++searchSeq;

      if (trimmed.length < 2) {
        directoryResults = [];
        directoryLoading = false;
        directoryError = false;
        renderList();
        return;
      }

      directoryLoading = true;
      directoryError = false;
      renderList();

      searchTimer = window.setTimeout(() => {
        searchTimer = null;
        void AuthRemoteApi.searchDirectory(trimmed)
          .then((raw) => {
            if (seq !== searchSeq) return;
            directoryResults = parseDirectoryHits(raw);
            directoryLoading = false;
            directoryError = false;
            renderList();
          })
          .catch(() => {
            if (seq !== searchSeq) return;
            directoryResults = [];
            directoryLoading = false;
            directoryError = true;
            renderList();
          });
      }, 350);
    };

    const searchInput = el('input', {
      type: 'text',
      placeholder: s.searchPlaceholder,
      value: query,
      onInput: (e: Event) => {
        query = (e.target as HTMLInputElement).value;
        scheduleDirectorySearch(query);
      },
    }) as HTMLInputElement;

    box.append(
      el(
        'div',
        { class: 'ag-contacts-head' },
        el('h3', { class: 'ag-contacts-head__title' }, s.title),
        el(
          'div',
          { style: 'display:flex;align-items:center;gap:6px;' },
          el(
            'button',
            {
              class: 'ag-pill-btn ag-pill-btn--primary',
              style: 'min-height:34px;padding:0 14px;font-size:13px;',
              onClick: () => {
                mode = { type: 'new' };
                render();
              },
            },
            s.newContact,
          ),
          el('button', { class: 'ag-icon-btn', onClick: closeOverlay }, icons.close(18)),
        ),
      ),
      el('div', { class: 'ag-search-pill' }, icons.search(16), searchInput),
      el(
        'div',
        { class: 'ag-contacts-actions-card' },
        el(
          'div',
          { class: 'ag-contacts-actions-card__meta' },
          el('strong', null, s.addNewCardTitle),
          el('span', null, s.addNewCardSub),
        ),
        el(
          'div',
          { class: 'ag-contacts-actions-card__btns' },
          el(
            'button',
            {
              class: 'ag-chip',
              onClick: () => {
                closeOverlay();
                openQrHubOverlay();
              },
            },
            icons.qr(14),
            s.openQrBtn,
          ),
        ),
      ),
      list,
    );

    renderList();
  };

  unsubContacts = contactsStore.subscribe(render);
  unsubI18n = i18nStore.subscribe(render);
  render();
  document.body.appendChild(overlay);
}
