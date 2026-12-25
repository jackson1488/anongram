import { signHybridAuth } from '../../../core/crypto/identity';
import { i18nStore } from '../../../core/i18n/i18nStore';
import { el } from '../../../core/ui/dom';
import { showToast } from '../../../core/ui/toast';
import { AuthRemoteApi } from '../../auth/api/AuthRemoteApi';
import { authStore } from '../../auth/authStore';

export function createDeleteAccountBySeedScreen(): HTMLElement {
  const ru = i18nStore.language === 'ru';
  const root = el('div', { class: 'ag-settings-content' });
  const seedIn = el('textarea', {
    class: 'ag-input',
    rows: '4',
    placeholder: ru ? '24 слова seed-фразы' : '24-word seed phrase',
  }) as HTMLTextAreaElement;

  root.appendChild(
    el(
      'div',
      { class: 'ag-card ag-settings-card' },
      el('div', { class: 'ag-section-label' }, ru ? 'Удаление аккаунта' : 'Delete account'),
      el(
        'div',
        { style: 'font-size:13px;color:var(--ag-text-secondary);' },
        ru
          ? 'Введите seed-фразу текущего аккаунта. Действие необратимо.'
          : 'Enter the seed phrase of the current account. This cannot be undone.',
      ),
      seedIn,
      el(
        'button',
        {
          class: 'ag-pill-btn ag-pill-btn--primary ag-danger-btn',
          type: 'button',
          onClick: () => {
            void (async () => {
              const identity = authStore.identity;
              if (!identity) return;
              const words = seedIn.value.trim().toLowerCase().split(/\s+/).filter(Boolean);
              if (words.length < 12 || words.join(' ') !== identity.seedPhrase.join(' ')) {
                showToast(ru ? 'Seed-фраза не совпадает' : 'Seed phrase does not match');
                return;
              }
              try {
                const nonce = await AuthRemoteApi.fetchChallenge(identity.publicId, 'burn_account');
                const sig = await signHybridAuth(words, 'burn_account', identity.publicId, nonce, '');
                await AuthRemoteApi.burnAccount({
                  publicId: identity.publicId,
                  nonce,
                  ed25519Hex: sig.ed25519Hex,
                  mldsaBase64: sig.mldsaBase64,
                });
                authStore.logout();
              } catch (err) {
                showToast(err instanceof Error ? err.message : ru ? 'Не удалось удалить аккаунт' : 'Failed to delete account');
              }
            })();
          },
        },
        ru ? 'Удалить аккаунт' : 'Delete account',
      ),
    ),
  );
  return root;
}
