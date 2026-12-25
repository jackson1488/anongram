import { el } from '../../../core/ui/dom';
import { showToast } from '../../../core/ui/toast';
import { requestNotificationPermission } from '../../../core/permissions/permissions';
import { createSettingsToggleRow } from '../common/SettingsToggleRow';
import { SettingsI18n } from '../i18n';
import { settingsStore } from '../settingsStore';

export function createNotificationsSettingsScreen(): HTMLElement {
  const s = SettingsI18n.current;
  const pushRow = createSettingsToggleRow(s.pushNotifications, 'pushNotifications');
  pushRow.addEventListener(
    'click',
    (event) => {
      if (settingsStore.all.pushNotifications) return;
      event.preventDefault();
      event.stopImmediatePropagation();
      void requestNotificationPermission().then((granted) => {
        if (!granted) {
          showToast(SettingsI18n.current.pushPermissionDenied);
          return;
        }
        if (!settingsStore.all.pushNotifications) {
          settingsStore.toggle('pushNotifications');
        }
        const sw = pushRow.querySelector('.ag-switch');
        sw?.classList.toggle('is-on', settingsStore.all.pushNotifications);
      });
    },
    true,
  );

  return el(
    'div',
    { class: 'ag-card ag-settings-group' },
    pushRow,
    createSettingsToggleRow(s.inAppSounds, 'inAppSounds'),
  );
}
