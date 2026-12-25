import { i18nStore } from '../../../core/i18n/i18nStore';
import { el } from '../../../core/ui/dom';
import { settingsStore } from '../settingsStore';

let locked = false;
let lastActive = Date.now();

function timeoutMs(): number {
  const opt = settingsStore.all.autoLockTimeout;
  if (opt === '1m') return 60_000;
  if (opt === '5m') return 5 * 60_000;
  if (opt === '1h') return 60 * 60_000;
  return 0;
}

export function mountPasscodeLock(host: HTMLElement): () => void {
  const overlay = el('div', {
    class: 'ag-modal-overlay',
    style: 'z-index:12000;display:none;align-items:center;justify-content:center;',
  });
  host.appendChild(overlay);

  const show = () => {
    if (!settingsStore.all.passcodeEnabled) return;
    locked = true;
    overlay.style.display = 'flex';
    overlay.replaceChildren();
    const ru = i18nStore.language === 'ru';
    const input = el('input', {
      class: 'ag-input',
      type: 'password',
      inputmode: 'numeric',
      maxlength: '6',
      placeholder: ru ? 'Код-пароль' : 'Passcode',
    }) as HTMLInputElement;
    overlay.appendChild(
      el(
        'div',
        { class: 'ag-card ag-settings-card', style: 'width:min(320px,92vw);' },
        el('div', { class: 'ag-section-label' }, ru ? 'Приложение заблокировано' : 'App locked'),
        input,
        el(
          'button',
          {
            class: 'ag-pill-btn ag-pill-btn--primary',
            type: 'button',
            onClick: () => {
              if (settingsStore.verifyPasscode(input.value.trim())) {
                locked = false;
                overlay.style.display = 'none';
                lastActive = Date.now();
              }
            },
          },
          ru ? 'Разблокировать' : 'Unlock',
        ),
      ),
    );
    input.focus();
  };

  if (settingsStore.all.passcodeEnabled) show();

  const bump = () => {
    lastActive = Date.now();
  };
  const onVis = () => {
    if (document.visibilityState === 'visible' && settingsStore.all.passcodeEnabled) {
      const ms = timeoutMs();
      if (ms === 0 || Date.now() - lastActive >= ms) show();
    }
  };
  window.addEventListener('pointerdown', bump);
  window.addEventListener('keydown', bump);
  document.addEventListener('visibilitychange', onVis);
  const timer = window.setInterval(() => {
    if (!settingsStore.all.passcodeEnabled || locked) return;
    const ms = timeoutMs();
    if (ms > 0 && Date.now() - lastActive >= ms) show();
  }, 5000);

  return () => {
    window.removeEventListener('pointerdown', bump);
    window.removeEventListener('keydown', bump);
    document.removeEventListener('visibilitychange', onVis);
    window.clearInterval(timer);
    overlay.remove();
  };
}
