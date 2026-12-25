import { clear, el } from '../../core/ui/dom';
import { icons, tgIcons } from '../../core/ui/icons';
import { callsStore, formatDuration } from './CallsStore';
import { callsT } from './i18n';

export interface CallOverlayHooks {
  onHangup?: () => void;
  getRemoteStream?: () => MediaStream | null;
  localStream?: MediaStream | null;
}

export function openIncomingCallModal(opts: {
  peerName: string;
  isVideo: boolean;
  onAccept: () => void;
  onDecline: () => void;
}): void {
  const s = callsT();
  const overlay = el('div', { class: 'ag-modal-overlay' });
  overlay.appendChild(
    el(
      'div',
      { class: 'ag-card ag-call-overlay-card' },
      el('div', { class: 'ag-call-modal__badge' }, s.encryptedCall),
      el('h2', { style: 'margin:0;font-size:22px;color:var(--ag-text-primary);' }, opts.peerName),
      el(
        'p',
        { style: 'margin:0;color:var(--ag-text-secondary);font-size:14px;' },
        opts.isVideo ? s.startVideoCall : s.startAudioCall,
      ),
      el(
        'div',
        { class: 'ag-call-modal__actions' },
        el(
          'button',
          {
            class: 'ag-pill-btn ag-pill-btn--primary',
            type: 'button',
            onClick: () => {
              overlay.remove();
              opts.onAccept();
            },
          },
          s.connected,
        ),
        el(
          'button',
          {
            class: 'ag-call-end-btn',
            type: 'button',
            onClick: () => {
              overlay.remove();
              opts.onDecline();
            },
          },
          s.endCall,
        ),
      ),
    ),
  );
  document.body.appendChild(overlay);
}

export function openActiveCallModal(
  peerName: string,
  avatarEmoji: string,
  isVideo: boolean,
  hooks?: CallOverlayHooks,
): void {
  let muted = false;
  let speaker = true;
  let cameraEnabled = isVideo;
  let elapsedSec = 0;
  let connected = Boolean(hooks);

  const overlay = el('div', { class: 'ag-modal-overlay' });
  const remoteAudio = el('audio', { autoplay: 'true' }) as HTMLAudioElement;
  const remoteVideo = el('video', { autoplay: 'true', playsinline: 'true' }) as HTMLVideoElement;
  remoteVideo.style.width = '100%';
  remoteVideo.style.borderRadius = '16px';
  remoteVideo.style.display = isVideo ? 'block' : 'none';

  const attachRemote = () => {
    const stream = hooks?.getRemoteStream?.() ?? null;
    if (!stream) return;
    remoteAudio.srcObject = stream;
    remoteVideo.srcObject = stream;
    connected = stream.getAudioTracks().length + stream.getVideoTracks().length > 0 || connected;
  };

  const tickTimer = window.setInterval(() => {
    attachRemote();
    if (connected) {
      elapsedSec += 1;
      const timerEl = overlay.querySelector('.ag-call-timer');
      if (timerEl) timerEl.textContent = formatDuration(elapsedSec) || '00:00';
    }
  }, 1000);

  const endCall = () => {
    window.clearInterval(tickTimer);
    hooks?.localStream?.getTracks().forEach((t) => t.stop());
    if (hooks?.onHangup) {
      hooks.onHangup();
    } else {
      callsStore.addCall({
        peerName,
        avatarEmoji,
        direction: 'outgoing',
        isVideo,
        timestampMs: Date.now(),
        durationSec: elapsedSec,
      });
    }
    overlay.remove();
  };

  const render = () => {
    clear(overlay);
    const s = callsT();
    overlay.appendChild(remoteAudio);
    overlay.appendChild(
      el(
        'div',
        { class: 'ag-card ag-call-overlay-card' },
        el('div', { class: 'ag-call-modal__badge' }, s.encryptedCall),
        el('div', { class: 'ag-call-modal__avatar' }, avatarEmoji),
        el('h2', { style: 'margin:0;font-size:22px;color:var(--ag-text-primary);' }, peerName),
        el(
          'p',
          { style: 'margin:0;color:var(--ag-text-secondary);font-size:14px;' },
          `${isVideo ? s.startVideoCall : s.startAudioCall} • ${connected ? s.connected : s.calling}`,
        ),
        isVideo ? remoteVideo : el('span', null),
        connected
          ? el('div', { class: 'ag-call-timer' }, formatDuration(elapsedSec) || '00:00')
          : el('span', null),
        el(
          'div',
          { class: 'ag-call-modal__actions', style: 'flex-wrap:wrap;justify-content:center;' },
          el(
            'button',
            {
              class: `ag-pill-btn ${muted ? 'ag-pill-btn--primary' : 'ag-pill-btn--secondary'}`,
              type: 'button',
              onClick: () => {
                muted = !muted;
                hooks?.localStream?.getAudioTracks().forEach((t) => {
                  t.enabled = !muted;
                });
                render();
              },
            },
            muted ? tgIcons.micOff(16) : icons.mic(16),
            muted ? s.unmute : s.mute,
          ),
          el(
            'button',
            {
              class: `ag-pill-btn ${speaker ? 'ag-pill-btn--ghost' : 'ag-pill-btn--secondary'}`,
              type: 'button',
              onClick: () => {
                speaker = !speaker;
                remoteAudio.muted = !speaker;
                render();
              },
            },
            speaker ? tgIcons.unmute(16) : tgIcons.mute(16),
            s.speaker,
          ),
          isVideo
            ? el(
                'button',
                {
                  class: `ag-pill-btn ${cameraEnabled ? 'ag-pill-btn--ghost' : 'ag-pill-btn--secondary'}`,
                  type: 'button',
                  onClick: () => {
                    cameraEnabled = !cameraEnabled;
                    hooks?.localStream?.getVideoTracks().forEach((t) => {
                      t.enabled = cameraEnabled;
                    });
                    render();
                  },
                },
                icons.video(16),
                cameraEnabled ? s.cameraOn : s.cameraOff,
              )
            : null,
          el(
            'button',
            { class: 'ag-call-end-btn', type: 'button', onClick: endCall },
            icons.phone(16),
            s.endCall,
          ),
        ),
      ),
    );
  };

  render();
  document.body.appendChild(overlay);
}
