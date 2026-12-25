import { i18nStore } from '../../../core/i18n/i18nStore';
import { clear, el } from '../../../core/ui/dom';
import { icons } from '../../../core/ui/icons';
import { servicesT } from '../i18n';

export function createOnionView(onBack: () => void): HTMLElement {
  const root = el('div', { class: 'ag-list-pane' });

  const render = () => {
    clear(root);
    const s = servicesT();

    root.appendChild(
      el(
        'div',
        { class: 'ag-chat-header' },
        el('button', { class: 'ag-icon-btn', onClick: onBack }, icons.back(20)),
        el('div', { class: 'ag-chat-header__title' }, s.onionHeading),
      ),
    );

    root.appendChild(
      el(
        'div',
        { class: 'ag-scroll-list ag-services-scroll' },
        el(
          'div',
          { class: 'ag-card ag-settings-card', style: 'gap:10px;' },
          el('strong', { style: 'font-size:14px;color:var(--ag-text-primary);' }, s.onionPaused),
          el('div', { style: 'font-size:13px;color:var(--ag-text-secondary);line-height:1.45' }, s.onionUnavailable),
        ),
      ),
    );
  };

  const unsubI18n = i18nStore.subscribe(render);
  render();
  (root as unknown as { __cleanup?: () => void }).__cleanup = () => {
    unsubI18n();
  };
  return root;
}
