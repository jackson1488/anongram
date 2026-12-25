import { signHybridAuth } from '../../../../../core/crypto/identity';
import { i18nStore } from '../../../../../core/i18n/i18nStore';
import { el } from '../../../../../core/ui/dom';
import { showToast } from '../../../../../core/ui/toast';
import { AuthRemoteApi, isNetworkFailure } from '../../../../auth/api/AuthRemoteApi';
import { authStore } from '../../../../auth/authStore';
import type { DeviceRemotePolicy } from '../domain/RemoteDevicePolicyModels';
import { pendingDevicePolicyQueue } from '../data/PendingDevicePolicyQueue';

type Flag = keyof Pick<
  DeviceRemotePolicy,
  | 'canManageDevices'
  | 'acceptCalls'
  | 'canSend'
  | 'canDeleteMessages'
  | 'canClearHistory'
  | 'canForwardMessages'
  | 'canSyncDrafts'
  | 'canEditContacts'
  | 'canDeleteContacts'
  | 'canEditPrivacy'
  | 'canEditProfile'
  | 'canEditAvatars'
>;

interface ToggleSpec {
  section: string;
  key: Flag;
  title: string;
  desc: string;
}

function strings() {
  const ru = i18nStore.language === 'ru';
  return {
    title: ru ? 'Управление устройством' : 'Device control',
    back: ru ? 'Назад' : 'Back',
    masterOnly: ru
      ? 'Изменять права устройства может только Master-устройство.'
      : 'Only the Master device can modify device permissions.',
    updated: ru ? 'Права устройства обновлены' : 'Device permissions updated',
    failed: ru ? 'Не удалось обновить права устройства' : 'Failed to update device permissions',
    queued: ru ? 'Сохранено оффлайн — применится при появлении сети' : 'Saved offline — will sync when online',
    timer: ru ? 'Таймер отключения' : 'Disconnect timer',
    timerOff: ru ? 'Без ограничения' : 'No limit',
    timer1d: ru ? '1 день' : '1 day',
    timer7d: ru ? '7 дней' : '7 days',
    timer30d: ru ? '30 дней' : '30 days',
    reset: ru ? 'Сбросить таймер' : 'Reset timer',
  };
}

function toggles(): ToggleSpec[] {
  const ru = i18nStore.language === 'ru';
  return [
    { section: ru ? 'Основные' : 'Base', key: 'canManageDevices', title: ru ? 'Подключать устройства' : 'Link devices', desc: ru ? 'QR-привязка с этого устройства' : 'QR linking from this device' },
    { section: ru ? 'Основные' : 'Base', key: 'acceptCalls', title: ru ? 'Звонки' : 'Calls', desc: ru ? 'Входящие и исходящие звонки' : 'Incoming and outgoing calls' },
    { section: ru ? 'Чаты' : 'Chats', key: 'canSend', title: ru ? 'Отправка' : 'Send', desc: ru ? 'Поле ввода в чатах' : 'Chat composer' },
    { section: ru ? 'Чаты' : 'Chats', key: 'canDeleteMessages', title: ru ? 'Удаление' : 'Delete', desc: ru ? 'Удаление сообщений' : 'Delete messages' },
    { section: ru ? 'Чаты' : 'Chats', key: 'canClearHistory', title: ru ? 'Очистка истории' : 'Clear history', desc: ru ? 'Очистка и удаление чатов' : 'Clear history and delete chats' },
    { section: ru ? 'Чаты' : 'Chats', key: 'canForwardMessages', title: ru ? 'Пересылка' : 'Forward', desc: ru ? 'Анонимная пересылка' : 'Anonymous forwarding' },
    { section: ru ? 'Чаты' : 'Chats', key: 'canSyncDrafts', title: ru ? 'Черновики' : 'Drafts', desc: ru ? 'Синхронизация черновиков' : 'Draft sync' },
    { section: ru ? 'Контакты' : 'Contacts', key: 'canEditContacts', title: ru ? 'Правка контактов' : 'Edit contacts', desc: ru ? 'Имя и заметки' : 'Name and notes' },
    { section: ru ? 'Контакты' : 'Contacts', key: 'canDeleteContacts', title: ru ? 'Удаление контактов' : 'Delete contacts', desc: ru ? 'Удаление из списка' : 'Remove from contacts' },
    { section: ru ? 'Профиль' : 'Profile', key: 'canEditPrivacy', title: ru ? 'Конфиденциальность' : 'Privacy', desc: ru ? 'Правила приватности' : 'Privacy rules' },
    { section: ru ? 'Профиль' : 'Profile', key: 'canEditProfile', title: ru ? 'Профиль' : 'Profile', desc: ru ? 'Имя, юзернейм, био' : 'Name, username, bio' },
    { section: ru ? 'Профиль' : 'Profile', key: 'canEditAvatars', title: ru ? 'Аватар' : 'Avatar', desc: ru ? 'Фото профиля' : 'Profile photo' },
  ];
}

