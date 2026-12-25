import { i18nStore } from '../../../core/i18n/i18nStore';
import { copyToClipboard, el } from '../../../core/ui/dom';
import { icons } from '../../../core/ui/icons';
import { showToast } from '../../../core/ui/toast';
import { authStore } from '../../auth/authStore';
import { qrT } from '../../qr/i18n';
import { buildContactQrPayload } from '../../qr/contactQr';
import { createThemedQrCard } from '../../qr/qrcode';
import { openQrHubOverlay } from '../../qr/QrHubOverlay';
import { openFullscreenQr } from './ui/QrCameraScannerScreen';
import '../../qr/qr.css';

export function createMyQrCodeScreen(): HTMLElement {
  const t = i18nStore.t;
  const qt = qrT();
  const id = authStore.identity;
  const publicId = id?.publicId ?? '';
  const handle = id?.username?.replace(/^@+/, '') ?? '';
  const qrPayload = id ? buildContactQrPayload(id) : '';
  const shortPk = publicId ? `${publicId.slice(0, 8)}…${publicId.slice(-4)}` : '';

  const hero = el(
    'div',
    {
      class: 'ag-qr-hero',
      onClick: () => {
        if (!qrPayload) return;
        openFullscreenQr({
          payload: qrPayload,
          label: handle ? `@${handle}` : shortPk,
          card: createThemedQrCard(qrPayload, { showCenterShield: true }),
        });
      },
    },
    qrPayload
      ? createThemedQrCard(qrPayload, { showCenterShield: true })
      : el('div', { class: 'ag-qr-fallback' }, qt.cameraUnavailable),
  );

  return el(
    'div',
    { class: 'ag-my-qr-screen' },
    hero,
    handle ? el('div', { class: 'ag-qr-hero__label' }, `@${handle}`) : el('h3', { style: 'margin:0;' }, id?.displayName ?? 'Ghost'),
    shortPk ? el('div', { class: 'ag-qr-hero__pk' }, `PK ${shortPk}`) : null,
    el('p', { style: 'margin:0;font-size:13px;color:var(--ag-text-secondary);text-align:center;' }, qt.tapToEnlarge),
    el(
      'div',
      { class: 'ag-qr-hub__actions', style: 'width:min(92vw,420px);' },
      el(
        'button',
        {
          type: 'button',
          class: 'ag-pill-btn ag-pill-btn--primary',
          onClick: async () => {
            await copyToClipboard(publicId);
            showToast(t.common.copied);
          },
        },
        icons.copy(16),
        t.common.copy,
      ),
      el(
        'button',
        {
          type: 'button',
          class: 'ag-pill-btn ag-pill-btn--secondary',
          onClick: () => openQrHubOverlay({ initialTab: 'scan' }),
        },
        icons.qr(16),
        qt.scanQrButton,
      ),
    ),
  );
}
