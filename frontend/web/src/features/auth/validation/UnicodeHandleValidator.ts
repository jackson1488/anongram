export type HandleValidationError =
  | 'EMPTY'
  | 'TOO_SHORT'
  | 'TOO_LONG'
  | 'CONTAINS_WHITESPACE'
  | 'CONTAINS_AT_SIGN'
  | 'CONTAINS_FORBIDDEN_CHAR'
  | 'INVALID_CHARACTER';

export type HandleValidationResult =
  | { valid: true; raw: string; normalized: string }
  | { valid: false; reason: HandleValidationError };

export const MIN_CODE_POINTS = 2;
export const MAX_CODE_POINTS = 32;

const FORBIDDEN_CODE_POINTS = new Set<number>([
  0x00ad, // Soft hyphen
  0x061c, // Arabic letter mark
  0xfeff, // BOM / zero-width no-break space
]);

const WHITESPACE_OR_SPACE_RE = /^[\s\p{Z}]$/u;
const FORBIDDEN_CATEGORY_RE = /^[\p{Cc}\p{Cf}\p{Co}\p{Cs}\p{Cn}]$/u;
const LETTER_OR_DIGIT_RE = /^[\p{L}\p{N}]$/u;
const COMBINING_MARK_RE = /^\p{M}$/u;

function isForbiddenChar(ch: string, cp: number): boolean {
  if (cp >= 0x200b && cp <= 0x200f) return true;
  if (cp >= 0x202a && cp <= 0x202e) return true;
  if (cp >= 0x2060 && cp <= 0x206f) return true;
  if (FORBIDDEN_CODE_POINTS.has(cp)) return true;
  if ((cp >= 0x0000 && cp <= 0x001f) || (cp >= 0x007f && cp <= 0x009f)) return true;
  if (cp >= 0xd800 && cp <= 0xdfff) return true;
  return FORBIDDEN_CATEGORY_RE.test(ch);
}

function isAllowedCodePoint(ch: string, isFirst: boolean): boolean {
  if (LETTER_OR_DIGIT_RE.test(ch) || ch === '_') return true;
  if (!isFirst && COMBINING_MARK_RE.test(ch)) return true;
  return false;
}

/**
 * Universal AnonGram Unicode handle validator (1:1 port of Android UnicodeHandleValidator.kt).
 */
export function validateHandle(input: string): HandleValidationResult {
  if (input.length === 0) {
    return { valid: false, reason: 'EMPTY' };
  }

  // Reject any whitespace or invisible/forbidden characters before stripping '@'
  for (const ch of input) {
    if (WHITESPACE_OR_SPACE_RE.test(ch) || ch === '\n' || ch === '\r') {
      return { valid: false, reason: 'CONTAINS_WHITESPACE' };
    }
    const cp = ch.codePointAt(0) ?? 0;
    if (isForbiddenChar(ch, cp)) {
      return { valid: false, reason: 'CONTAINS_FORBIDDEN_CHAR' };
    }
  }

  const stripped = input.startsWith('@') ? input.slice(1) : input;
  if (stripped.length === 0) {
    return { valid: false, reason: 'EMPTY' };
  }
  if (stripped.includes('@')) {
    return { valid: false, reason: 'CONTAINS_AT_SIGN' };
  }

  const nfc = stripped.normalize('NFC');
  const codePoints = Array.from(nfc);
  if (codePoints.length < MIN_CODE_POINTS) {
    return { valid: false, reason: 'TOO_SHORT' };
  }
  if (codePoints.length > MAX_CODE_POINTS) {
    return { valid: false, reason: 'TOO_LONG' };
  }

  for (let index = 0; index < codePoints.length; index++) {
    const ch = codePoints[index];
    const cp = ch.codePointAt(0) ?? 0;

    if (WHITESPACE_OR_SPACE_RE.test(ch)) {
      return { valid: false, reason: 'CONTAINS_WHITESPACE' };
    }
    if (isForbiddenChar(ch, cp)) {
      return { valid: false, reason: 'CONTAINS_FORBIDDEN_CHAR' };
    }
    if (!isAllowedCodePoint(ch, index === 0)) {
      return { valid: false, reason: 'INVALID_CHARACTER' };
    }
  }

  return {
    valid: true,
    raw: stripped,
    normalized: nfc.toLowerCase(),
  };
}

export function normalizeHandleOrNull(input: string): string | null {
  const result = validateHandle(input);
  return result.valid ? result.normalized : null;
}

export function isValidHandle(input: string): boolean {
  return validateHandle(input).valid;
}
