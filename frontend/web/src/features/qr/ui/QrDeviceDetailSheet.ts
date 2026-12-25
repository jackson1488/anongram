import { i18nStore } from '../../../core/i18n/i18nStore';
import { openBottomSheet } from '../../../core/ui/components';
import { el } from '../../../core/ui/dom';
import { icons } from '../../../core/ui/icons';
import { backHistory } from '../../../core/navigation/BackHistory';
import type { DeviceRemotePolicy } from '../../settings/devices/remote/domain/RemoteDevicePolicyModels';
import { SettingsI18n } from '../../settings/i18n';
import '../../settings/devices/devices.css';

export interface DeviceDetailModel {
  deviceId: string;
  deviceName: string;
  platform: string;
  appVersion?: string;
  isMaster: boolean;
  isCurrent: boolean;
  addedAt?: number;
  lastSeenAt?: number;
  policy: DeviceRemotePolicy;
}

function formatWhen(ts?: number): string {
  if (!ts || ts <= 0) return '—';
  const locale = i18nStore.language === 'ru' ? 'ru-RU' : 'en-US';
  return new Date(ts * 1000).toLocaleString(locale, {
    day: 'numeric',
    month: 'short',
    hour: '2-digit',
    minute: '2-digit',
  });
}

function formatDuration(startSec?: number): string {
  if (!startSec || startSec <= 0) return '—';
  const elapsed = Math.max(0, Math.floor(Date.now() / 1000) - startSec);
  const h = Math.floor(elapsed / 3600);
  const m = Math.floor((elapsed % 3600) / 60);
  const sec = elapsed % 60;
  const strings = SettingsI18n.current;
  if (h > 0) return strings.devicesDurationHours(h, m);
  if (m > 0) return strings.devicesDurationMinutes(m, sec);
  return strings.devicesDurationSeconds(sec);
}

function platformIcon(platform: string): SVGSVGElement {
  const p = platform.trim().toLowerCase();
  if (p.includes('web') || p.includes('browser')) return icons.globe(28);
  if (p.includes('desktop') || p.includes('linux') || p.includes('mac') || p.includes('win')) {
    return icons.shield(28);
  }
  return icons.phone(28);
}

export function openQrDeviceDetailSheet(opts: {
  device: DeviceDetailModel;
  canManage: boolean;
  onToggleManageDevices: (next: boolean) => void;
  onToggleAcceptCalls: (next: boolean) => void;
  onOpenRemoteControl: () => void;
  onTerminate: () => void;
}): { close: () => void } {
  const s = SettingsI18n.current;
  const device = opts.device;
  let policy = { ...device.policy };
  const startSec = device.addedAt || device.lastSeenAt;
  const durationEl = el('div', { class: 'ag-dev-sheet__timer' }, `${s.devicesDetailDuration}: ${formatDuration(startSec)}`);
  const timer = window.setInterval(() => {
    durationEl.textContent = `${s.devicesDetailDuration}: ${formatDuration(startSec)}`;
  }, 1000);

  const manageSwitch = el('div', { class: `ag-switch ${policy.canManageDevices ? 'is-on' : ''}` }, el('div', { class: 'ag-switch__thumb' }));
  const callsSwitch = el('div', { class: `ag-switch ${policy.acceptCalls ? 'is-on' : ''}` }, el('div', { class: 'ag-switch__thumb' }));

  const body = el(
    'div',
    { class: 'ag-dev-sheet' },
    el('div', { class: 'ag-dev-sheet__icon' }, platformIcon(device.platform)),
    el('div', { class: 'ag-dev-sheet__name' }, device.deviceName),
    device.isMaster ? el('div', { class: 'ag-dev-badge' }, icons.shield(12), s.devicesMasterBadge) : null,
    el('div', { class: 'ag-dev-sheet__when' }, formatWhen(device.lastSeenAt || device.addedAt)),
    el(
      'div',
      { class: 'ag-dev-sheet__card' },
      el(
        'div',
        { class: 'ag-dev-sheet__info' },
        icons.shield(20),
        el(
          'div',
          null,
          el('div', { class: 'ag-dev-sheet__info-title' }, device.appVersion || `AnonGram ${device.platform || 'Web'}`),
          el('div', { class: 'ag-dev-sheet__info-sub' }, s.devicesDetailApp),
        ),
      ),
      el('div', { class: 'ag-dev-divider' }),
      el(
        'div',
        { class: 'ag-dev-sheet__info' },
        icons.phone(20),
        el(
          'div',
          null,
          el('div', { class: 'ag-dev-sheet__info-title' }, formatWhen(startSec)),
          el('div', { class: 'ag-dev-sheet__info-sub' }, s.devicesDetailStarted),
          durationEl,
        ),
      ),
      !device.isMaster && opts.canManage
        ? el(
            'div',
            null,
            el('div', { class: 'ag-dev-divider' }),
            el(
              'button',
              {
                type: 'button',
                class: 'ag-dev-toggle',
                onClick: () => {
                  policy = { ...policy, canManageDevices: !policy.canManageDevices };
                  manageSwitch.classList.toggle('is-on', policy.canManageDevices);
                  opts.onToggleManageDevices(policy.canManageDevices);
                },
              },
              el(
                'div',
                { class: 'ag-dev-toggle__text' },
                el('div', { class: 'ag-dev-sheet__info-title' }, s.devicesCanManage),
                el('div', { class: 'ag-dev-sheet__info-sub' }, s.devicesCanManageDesc),
              ),
              manageSwitch,
            ),
            el('div', { class: 'ag-dev-divider' }),
            el(
              'button',
              {
                type: 'button',
                class: 'ag-dev-toggle',
                onClick: () => {
                  policy = { ...policy, acceptCalls: !policy.acceptCalls };
                  callsSwitch.classList.toggle('is-on', policy.acceptCalls);
                  opts.onToggleAcceptCalls(policy.acceptCalls);
                },
              },
              el(
                'div',
                { class: 'ag-dev-toggle__text' },
                el('div', { class: 'ag-dev-sheet__info-title' }, s.devicesAcceptCalls),
                el('div', { class: 'ag-dev-sheet__info-sub' }, s.devicesAcceptCallsDesc),
              ),
              callsSwitch,
            ),
            el('div', { class: 'ag-dev-divider' }),
            el(
              'button',
              {
                type: 'button',
                class: 'ag-dev-manage',
                onClick: () => {
                  handle.close();
                  opts.onOpenRemoteControl();
                },
              },
              el('div', { class: 'ag-dev-manage__icon' }, icons.settings(18)),
              el(
                'div',
                { class: 'ag-dev-toggle__text' },
                el('div', { class: 'ag-dev-sheet__info-title' }, s.devicesManageTitle),
                el('div', { class: 'ag-dev-sheet__info-sub' }, s.devicesManageSub),
              ),
              icons.chevronRight(18),
            ),
          )
        : !device.isMaster
          ? el('div', { class: 'ag-dev-sheet__notice' }, s.devicesMasterOnlyManage)
          : null,
    ),
    opts.canManage && !device.isMaster && !device.isCurrent
      ? el(
          'button',
          {
            type: 'button',
            class: 'ag-pill-btn ag-pill-btn--danger',
            onClick: () => {
              handle.close();
              opts.onTerminate();
            },
          },
          s.devicesTerminateSessionBtn,
        )
      : null,
  );

  const handle = openBottomSheet(body, () => {
    window.clearInterval(timer);
    backHistory.remove('devices:detail-sheet');
  });
  backHistory.push({
    id: 'devices:detail-sheet',
    tag: 'overlay',
    onBack: () => handle.close(),
  });
  return { close: () => handle.close() };
}
