import { i18nStore } from '../../../../core/i18n/i18nStore';
import { el } from '../../../../core/ui/dom';
import { openWallpaperPicker, wallpaperStore } from '../../../wallpapers';
import { PRESET_WALLPAPERS } from '../../../wallpapers/model/Wallpaper';
import { SettingsI18n } from '../../i18n';

export function createChatWallpapersSettingsScreen(): HTMLElement {
  const root = el('div', { class: 'ag-settings-content' });
  const render = () => {
    root.replaceChildren();
    const si = SettingsI18n.current;
    const curWp = wallpaperStore.current;
    const wpThumb = el('div', { class: 'ag-wp-thumb' });
    if (curWp.kind === 'css') wpThumb.style.background = curWp.value;
    else if (curWp.kind === 'image') wpThumb.style.backgroundImage = `url("${curWp.value}")`;
    root.appendChild(
      el(
        'div',
        { class: 'ag-card ag-settings-card' },
        el('div', { class: 'ag-section-label' }, si.wallpaperTitle),
        wpThumb,
        el(
          'div',
          { style: 'font-size:13px;color:var(--ag-text-secondary);' },
          curWp.kind === 'none' ? si.wallpaperNone : si.wallpaperActive,
        ),
        el(
          'button',
          { class: 'ag-pill-btn ag-pill-btn--primary', type: 'button', onClick: () => openWallpaperPicker() },
          si.wallpaperChoose,
        ),
        curWp.kind !== 'none'
          ? el(
              'button',
              {
                class: 'ag-pill-btn ag-pill-btn--ghost',
                type: 'button',
                onClick: () => wallpaperStore.set(PRESET_WALLPAPERS[0]),
              },
              si.wallpaperReset,
            )
          : null,
      ),
    );
    void i18nStore.language;
  };
  const unsub = wallpaperStore.subscribe(render);
  render();
  (root as unknown as { __cleanup?: () => void }).__cleanup = unsub;
  return root;
}