export async function pushDevicePolicy(
  targetDeviceId: string,
  targetDevicePkHex: string,
  policy: DeviceRemotePolicy,
): Promise<void> {
  const identity = authStore.identity;
  const s = strings();
  if (!identity?.seedPhrase || identity.seedPhrase.length !== 24) {
    showToast(s.masterOnly);
    return;
  }
  try {
    const nonce = await AuthRemoteApi.fetchChallenge(identity.publicId, 'device_permissions');
    const sig = await signHybridAuth(
      identity.seedPhrase,
      'device_permissions',
      identity.publicId,
      nonce,
      targetDeviceId.trim().toLowerCase(),
    );
    await AuthRemoteApi.setDevicePermissions({
      publicId: identity.publicId,
      targetDeviceId,
      nonce,
      ed25519Hex: sig.ed25519Hex,
      mldsaBase64: sig.mldsaBase64,
      policy: { ...policy },
    });
    pendingDevicePolicyQueue.remove(identity.publicId, targetDeviceId);
    showToast(s.updated);
  } catch (err) {
    if (isNetworkFailure(err)) {
      pendingDevicePolicyQueue.enqueue({
        publicId: identity.publicId,
        targetDeviceIdHex: targetDeviceId,
        targetDevicePkHex,
        policy,
      });
      showToast(s.queued);
      return;
    }
    showToast(s.failed);
  }
}

export async function flushPendingDevicePolicies(): Promise<void> {
  const identity = authStore.identity;
  if (!identity?.seedPhrase || identity.seedPhrase.length !== 24) return;
  for (const entry of pendingDevicePolicyQueue.list(identity.publicId)) {
    await pushDevicePolicy(entry.targetDeviceIdHex, entry.targetDevicePkHex, entry.policy);
  }
}

export function createDeviceRemoteControlScreen(opts: {
  deviceName: string;
  deviceId: string;
  devicePkHex: string;
  policy: DeviceRemotePolicy;
  canEdit: boolean;
  onBack: () => void;
  onPolicy: (policy: DeviceRemotePolicy) => void;
}): HTMLElement {
  const root = el('div', { class: 'ag-settings-content' });
  let policy = { ...opts.policy };
  const s = strings();

  const redraw = () => {
    root.replaceChildren();
    root.appendChild(
      el(
        'div',
        { class: 'ag-card ag-settings-card' },
        el(
          'button',
          { class: 'ag-chip', type: 'button', onClick: opts.onBack },
          s.back,
        ),
        el('div', { class: 'ag-section-label' }, `${s.title}: ${opts.deviceName}`),
        opts.canEdit
          ? null
          : el('div', { style: 'font-size:13px;color:var(--ag-text-secondary);' }, s.masterOnly),
      ),
    );

    let lastSection = '';
    const card = el('div', { class: 'ag-card ag-settings-card' });
    for (const item of toggles()) {
      if (item.section !== lastSection) {
        lastSection = item.section;
        card.appendChild(el('div', { class: 'ag-section-label' }, item.section));
      }
      const on = Boolean(policy[item.key]);
      const sw = el('div', { class: `ag-switch ${on ? 'is-on' : ''}` }, el('div', { class: 'ag-switch__thumb' }));
      card.appendChild(
        el(
          'div',
          {
            class: 'ag-settings-row',
            onClick: () => {
              if (!opts.canEdit) return;
              policy = { ...policy, [item.key]: !policy[item.key] };
              opts.onPolicy(policy);
              void pushDevicePolicy(opts.deviceId, opts.devicePkHex, policy);
              redraw();
            },
          },
          el(
            'div',
            { class: 'ag-settings-row__text' },
            el('span', { class: 'ag-settings-row__title' }, item.title),
            el('span', { class: 'ag-settings-row__sub' }, item.desc),
          ),
          sw,
        ),
      );
    }
    root.appendChild(card);

    const timerCard = el('div', { class: 'ag-card ag-settings-card' }, el('div', { class: 'ag-section-label' }, s.timer));
    const options: Array<[string, number]> = [
      [s.timerOff, 0],
      [s.timer1d, 86400],
      [s.timer7d, 7 * 86400],
      [s.timer30d, 30 * 86400],
    ];
    timerCard.appendChild(
      el(
        'div',
        { class: 'ag-chips-wrap' },
        ...options.map(([label, secs]) => {
          const active =
            secs === 0
              ? policy.sessionExpiresAtSec <= 0
              : policy.sessionExpiresAtSec > 0 &&
                Math.abs(policy.sessionExpiresAtSec - (Math.floor(Date.now() / 1000) + secs)) < 120;
          return el(
            'button',
            {
              class: `ag-chip ${active ? 'is-active' : ''}`,
              type: 'button',
              disabled: opts.canEdit ? undefined : 'true',
              onClick: () => {
                policy = {
                  ...policy,
                  sessionExpiresAtSec: secs === 0 ? 0 : Math.floor(Date.now() / 1000) + secs,
                };
                opts.onPolicy(policy);
                void pushDevicePolicy(opts.deviceId, opts.devicePkHex, policy);
                redraw();
              },
            },
            label,
          );
        }),
      ),
    );
    root.appendChild(timerCard);
  };

  redraw();
  return root;
}
