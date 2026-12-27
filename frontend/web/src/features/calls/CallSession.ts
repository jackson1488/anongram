import { i18nStore } from '../../core/i18n/i18nStore';
import { relayWsClient, type RelayWsEvent } from '../../core/network/RelayWsClient';
import { showToast } from '../../core/ui/toast';
import { authStore } from '../auth/authStore';
import { denyIf, devicePolicy } from '../settings/devices/remote/data/devicePolicy';
import { blockedUsersStore } from '../chats/user_profile/data/BlockedUsersStore';
import { privacyPolicyStore } from '../settings/privacy/data/PrivacyPolicyStore';
import { callsStore } from './CallsStore';
import { openActiveCallModal, openIncomingCallModal } from './ActiveCallOverlay';

interface ActiveCall {
  callId: string;
  peerId: string;
  peerName: string;
  isVideo: boolean;
  pc: RTCPeerConnection;
  local: MediaStream | null;
  startedAt: number;
  direction: 'incoming' | 'outgoing';
}

let active: ActiveCall | null = null;
let bound = false;
let pendingOffer: { callId: string; senderId: string; payload: Record<string, unknown> } | null = null;
const pendingCandidates: Array<{ callId: string; payload: Record<string, unknown> }> = [];

async function applyOffer(call: ActiveCall, payload: Record<string, unknown>): Promise<void> {
  await call.pc.setRemoteDescription(payload as unknown as RTCSessionDescriptionInit);
  const answer = await call.pc.createAnswer();
  await call.pc.setLocalDescription(answer);
  sendSignal(call.peerId, call.callId, 'answer', answer);
  for (const item of pendingCandidates.filter((c) => c.callId === call.callId)) {
    try {
      await call.pc.addIceCandidate(item.payload as unknown as RTCIceCandidateInit);
    } catch {
      // ignore late candidates
    }
  }
}

function sendSignal(recipientId: string, callId: string, signalType: string, payload: unknown): void {
  relayWsClient.send({
    type: 'call_signal',
    callId,
    recipientId,
    signalType,
    payloadJson: JSON.stringify(payload ?? {}),
  });
}

async function makePc(isVideo: boolean, peerId: string, callId: string): Promise<{ pc: RTCPeerConnection; local: MediaStream }> {
  const pc = new RTCPeerConnection({ iceServers: [{ urls: 'stun:stun.l.google.com:19302' }] });
  const local = await navigator.mediaDevices.getUserMedia({ audio: true, video: isVideo });
  for (const track of local.getTracks()) pc.addTrack(track, local);
  pc.onicecandidate = (ev) => {
    if (ev.candidate) sendSignal(peerId, callId, 'candidate', ev.candidate.toJSON());
  };
  return { pc, local };
}

export async function startOutgoingCall(peerId: string, peerName: string, avatarEmoji: string, isVideo: boolean): Promise<void> {
  if (denyIf('acceptCalls', devicePolicy().acceptCalls)) return;
  if (!/^[0-9a-f]{32,64}$/i.test(peerId)) {
    showToast(
      i18nStore.language === 'ru'
        ? 'Звонок доступен только в личном чате'
        : 'Calls are available only in a direct chat',
    );
    return;
  }
  const callId = crypto.randomUUID();
  const { pc, local } = await makePc(isVideo, peerId, callId);
  active = {
    callId,
    peerId,
    peerName,
    isVideo,
    pc,
    local,
    startedAt: Date.now(),
    direction: 'outgoing',
  };
  sendSignal(peerId, callId, 'invite', { isVideo, peerName: authStore.identity?.displayName ?? '' });
  const offer = await pc.createOffer();
  await pc.setLocalDescription(offer);
  sendSignal(peerId, callId, 'offer', offer);
  openActiveCallModal(peerName, avatarEmoji, isVideo, {
    onHangup: () => hangupActive(),
    getRemoteStream: () => {
      const stream = new MediaStream();
      for (const receiver of pc.getReceivers()) {
        if (receiver.track) stream.addTrack(receiver.track);
      }
      return stream;
    },
    localStream: local,
  });
}

