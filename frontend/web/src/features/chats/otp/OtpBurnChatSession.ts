import { kvStore } from '../../../core/storage/kvStore';
import { chatStore } from '../chatStore';
import { chatScreenT } from '../i18n';
import type { ChatThread } from '../models';

export const SESSION_KIND = 'otp-burn' as const;
const KEY_PADS = 'chats.otp.pads.v1';

interface OtpPad {
  chatId: string;
  pages: string[];
  nextIndex: number;
}

function readPads(): Record<string, OtpPad> {
  return kvStore.getJson<Record<string, OtpPad>>(KEY_PADS, {});
}

function writePads(pads: Record<string, OtpPad>): void {
  kvStore.setJson(KEY_PADS, pads);
}

export function isOtpBurnChat(thread: ChatThread): boolean {
  return Boolean(thread.isOtpBurn) || thread.id.startsWith('otp_');
}

export function isOtpChatId(chatId: string): boolean {
  return chatId.startsWith('otp_');
}

export function ensureOtpPad(chatId: string, pages = 32): OtpPad {
  const pads = readPads();
  if (pads[chatId]) return pads[chatId];
  const generated = Array.from({ length: pages }, () =>
    Array.from(crypto.getRandomValues(new Uint8Array(16)), (b) => b.toString(16).padStart(2, '0')).join(''),
  );
  const pad: OtpPad = { chatId, pages: generated, nextIndex: 0 };
  pads[chatId] = pad;
  writePads(pads);
  return pad;
}

export function pagesLeft(chatId: string): number {
  const pad = readPads()[chatId] ?? ensureOtpPad(chatId);
  return Math.max(0, pad.pages.length - pad.nextIndex);
}

export function consumeOtpPage(chatId: string): string | null {
  const pads = readPads();
  const pad = pads[chatId] ?? ensureOtpPad(chatId);
  if (pad.nextIndex >= pad.pages.length) return null;
  const page = pad.pages[pad.nextIndex];
  pad.nextIndex += 1;
  pads[chatId] = pad;
  writePads(pads);
  const thread = chatStore.getThread(chatId);
  if (thread) {
    const s = chatScreenT();
    thread.statusText = pagesLeft(chatId) > 0 ? s.otpPagesLeft(pagesLeft(chatId)) : s.otpPadBurned;
  }
  return page;
}

export function burnOtpPad(chatId: string): void {
  const pads = readPads();
  delete pads[chatId];
  writePads(pads);
  chatStore.deleteChat(chatId);
}

export function sendLocalOtpMessage(chatId: string, text: string): void {
  const page = consumeOtpPage(chatId);
  if (!page) return;
  chatStore.sendMessage(chatId, text);
}
