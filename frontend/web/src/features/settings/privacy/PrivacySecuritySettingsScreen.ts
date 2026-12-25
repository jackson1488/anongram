import { el } from '../../../core/ui/dom';
import { createSettingsToggleGroup } from '../common/SettingsToggleRow';
import { SettingsI18n } from '../i18n';
import { devicePolicy } from '../devices/remote/data/devicePolicy';
import { i18nStore } from '../../../core/i18n/i18nStore';
import type { SettingsRoute } from '../navigation/SettingsRoute';

export function createPrivacySecuritySettingsScreen(onNavigate?: (route: SettingsRoute) => void): HTMLElement {
  const s = SettingsI18n.current;
  const root = el('div', { class: 'ag-settings-content' });
  if (!devicePolicy().canEditPrivacy) {
    root.appendChild(
      el(
        'div',
        { class: 'ag-card ag-settings-card', style: 'font-size:14px;color:var(--ag-text-secondary);' },
        i18nStore.language === 'ru'
          ? 'Изменение конфиденциальности запрещено на этом устройстве'
          : 'Privacy changes are disabled on this device',
      ),
    );
  } else {
    root.appendChild(
      createSettingsToggleGroup([
        [s.hideOnlineStatus, 'hideOnlineStatus'],
        [s.blockScreenshots, 'blockScreenshots'],
      ]),
    );
  }
  root.appendChild(
    el(
      'button',
      {
        class: 'ag-settings-row',
        type: 'button',
        onClick: () => onNavigate?.('blockedUsers'),
      },
      el(
        'span',
        { class: 'ag-settings-row__label' },
        i18nStore.language === 'ru' ? 'Заблокированные' : 'Blocked users',
      ),
    ),
  );
  return root;
}
