import { i18nStore } from '../../../../../core/i18n/i18nStore';
import { showToast } from '../../../../../core/ui/toast';
import { localDevicePermissionsStore } from './LocalDevicePermissionsStore';
import type { DeviceRemotePolicy } from '../domain/RemoteDevicePolicyModels';

export function devicePolicy(): DeviceRemotePolicy {
  return localDevicePermissionsStore.current();
}

export function denyIf(flag: keyof DeviceRemotePolicy, allowed: boolean): boolean {
  if (allowed) return false;
  const ru = i18nStore.language === 'ru';
  const messages: Partial<Record<keyof DeviceRemotePolicy, [string, string]>> = {
    canSend: ['Отправка сообщений запрещена на этом устройстве', 'Sending is disabled on this device'],
    canDeleteMessages: ['Удаление сообщений запрещено на этом устройстве', 'Deleting messages is disabled on this device'],
    canClearHistory: ['Очистка истории запрещена на этом устройстве', 'Clearing history is disabled on this device'],
    canForwardMessages: ['Пересылка запрещена на этом устройстве', 'Forwarding is disabled on this device'],
    canDeleteContacts: ['Удаление контактов запрещено на этом устройстве', 'Deleting contacts is disabled on this device'],
    canEditContacts: ['Изменение контактов запрещено на этом устройстве', 'Editing contacts is disabled on this device'],
    canEditPrivacy: ['Изменение конфиденциальности запрещено на этом устройстве', 'Privacy changes are disabled on this device'],
    canEditProfile: ['Изменение профиля запрещено на этом устройстве', 'Profile edits are disabled on this device'],
    canEditAvatars: ['Смена аватара запрещена на этом устройстве', 'Avatar changes are disabled on this device'],
    acceptCalls: ['Звонки запрещены на этом устройстве', 'Calls are disabled on this device'],
    canManageDevices: ['Привязка устройств запрещена на этом устройстве', 'Linking devices is disabled on this device'],
    canSyncDrafts: ['Синхронизация черновиков выключена', 'Draft sync is disabled'],
  };
  const pair = messages[flag];
  showToast(pair ? (ru ? pair[0] : pair[1]) : ru ? 'Действие запрещено' : 'Action denied');
  return true;
}