export function hangupActive(notifyPeer = true): void {
  if (!active) return;
  if (notifyPeer) sendSignal(active.peerId, active.callId, 'hangup', {});
  const durationSec = Math.max(0, Math.round((Date.now() - active.startedAt) / 1000));
  callsStore.addCall({
    peerName: active.peerName,
    avatarEmoji: active.isVideo ? '📹' : '📞',
    direction: active.direction,
    isVideo: active.isVideo,
    timestampMs: Date.now(),
    durationSec,
    peerId: active.peerId,
  });
  active.local?.getTracks().forEach((t) => t.stop());
  active.pc.close();
  active = null;
}

async function handleSignal(event: RelayWsEvent): Promise<void> {
  const signalType = typeof event.signalType === 'string' ? event.signalType : '';
  const callId = typeof event.callId === 'string' ? event.callId : '';
  const senderId = typeof event.senderId === 'string' ? event.senderId : '';
  let payload: Record<string, unknown> = {};
  try {
    payload = JSON.parse(typeof event.payloadJson === 'string' ? event.payloadJson : '{}') as Record<string, unknown>;
  } catch {
    payload = {};
  }
  if (!callId || !senderId) return;

  if (signalType === 'invite') {
    if (blockedUsersStore.isBlocked(senderId) || privacyPolicyStore.shouldDeclineIncomingCall(senderId)) {
      sendSignal(senderId, callId, 'hangup', {});
      return;
    }
    if (!devicePolicy().acceptCalls) {
      sendSignal(senderId, callId, 'hangup', {});
      callsStore.addCall({
        peerName: senderId.slice(0, 8),
        avatarEmoji: '📞',
        direction: 'missed',
        isVideo: Boolean(payload.isVideo),
        timestampMs: Date.now(),
        durationSec: 0,
        peerId: senderId,
      });
      return;
    }
    openIncomingCallModal({
      peerName: typeof payload.peerName === 'string' && payload.peerName ? payload.peerName : senderId.slice(0, 8),
      isVideo: Boolean(payload.isVideo),
      onAccept: () => {
        void (async () => {
          const { pc, local } = await makePc(Boolean(payload.isVideo), senderId, callId);
          active = {
            callId,
            peerId: senderId,
            peerName: typeof payload.peerName === 'string' ? payload.peerName : senderId.slice(0, 8),
            isVideo: Boolean(payload.isVideo),
            pc,
            local,
            startedAt: Date.now(),
            direction: 'incoming',
          };
          if (pendingOffer && pendingOffer.callId === callId) {
            await applyOffer(active, pendingOffer.payload);
            pendingOffer = null;
          }
        })();
      },
      onDecline: () => {
        sendSignal(senderId, callId, 'hangup', {});
        callsStore.addCall({
          peerName: senderId.slice(0, 8),
          avatarEmoji: '📞',
          direction: 'missed',
          isVideo: Boolean(payload.isVideo),
          timestampMs: Date.now(),
          durationSec: 0,
          peerId: senderId,
        });
      },
    });
    return;
  }

  if (signalType === 'offer' && payload.type === 'offer') {
    if (!active || active.callId !== callId) {
      pendingOffer = { callId, senderId, payload };
      return;
    }
    await applyOffer(active, payload);
    return;
  }
  if (!active || active.callId !== callId) {
    if (signalType === 'candidate') pendingCandidates.push({ callId, payload });
    return;
  }
  if (signalType === 'answer' && payload.type === 'answer') {
    await active.pc.setRemoteDescription(payload as unknown as RTCSessionDescriptionInit);
  } else if (signalType === 'candidate') {
    try {
      await active.pc.addIceCandidate(payload as unknown as RTCIceCandidateInit);
    } catch {
      // ignore late candidates
    }
  } else if (signalType === 'hangup') {
    hangupActive(false);
  }
}

export function bindCallRelay(): void {
  if (bound) return;
  bound = true;
  relayWsClient.subscribe((_status, event) => {
    if (event?.type === 'call_signal') void handleSignal(event);
  });
}
