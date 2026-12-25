import { clear, el } from '../../../../core/ui/dom';
import { icons } from '../../../../core/ui/icons';
import { startQrScanLoop } from '../../../qr/qrScan';
import { qrT } from '../../../qr/i18n';
import '../../../qr/qr.css';

export interface QrCameraScannerHandle {
  close: () => void;
}

export function openQrCameraScanner(opts: {
  hint?: string;
  onDetected: (raw: string) => void;
  onClose?: () => void;
}): QrCameraScannerHandle {
  const s = qrT();
  const screen = el('div', { class: 'ag-qr-scan-screen' });
  const video = el('video', {
    class: 'ag-qr-scan-screen__video',
    autoplay: 'true',
    playsinline: 'true',
    muted: 'true',
  }) as HTMLVideoElement;

  const viewfinder = el(
    'div',
    { class: 'ag-qr-viewfinder' },
    el('div', { class: 'ag-qr-viewfinder__glow' }),
    el('div', { class: 'ag-qr-viewfinder__corner is-tl' }),
    el('div', { class: 'ag-qr-viewfinder__corner is-tr' }),
    el('div', { class: 'ag-qr-viewfinder__corner is-bl' }),
    el('div', { class: 'ag-qr-viewfinder__corner is-br' }),
    el('div', { class: 'ag-qr-scan-line' }),
  );

  const fallback = el('div', { class: 'ag-qr-scan-screen__fallback' });
  let stream: MediaStream | null = null;
  let stopLoop: (() => void) | null = null;
  let closed = false;

  const close = () => {
    if (closed) return;
    closed = true;
    stopLoop?.();
    stopLoop = null;
    if (stream) {
      for (const track of stream.getTracks()) track.stop();
      stream = null;
    }
    screen.classList.remove('is-open');
    window.setTimeout(() => screen.remove(), 280);
    opts.onClose?.();
  };

  screen.append(
    video,
    el('div', { class: 'ag-qr-scan-screen__stage' }, viewfinder),
    el(
      'div',
      { class: 'ag-qr-scan-screen__top' },
      el(
        'button',
        {
          type: 'button',
          class: 'ag-qr-scan-screen__close',
          'aria-label': s.closeScanner,
          onClick: close,
        },
        icons.close(20),
      ),
      el('strong', { style: 'color:var(--ag-text-primary);font-size:16px;' }, s.tabScan),
      el('span', { style: 'width:44px;' }),
    ),
    el('div', { class: 'ag-qr-scan-screen__hint' }, opts.hint ?? s.scanHint),
    fallback,
  );

  const showFallback = (message: string) => {
    video.style.display = 'none';
    viewfinder.style.display = 'none';
    clear(fallback);
    fallback.appendChild(
      el(
        'div',
        { class: 'ag-qr-fallback' },
        icons.alert(28),
        el('strong', null, message),
        el('span', null, s.cameraPermissionHint),
        el(
          'button',
          {
            type: 'button',
            class: 'ag-pill-btn ag-pill-btn--secondary',
            style: 'border-radius:9999px;',
            onClick: () => {
              fallback.replaceChildren();
              video.style.display = '';
              viewfinder.style.display = '';
              void start();
            },
          },
          s.retryCamera,
        ),
      ),
    );
  };

  const start = async () => {
    if (!navigator.mediaDevices?.getUserMedia) {
      showFallback(s.cameraUnavailable);
      return;
    }
    try {
      stream = await navigator.mediaDevices.getUserMedia({
        video: { facingMode: 'environment' },
        audio: false,
      });
      if (closed) {
        for (const track of stream.getTracks()) track.stop();
        return;
      }
      video.srcObject = stream;
      await video.play().catch(() => {});
      stopLoop = startQrScanLoop(video, (raw) => {
        const value = raw.trim();
        if (!value || closed) return;
        opts.onDetected(value);
        close();
      });
    } catch {
      showFallback(s.cameraUnavailable);
    }
  };

  document.body.appendChild(screen);
  requestAnimationFrame(() => screen.classList.add('is-open'));
  void start();
  return { close };
}

export function openFullscreenQr(opts: {
  payload: string;
  label: string;
  card: HTMLElement;
}): void {
  const overlay = el('div', { class: 'ag-qr-full' });
  const close = () => {
    overlay.classList.remove('is-open');
    window.setTimeout(() => overlay.remove(), 200);
  };
  overlay.append(
    el(
      'button',
      {
        type: 'button',
        class: 'ag-qr-full__close',
        onClick: close,
      },
      icons.close(20),
    ),
    el('div', { class: 'ag-qr-full__card' }, opts.card),
  );
  overlay.addEventListener('click', (e) => {
    if (e.target === overlay) close();
  });
  document.body.appendChild(overlay);
  requestAnimationFrame(() => overlay.classList.add('is-open'));
}
