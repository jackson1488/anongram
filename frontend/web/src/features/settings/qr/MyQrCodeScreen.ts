import { i18nStore } from '../../../core/i18n/i18nStore';
import { copyToClipboard, el } from '../../../core/ui/dom';
import { icons } from '../../../core/ui/icons';
import { showToast } from '../../../core/ui/toast';
import { authStore } from '../../auth/authStore';
import { qrT } from '../../qr/i18n';
import { buildContactQrPayload } from '../../qr/contactQr';
import { createThemedQrCard } from '../../qr/qrcode';
import { openQrHubOverlay } from '../../qr/QrHubOverlay';

export function createMyQrCodeScreen(): HTMLElement {
  const t = i18nStore.t;
  const qt = qrT();
  const id = authStore.identity;
  const publicId = id?.publicId ?? '';
  const qrPayload = id ? buildContactQrPayload(id) : '';

  return el(
    'div',
    { class: 'ag-card ag-qr-card' },
    qrPayload
      ? createThemedQrCard(qrPayload, { size: 200, showCenterShield: true })
      : el('div', { class: 'ag-qr-fallback' }, qt.cameraUnavailable),
    el('h3', { style: 'margin:0;' }, id?.displayName ?? 'Ghost'),
    el('code', { class: 'ag-ag1-code' }, publicId || '—'),
    el('p', { style: 'margin:0;font-size:13px;color:var(--ag-text-secondary);text-align:center;' }, t.settings.qrHint),
    el(
      'div',
      { style: 'display:flex;flex-wrap:wrap;gap:10px;justify-content:center;width:100%;' },
      el(
        'button',
        {
          type: 'button',
          class: 'ag-pill-btn ag-pill-btn--primary',
          style: 'border-radius:9999px;',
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
          style: 'border-radius:9999px;',
          onClick: () => openQrHubOverlay({ initialTab: 'scan' }),
        },
        icons.qr(16),
        qt.tabScan,
      ),
    ),
  );
}
