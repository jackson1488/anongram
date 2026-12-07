import { BIP39_WORDLIST } from './bip39Wordlist';

const WORDS = BIP39_WORDLIST;
const WORD_INDEX = new Map<string, number>(WORDS.map((w, i) => [w, i]));

async function sha256(bytes: Uint8Array): Promise<Uint8Array> {
  const buf = new Uint8Array(bytes).buffer;
  return new Uint8Array(await crypto.subtle.digest('SHA-256', buf));
}

async function generateWords(entropyBytes: 16 | 32): Promise<string[]> {
  const entropy = new Uint8Array(entropyBytes);
  crypto.getRandomValues(entropy);
  const hash = await sha256(entropy);
  const checksumBits = entropyBytes / 4; // 4 bits for 16 bytes (128-bit), 8 bits for 32 bytes (256-bit)
  let bits = '';
  for (const b of entropy) bits += b.toString(2).padStart(8, '0');
  bits += hash[0].toString(2).padStart(8, '0').slice(0, checksumBits);
  const wordCount = (entropyBytes * 8 + checksumBits) / 11;
  const out: string[] = [];
  for (let i = 0; i < wordCount; i++) {
    out.push(WORDS[parseInt(bits.slice(i * 11, i * 11 + 11), 2)]);
  }
  return out;
}

async function validateWordsWithLength(
  words: string[],
  expectedCount: 12 | 24,
): Promise<boolean> {
  if (words.length !== expectedCount) return false;
  let bits = '';
  for (const w of words) {
    const idx = WORD_INDEX.get(w.trim().toLowerCase());
    if (idx === undefined) return false;
    bits += idx.toString(2).padStart(11, '0');
  }
  const entropyBytes = expectedCount === 24 ? 32 : 16;
  const checksumBits = expectedCount === 24 ? 8 : 4;
  const entropyBits = entropyBytes * 8;
  const entropy = new Uint8Array(entropyBytes);
  for (let i = 0; i < entropyBytes; i++) {
    entropy[i] = parseInt(bits.slice(i * 8, i * 8 + 8), 2);
  }
  const hash = await sha256(entropy);
  const expectedChecksum = hash[0].toString(2).padStart(8, '0').slice(0, checksumBits);
  return expectedChecksum === bits.slice(entropyBits, entropyBits + checksumBits);
}

/** 256-bit entropy + 8-bit SHA-256 checksum -> 24 words (BIP-39). */
export async function generate24Words(): Promise<string[]> {
  return generateWords(32);
}

/** 128-bit entropy + 4-bit SHA-256 checksum -> 12 words (BIP-39, backwards compat). */
export async function generate12Words(): Promise<string[]> {
  return generateWords(16);
}

export function normalizeSeed(raw: string): string[] {
  return raw
    .trim()
    .toLowerCase()
    .split(/\s+/)
    .filter(Boolean);
}

export function findSuggestions(prefix: string, limit = 6): string[] {
  const clean = prefix.trim().toLowerCase();
  if (clean.length < 1) return [];
  return WORDS.filter((w) => w.startsWith(clean)).slice(0, limit);
}

export function isValidWord(word: string): boolean {
  return WORD_INDEX.has(word.trim().toLowerCase());
}

/** Validates 24 known BIP-39 words and the 8-bit SHA-256 checksum. */
export async function validateMnemonic24(words: string[]): Promise<boolean> {
  return validateWordsWithLength(words, 24);
}

/** Validates 24-word or 12-word BIP-39 mnemonic and its checksum. */
export async function validateMnemonic(words: string[]): Promise<boolean> {
  if (words.length === 24) return validateWordsWithLength(words, 24);
  if (words.length === 12) return validateWordsWithLength(words, 12);
  return false;
}
