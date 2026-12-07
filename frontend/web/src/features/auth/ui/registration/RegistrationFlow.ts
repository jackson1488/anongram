import { BIP39_WORDLIST } from '../../../../core/crypto/bip39Wordlist';
import { deriveIdentity, type UserIdentity } from '../../../../core/crypto/identity';
import { copyToClipboard, el } from '../../../../core/ui/dom';
import { icons, tgIcons } from '../../../../core/ui/icons';
import { showToast } from '../../../../core/ui/toast';
import { AuthRemoteApi, HttpApiException, isNetworkFailure } from '../../api/AuthRemoteApi';
import { authT, type AuthStrings } from '../../i18n';
import { validateHandle, type HandleValidationError } from '../../validation/UnicodeHandleValidator';

export type RegistrationStep = 'handle' | 'password' | 'seed' | 'quiz' | 'pin' | 'orb';

export interface RegistrationResult {
  identity: UserIdentity;
  handle: string | null;
  password: string | null;
  pin: string | null;
  pendingServerSync: boolean;
}

export interface RegistrationNetworkParams {
  identity: UserIdentity;
  handle: string | null;
  password: string | null;
  pin: string | null;
}

export interface RegistrationFlowProps {
  onBackToWelcome: () => void;
  onGoToLogin: () => void;
  onComplete: (result: RegistrationResult) => Promise<void> | void;
  onRegisterNetwork?: (params: RegistrationNetworkParams) => Promise<void>;
}

type CleanableElement = HTMLElement & { __cleanup?: () => void };

const STEPS_ORDER: readonly RegistrationStep[] = ['handle', 'password', 'seed', 'quiz', 'pin', 'orb'];
const HANDLE_CHECK_DEBOUNCE_MS = 350;
const MIN_PASSWORD_LENGTH = 6;
const QUIZ_COUNT = 4;
const QUIZ_DECOY_COUNT = 5;
const PIN_LENGTH = 4;

/** 256-bit entropy + 8-bit SHA-256 checksum -> 24 English BIP-39 words. */
async function generate24Words(): Promise<string[]> {
  const entropy = new Uint8Array(32);
  crypto.getRandomValues(entropy);
  const digest = new Uint8Array(await crypto.subtle.digest('SHA-256', entropy));
  let bits = '';
  for (const byte of entropy) {
    bits += byte.toString(2).padStart(8, '0');
  }
  bits += digest[0].toString(2).padStart(8, '0');
  const words: string[] = [];
  for (let i = 0; i < 24; i++) {
    const idx = parseInt(bits.slice(i * 11, i * 11 + 11), 2);
    words.push(BIP39_WORDLIST[idx]);
  }
  return words;
}

function downloadTextFile(filename: string, content: string): void {
  const blob = new Blob([content], { type: 'text/plain;charset=utf-8' });
  const url = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = url;
  link.download = filename;
  document.body.appendChild(link);
  link.click();
  link.remove();
  window.setTimeout(() => URL.revokeObjectURL(url), 1000);
}

function shuffleArray<T>(items: readonly T[]): T[] {
  const arr = [...items];
  for (let i = arr.length - 1; i > 0; i--) {
    const j = Math.floor(Math.random() * (i + 1));
    [arr[i], arr[j]] = [arr[j], arr[i]];
  }
  return arr;
}

function pickQuizTargets(totalWords: number, count: number): number[] {
  const indices = Array.from({ length: totalWords }, (_, i) => i);
  return shuffleArray(indices)
    .slice(0, count)
    .sort((a, b) => a - b);
}

function pickDecoyWords(exclude: Set<string>, count: number): string[] {
  const decoys: string[] = [];
  while (decoys.length < count) {
    const word = BIP39_WORDLIST[Math.floor(Math.random() * BIP39_WORDLIST.length)];
    if (!exclude.has(word) && !decoys.includes(word)) {
      decoys.push(word);
    }
  }
  return decoys;
}

function mapHandleError(reason: HandleValidationError, t: AuthStrings): string {
  switch (reason) {
    case 'TOO_SHORT':
      return t.handleErrTooShort;
    case 'TOO_LONG':
      return t.handleErrTooLong;
    case 'CONTAINS_WHITESPACE':
      return t.handleErrWhitespace;
    case 'CONTAINS_AT_SIGN':
      return t.handleErrAtSign;
    case 'CONTAINS_FORBIDDEN_CHAR':
      return t.handleErrForbidden;
    case 'INVALID_CHARACTER':
      return t.handleErrInvalidChar;
    default:
      return '';
  }
}

function createStepHeader(
  title: string,
  stepIndex: number,
  onBack: (() => void) | null,
  t: AuthStrings,
): HTMLElement {
  const dots = STEPS_ORDER.map((_, idx) => {
    const cls =
      idx < stepIndex
        ? 'ag-reg-step-dot is-done'
        : idx === stepIndex
          ? 'ag-reg-step-dot is-active'
          : 'ag-reg-step-dot';
    return el('span', { class: cls });
  });

  return el(
    'div',
    { class: 'ag-auth-toolbar' },
    onBack
      ? el(
          'button',
          {
            type: 'button',
            class: 'ag-icon-btn',
            'aria-label': t.backContentDescription,
            onClick: onBack,
          },
          icons.back(22),
        )
      : null,
    el('h2', null, title),
    el('div', { class: 'ag-reg-step-bar', 'aria-hidden': 'true' }, ...dots),
  );
}

/**
 * 6-step Android-parity Registration Flow:
 * 0: Handle -> 1: Account Password -> 2: 24-word Seed Export -> 3: 4-word Quiz -> 4: App Lock PIN -> 5: Stealth Orb.
 */
export function createRegistrationFlow(props: RegistrationFlowProps): HTMLElement {
  const root = el('div', { class: 'ag-auth-container' }) as CleanableElement;

  let currentStep: RegistrationStep = 'handle';
  let stepCleanup: (() => void) | null = null;

  // Persistent flow state across steps
  let handleRaw = '';
  let normalizedHandle: string | null = null;
  let passwordValue: string | null = null;
  let draftIdentity: UserIdentity | null = null;
  let seedDownloaded = false;
  let keyDownloaded = false;
  let seedConfirmed = false;
  let pinValue: string | null = null;

  const setStep = (next: RegistrationStep) => {
    stepCleanup?.();
    stepCleanup = null;
    currentStep = next;
    renderCurrentStep();
  };

  // =========================================================================
  // Step 0: Handle
  // =========================================================================
  const renderHandleStep = () => {
    const t = authT();
    let debounceTimer: number | undefined;
    let checkSeq = 0;
    let canContinue = false;

    const statusLine = el('div', { class: 'ag-reg-status' }, t.handleStepCaption);
    const continueBtn = el(
      'button',
      {
        type: 'button',
        class: 'ag-cta-gradient',
        disabled: true,
        onClick: () => {
          if (!canContinue) return;
          setStep('password');
        },
      },
      t.handleContinueButton,
    ) as HTMLButtonElement;

    const setStatus = (text: string, tone: 'neutral' | 'checking' | 'ok' | 'warning' | 'error') => {
      statusLine.className = `ag-reg-status${tone === 'neutral' ? '' : ` is-${tone}`}`;
      statusLine.textContent = text;
    };

    const runValidation = (raw: string) => {
      handleRaw = raw;
      if (debounceTimer !== undefined) {
        window.clearTimeout(debounceTimer);
        debounceTimer = undefined;
      }
      checkSeq += 1;
      const mySeq = checkSeq;

      if (!raw.trim()) {
        normalizedHandle = null;
        canContinue = false;
        continueBtn.disabled = true;
        setStatus(t.handleStepCaption, 'neutral');
        return;
      }

      const res = validateHandle(raw);
      if (!res.valid) {
        normalizedHandle = null;
        canContinue = false;
        continueBtn.disabled = true;
        setStatus(mapHandleError(res.reason, t), 'error');
        return;
      }

      normalizedHandle = res.normalized;
      canContinue = false;
      continueBtn.disabled = true;
      setStatus(t.handleChecking, 'checking');

      debounceTimer = window.setTimeout(async () => {
        try {
          const remote = await AuthRemoteApi.checkHandle(res.normalized);
          if (mySeq !== checkSeq) return;
          if (!remote.valid) {
            canContinue = false;
            continueBtn.disabled = true;
            setStatus(t.handleErrInvalidChar, 'error');
            return;
          }
          if (remote.available) {
            canContinue = true;
            continueBtn.disabled = false;
            setStatus(t.handleAvailable, 'ok');
          } else {
            canContinue = false;
            continueBtn.disabled = true;
            setStatus(t.handleTaken, 'error');
          }
        } catch (err) {
          if (mySeq !== checkSeq) return;
          if (isNetworkFailure(err) || !navigator.onLine) {
            canContinue = true;
            continueBtn.disabled = false;
            setStatus(t.handleAvailableOffline, 'warning');
          } else {
            // Unexpected non-network error -> still allow offline fallback or show error
            canContinue = true;
            continueBtn.disabled = false;
            setStatus(t.handleAvailableOffline, 'warning');
          }
        }
      }, HANDLE_CHECK_DEBOUNCE_MS);
    };

    // Created once; never recreated while typing
    const input = el('input', {
      type: 'text',
      class: 'ag-input',
      value: handleRaw,
      placeholder: t.handleStepInputPlaceholder,
      autocomplete: 'off',
      autocapitalize: 'none',
      spellcheck: 'false',
      onInput: (e: Event) => {
        runValidation((e.target as HTMLInputElement).value);
      },
      onKeydown: (e: Event) => {
        if ((e as KeyboardEvent).key === 'Enter' && canContinue) {
          setStep('password');
        }
      },
    }) as HTMLInputElement;

    if (handleRaw) {
      runValidation(handleRaw);
    }

    root.replaceChildren(
      el(
        'div',
        { class: 'ag-reg-body' },
        createStepHeader(t.handleStepTitle, 0, props.onBackToWelcome, t),
        input,
        statusLine,
      ),
      el(
        'div',
        { class: 'ag-auth-bottom' },
        continueBtn,
        el(
          'button',
          {
            type: 'button',
            class: 'ag-cta-outline',
            onClick: () => {
              handleRaw = '';
              normalizedHandle = null;
              setStep('password');
            },
          },
          t.handleSkipButton,
        ),
        el(
          'button',
          {
            type: 'button',
            class: 'ag-reg-link-btn',
            onClick: props.onGoToLogin,
          },
          t.handleAlreadyHaveAccount,
        ),
      ),
    );

    window.setTimeout(() => input.focus(), 0);
    stepCleanup = () => {
      if (debounceTimer !== undefined) {
        window.clearTimeout(debounceTimer);
      }
      checkSeq += 1;
    };
  };

  // =========================================================================
  // Step 1: Account Password
  // =========================================================================
  const renderPasswordStep = () => {
    const t = authT();
    let pass = passwordValue ?? '';
    let confirm = passwordValue ?? '';
    let showPass = false;
    let showConfirm = false;

    const statusLine = el('div', { class: 'ag-reg-status' });
    const continueBtn = el(
      'button',
      {
        type: 'button',
        class: 'ag-cta-gradient',
        disabled: true,
        onClick: () => {
          passwordValue = pass;
          setStep('seed');
        },
      },
      t.passwordContinueButton,
    ) as HTMLButtonElement;

    const passInput = el('input', {
      type: 'password',
      class: 'ag-input',
      value: pass,
      placeholder: t.passwordInputPlaceholder,
      autocomplete: 'new-password',
      onInput: (e: Event) => {
        pass = (e.target as HTMLInputElement).value;
        validatePasswords();
      },
    }) as HTMLInputElement;

    const confirmInput = el('input', {
      type: 'password',
      class: 'ag-input',
      value: confirm,
      placeholder: t.passwordConfirmPlaceholder,
      autocomplete: 'new-password',
      onInput: (e: Event) => {
        confirm = (e.target as HTMLInputElement).value;
        validatePasswords();
      },
      onKeydown: (e: Event) => {
        if ((e as KeyboardEvent).key === 'Enter' && !continueBtn.disabled) {
          passwordValue = pass;
          setStep('seed');
        }
      },
    }) as HTMLInputElement;

    const passEyeBtn = el('button', {
      type: 'button',
      class: 'ag-reg-input-action',
      'aria-label': t.passwordShowDesc,
      onClick: () => {
        showPass = !showPass;
        passInput.type = showPass ? 'text' : 'password';
        passEyeBtn.setAttribute('aria-label', showPass ? t.passwordHideDesc : t.passwordShowDesc);
        passEyeBtn.replaceChildren(showPass ? tgIcons.eyeOff(18) : tgIcons.eye(18));
      },
    }, tgIcons.eye(18));

    const confirmEyeBtn = el('button', {
      type: 'button',
      class: 'ag-reg-input-action',
      'aria-label': t.passwordShowDesc,
      onClick: () => {
        showConfirm = !showConfirm;
        confirmInput.type = showConfirm ? 'text' : 'password';
        confirmEyeBtn.setAttribute('aria-label', showConfirm ? t.passwordHideDesc : t.passwordShowDesc);
        confirmEyeBtn.replaceChildren(showConfirm ? tgIcons.eyeOff(18) : tgIcons.eye(18));
      },
    }, tgIcons.eye(18));

    const validatePasswords = () => {
      if (!pass && !confirm) {
        statusLine.className = 'ag-reg-status';
        statusLine.textContent = '';
        continueBtn.disabled = true;
        return;
      }
      if (/\s/.test(pass) || /\s/.test(confirm)) {
        statusLine.className = 'ag-reg-status is-error';
        statusLine.textContent = t.passwordWhitespaceError;
        continueBtn.disabled = true;
        return;
      }
      if (pass.length < MIN_PASSWORD_LENGTH) {
        statusLine.className = 'ag-reg-status is-error';
        statusLine.textContent = t.passwordTooShortError;
        continueBtn.disabled = true;
        return;
      }
      if (confirm !== pass) {
        statusLine.className = 'ag-reg-status is-error';
        statusLine.textContent = t.passwordMismatchError;
        continueBtn.disabled = true;
        return;
      }
      statusLine.className = 'ag-reg-status is-ok';
      statusLine.textContent = '';
      continueBtn.disabled = false;
    };

    validatePasswords();

    root.replaceChildren(
      el(
        'div',
        { class: 'ag-reg-body' },
        createStepHeader(t.passwordStepTitle, 1, () => setStep('handle'), t),
        el('p', { class: 'ag-auth-desc' }, t.passwordStepDesc),
        el('div', { class: 'ag-reg-input-wrap' }, passInput, passEyeBtn),
        el('div', { class: 'ag-reg-input-wrap' }, confirmInput, confirmEyeBtn),
        statusLine,
      ),
      el(
        'div',
        { class: 'ag-auth-bottom' },
        continueBtn,
        el(
          'button',
          {
            type: 'button',
            class: 'ag-cta-outline',
            onClick: () => {
              passwordValue = null;
              setStep('seed');
            },
          },
          t.passwordSkipButton,
        ),
      ),
    );

    window.setTimeout(() => passInput.focus(), 0);
  };

  // =========================================================================
  // Step 2: 24-Word Seed Export
  // =========================================================================
  const renderSeedStep = () => {
    const t = authT();
    let cancelled = false;

    const contentHost = el('div', { class: 'ag-reg-body' }, createStepHeader(t.seedExportTitle, 2, () => setStep('password'), t));
    const bottomHost = el('div', { class: 'ag-auth-bottom' });
    root.replaceChildren(contentHost, bottomHost);

    const mountSeedUi = (identity: UserIdentity) => {
      if (cancelled) return;

      const continueBtn = el(
        'button',
        {
          type: 'button',
          class: 'ag-cta-gradient',
          disabled: !(seedConfirmed || (seedDownloaded && keyDownloaded)),
          onClick: () => setStep('quiz'),
        },
        t.seedExportContinueButton,
      ) as HTMLButtonElement;

      const gateHint = el('div', { class: 'ag-gate-hint' }, t.seedExportGateHint);

      const updateGate = () => {
        const unlocked = seedConfirmed || (seedDownloaded && keyDownloaded);
        continueBtn.disabled = !unlocked;
        gateHint.style.display = unlocked ? 'none' : 'block';
      };

      const downloadSeedBtn = el(
        'button',
        {
          type: 'button',
          class: `ag-seed-action-btn${seedDownloaded ? ' is-saved' : ''}`,
          onClick: () => {
            const lines = [
              'AnonGram Secret Recovery Phrase (24 words BIP-39)',
              `Public ID: ${identity.publicId}`,
              '',
              ...identity.seedPhrase.map((w, i) => `${i + 1}. ${w}`),
              '',
            ];
            downloadTextFile(t.seedExportDefaultFileName, lines.join('\n'));
            seedDownloaded = true;
            downloadSeedBtn.classList.add('is-saved');
            downloadSeedBtn.replaceChildren(
              icons.check(16),
              `${t.seedExportDownloadSeed} · ${t.seedExportSavedFileBadge}`,
            );
            updateGate();
          },
        },
        seedDownloaded ? icons.check(16) : tgIcons.download(16),
        seedDownloaded ? `${t.seedExportDownloadSeed} · ${t.seedExportSavedFileBadge}` : t.seedExportDownloadSeed,
      );

      const downloadKeyBtn = el(
        'button',
        {
          type: 'button',
          class: `ag-seed-action-btn${keyDownloaded ? ' is-saved' : ''}`,
          onClick: () => {
            const lines = [
              'AnonGram Identity Key',
              `Public ID: ${identity.publicId}`,
              `Handle: ${normalizedHandle ? `@${normalizedHandle}` : identity.username}`,
              `Fingerprint: ${identity.fingerprint}`,
              `Ed25519: ${identity.ed25519PublicKey}`,
              '',
            ];
            downloadTextFile(t.keyExportDefaultFileName, lines.join('\n'));
            keyDownloaded = true;
            downloadKeyBtn.classList.add('is-saved');
            downloadKeyBtn.replaceChildren(
              icons.check(16),
              `${t.seedExportDownloadKey} · ${t.seedExportSavedFileBadge}`,
            );
            updateGate();
          },
        },
        keyDownloaded ? icons.check(16) : tgIcons.key(16),
        keyDownloaded ? `${t.seedExportDownloadKey} · ${t.seedExportSavedFileBadge}` : t.seedExportDownloadKey,
      );

      const copyAllBtn = el(
        'button',
        {
          type: 'button',
          class: 'ag-seed-action-btn ag-seed-action-btn--full',
          onClick: async () => {
            await copyToClipboard(identity.seedPhrase.join(' '));
            showToast(t.seedExportCopiedToast);
          },
        },
        icons.copy(16),
        t.seedExportCopyAll,
      );

      const confirmCheckbox = el('input', {
        type: 'checkbox',
        checked: seedConfirmed,
        onChange: (e: Event) => {
          seedConfirmed = (e.target as HTMLInputElement).checked;
          updateGate();
        },
      }) as HTMLInputElement;

      contentHost.replaceChildren(
        createStepHeader(t.seedExportTitle, 2, () => setStep('password'), t),
        el('div', { class: 'ag-warning-banner' }, t.seedExportWarning),
        el(
          'div',
          { class: 'ag-public-id-card' },
          el(
            'div',
            { class: 'ag-public-id-card__head' },
            el('span', { class: 'ag-public-id-card__label' }, t.seedExportPublicKeyLabel),
            el(
              'button',
              {
                type: 'button',
                class: 'ag-icon-btn',
                style: 'width:32px;height:32px;',
                'aria-label': t.seedExportCopyAll,
                onClick: async () => {
                  await copyToClipboard(identity.publicId);
                  showToast(t.seedExportCopiedToast);
                },
              },
              icons.copy(16),
            ),
          ),
          el('div', { class: 'ag-public-id-card__value' }, identity.publicId),
          el('div', { class: 'ag-public-id-card__caption' }, t.seedExportPublicIdCaption),
        ),
        el('span', { class: 'ag-public-id-card__label' }, t.seedExportWordsHeader),
        el(
          'div',
          { class: 'ag-seed-grid--24' },
          ...identity.seedPhrase.map((word, idx) =>
            el('div', { class: 'ag-seed-word' }, el('span', null, `${idx + 1}.`), el('strong', null, word)),
          ),
        ),
        el('div', { class: 'ag-seed-actions-row' }, downloadSeedBtn, downloadKeyBtn, copyAllBtn),
      );

      bottomHost.replaceChildren(
        el('label', { class: 'ag-checkbox-row' }, confirmCheckbox, el('span', null, t.seedExportConfirmCheckbox)),
        gateHint,
        continueBtn,
      );

      updateGate();
    };

    if (draftIdentity) {
      mountSeedUi(draftIdentity);
    } else {
      void (async () => {
        const words = await generate24Words();
        const displayName = normalizedHandle || 'GhostWalker';
        const identity = await deriveIdentity(words, displayName, normalizedHandle || '', 0);
        if (!cancelled) {
          draftIdentity = identity;
          mountSeedUi(identity);
        }
      })();
    }

    stepCleanup = () => {
      cancelled = true;
    };
  };

  // =========================================================================
  // Step 3: 4-Word Quiz
  // =========================================================================
  const renderQuizStep = () => {
    const identity = draftIdentity;
    if (!identity) {
      setStep('seed');
      return;
    }

    const t = authT();
    let targets: number[] = [];
    let selected: Array<string | null> = [null, null, null, null];
    let chips: string[] = [];
    let errorMsg = '';

    const slotsHost = el('div', { class: 'ag-quiz-slots' });
    const chipsHost = el('div', { class: 'ag-quiz-chips' });
    const errorHost = el('div', { class: 'ag-auth-error' });
    const continueBtn = el(
      'button',
      {
        type: 'button',
        class: 'ag-cta-gradient',
        disabled: true,
        onClick: () => setStep('pin'),
      },
      t.quizContinueButton,
    ) as HTMLButtonElement;

    const dealRound = (errText = '') => {
      targets = pickQuizTargets(identity.seedPhrase.length, QUIZ_COUNT);
      selected = [null, null, null, null];
      const targetWords = targets.map((i) => identity.seedPhrase[i]);
      const decoys = pickDecoyWords(new Set(targetWords), QUIZ_DECOY_COUNT);
      chips = shuffleArray([...targetWords, ...decoys]);
      errorMsg = errText;
      renderQuizContent();
    };

    const renderQuizContent = () => {
      const nextEmptyIdx = selected.findIndex((w) => w === null);
      const allCorrect =
        nextEmptyIdx === -1 &&
        targets.every((wordIdx, slotIdx) => selected[slotIdx] === identity.seedPhrase[wordIdx]);

      continueBtn.disabled = !allCorrect;
      errorHost.textContent = errorMsg;

      slotsHost.replaceChildren(
        ...targets.map((wordIdx, slotIdx) => {
          const picked = selected[slotIdx];
          const isActive = slotIdx === nextEmptyIdx;
          const cls = `ag-quiz-slot${picked ? ' is-filled' : ''}${isActive ? ' is-active' : ''}`;
          return el(
            'button',
            {
              type: 'button',
              class: cls,
              onClick: () => {
                if (!picked) return;
                selected[slotIdx] = null;
                errorMsg = '';
                renderQuizContent();
              },
            },
            el('span', { class: 'ag-quiz-slot__idx' }, `${t.quizPromptPrefix}${wordIdx + 1}`),
            el('span', { class: 'ag-quiz-slot__word' }, picked ?? '••••••'),
          );
        }),
      );

      // Count how many times each word is currently placed in slots (in case of duplicates)
      const usedCounts = new Map<string, number>();
      for (const w of selected) {
        if (w) usedCounts.set(w, (usedCounts.get(w) ?? 0) + 1);
      }

      chipsHost.replaceChildren(
        ...chips.map((word) => {
          const used = usedCounts.get(word) ?? 0;
          if (used > 0) {
            usedCounts.set(word, used - 1);
          }
          const isUsed = used > 0;
          return el(
            'button',
            {
              type: 'button',
              class: `ag-quiz-chip${isUsed ? ' is-used' : ''}`,
              disabled: isUsed,
              onClick: () => {
                const idx = selected.findIndex((w) => w === null);
                if (idx === -1) return;
                selected[idx] = word;
                errorMsg = '';

                if (selected.every((w) => w !== null)) {
                  const ok = targets.every((wordIdx, slotIdx) => selected[slotIdx] === identity.seedPhrase[wordIdx]);
                  if (!ok) {
                    slotsHost.classList.remove('is-shaking');
                    void slotsHost.offsetWidth;
                    slotsHost.classList.add('is-shaking');
                    dealRound(t.quizWrongReshuffled);
                    return;
                  }
                }
                renderQuizContent();
              },
            },
            word,
          );
        }),
      );
    };

    root.replaceChildren(
      el(
        'div',
        { class: 'ag-reg-body' },
        createStepHeader(t.quizVerifyTitle, 3, () => setStep('seed'), t),
        el('p', { class: 'ag-auth-desc' }, t.quizSubtitle),
        slotsHost,
        chipsHost,
        errorHost,
      ),
      el('div', { class: 'ag-auth-bottom' }, continueBtn),
    );

    dealRound();
  };

  // =========================================================================
  // Step 4: App Lock PIN
  // =========================================================================
  const renderPinStep = () => {
    const t = authT();
    let mode: 'enter' | 'confirm' = 'enter';
    let firstPin = '';
    let currentPin = '';
    let mismatchError = '';
    let transitionTimer: number | undefined;

    const titleHost = el('h2', null, t.appPinStepTitle);
    const headerRow = el(
      'div',
      { class: 'ag-auth-toolbar' },
      el(
        'button',
        {
          type: 'button',
          class: 'ag-icon-btn',
          'aria-label': t.backContentDescription,
          onClick: () => setStep('quiz'),
        },
        icons.back(22),
      ),
      titleHost,
      el(
        'div',
        { class: 'ag-reg-step-bar', 'aria-hidden': 'true' },
        ...STEPS_ORDER.map((_, idx) =>
          el('span', {
            class: idx < 4 ? 'ag-reg-step-dot is-done' : idx === 4 ? 'ag-reg-step-dot is-active' : 'ag-reg-step-dot',
          }),
        ),
      ),
    );

    const dotsHost = el('div', { class: 'ag-pin-dots' });
    const errorHost = el('div', { class: 'ag-auth-error' });
    const continueBtn = el(
      'button',
      {
        type: 'button',
        class: 'ag-cta-gradient',
        disabled: true,
        onClick: () => {
          pinValue = firstPin;
          setStep('orb');
        },
      },
      t.appPinContinueButton,
    ) as HTMLButtonElement;

    const updatePinUi = () => {
      titleHost.textContent = mode === 'enter' ? t.appPinStepTitle : t.appPinStepConfirmTitle;
      errorHost.textContent = mismatchError;
      dotsHost.replaceChildren(
        ...Array.from({ length: PIN_LENGTH }, (_, idx) =>
          el('span', { class: `ag-pin-dot${idx < currentPin.length ? ' is-filled' : ''}` }),
        ),
      );
      continueBtn.disabled = !(mode === 'confirm' && currentPin.length === PIN_LENGTH && currentPin === firstPin);
    };

    const pushDigit = (digit: string) => {
      if (transitionTimer !== undefined || currentPin.length >= PIN_LENGTH) return;
      mismatchError = '';
      currentPin += digit;
      updatePinUi();

      if (currentPin.length === PIN_LENGTH) {
        if (mode === 'enter') {
          firstPin = currentPin;
          transitionTimer = window.setTimeout(() => {
            transitionTimer = undefined;
            mode = 'confirm';
            currentPin = '';
            updatePinUi();
          }, 150);
        } else if (currentPin !== firstPin) {
          dotsHost.classList.remove('is-shaking');
          void dotsHost.offsetWidth;
          dotsHost.classList.add('is-shaking');
          mismatchError = t.appPinMismatchError;
          transitionTimer = window.setTimeout(() => {
            transitionTimer = undefined;
            mode = 'enter';
            firstPin = '';
            currentPin = '';
            updatePinUi();
          }, 360);
        }
      }
    };

    const popDigit = () => {
      if (transitionTimer !== undefined || currentPin.length === 0) return;
      mismatchError = '';
      currentPin = currentPin.slice(0, -1);
      updatePinUi();
    };

    const keypadRows = ['1', '2', '3', '4', '5', '6', '7', '8', '9', '', '0', 'erase'];
    const keypad = el(
      'div',
      { class: 'ag-pin-keypad' },
      ...keypadRows.map((key) => {
        if (key === '') {
          return el('div', { class: 'ag-pin-key ag-pin-key--ghost', 'aria-hidden': 'true' });
        }
        if (key === 'erase') {
          return el(
            'button',
            {
              type: 'button',
              class: 'ag-pin-key ag-pin-key--ghost',
              'aria-label': t.appPinEraseDesc,
              onClick: popDigit,
            },
            tgIcons.arrowLeft(22),
          );
        }
        return el(
          'button',
          {
            type: 'button',
            class: 'ag-pin-key',
            onClick: () => pushDigit(key),
          },
          key,
        );
      }),
    );

    const onKeydown = (e: KeyboardEvent) => {
      if (/^[0-9]$/.test(e.key)) {
        e.preventDefault();
        pushDigit(e.key);
      } else if (e.key === 'Backspace') {
        e.preventDefault();
        popDigit();
      } else if (e.key === 'Enter' && !continueBtn.disabled) {
        e.preventDefault();
        pinValue = firstPin;
        setStep('orb');
      }
    };
    window.addEventListener('keydown', onKeydown);

    updatePinUi();

    root.replaceChildren(
      el(
        'div',
        { class: 'ag-reg-body' },
        headerRow,
        el('p', { class: 'ag-auth-desc' }, t.appPinStepDesc),
        dotsHost,
        errorHost,
        keypad,
      ),
      el(
        'div',
        { class: 'ag-auth-bottom' },
        continueBtn,
        el(
          'button',
          {
            type: 'button',
            class: 'ag-cta-outline',
            onClick: () => {
              pinValue = null;
              setStep('orb');
            },
          },
          t.appPinSkipButton,
        ),
      ),
    );

    stepCleanup = () => {
      window.removeEventListener('keydown', onKeydown);
      if (transitionTimer !== undefined) {
        window.clearTimeout(transitionTimer);
      }
    };
  };

  // =========================================================================
  // Step 5: Stealth Shield Orb + Network Registration
  // =========================================================================
  const renderOrbStep = () => {
    const identity = draftIdentity;
    if (!identity) {
      setStep('seed');
      return;
    }

    const t = authT();
    let cancelled = false;
    let timerIds: number[] = [];
    let rafId = 0;

    const orbSize = 240;
    const dpr = Math.min(2, window.devicePixelRatio || 1);
    const orbCanvas = el('canvas', {
      class: 'ag-orb-canvas',
      width: orbSize * dpr,
      height: orbSize * dpr,
      'aria-hidden': 'true',
    }) as HTMLCanvasElement;

    const orbWrap = el(
      'div',
      { class: 'ag-orb-wrap' },
      el('div', { class: 'ag-orb-glow' }),
      orbCanvas,
      el('div', { class: 'ag-orb-core' }, icons.shield(44)),
    );
    const percentHost = el('div', { class: 'ag-orb-percent' }, '0%');
    const phaseHost = el('div', { class: 'ag-orb-phase' }, t.orbPhaseEntropy);
    const sheetHost = el('div', { class: 'ag-orb-sheet-host' });

    const schedule = (fn: () => void, ms: number) => {
      const id = window.setTimeout(fn, ms);
      timerIds.push(id);
      return id;
    };

    const stopRaf = () => {
      if (rafId) {
        cancelAnimationFrame(rafId);
        rafId = 0;
      }
    };

    const colorWithAlpha = (raw: string, alpha: number): string => {
      const c = raw.trim();
      if (c.startsWith('#')) {
        let hex = c.slice(1);
        if (hex.length === 3) {
          hex = hex
            .split('')
            .map((ch) => ch + ch)
            .join('');
        }
        if (hex.length === 6) {
          const r = parseInt(hex.slice(0, 2), 16);
          const g = parseInt(hex.slice(2, 4), 16);
          const b = parseInt(hex.slice(4, 6), 16);
          return `rgba(${r}, ${g}, ${b}, ${alpha})`;
        }
      }
      const rgbMatch = c.match(/^rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)/i);
      if (rgbMatch) {
        return `rgba(${rgbMatch[1]}, ${rgbMatch[2]}, ${rgbMatch[3]}, ${alpha})`;
      }
      return c;
    };

    const phaseForPercent = (pct: number): string => {
      if (pct < 20) return t.orbPhaseEntropy;
      if (pct < 42) return t.orbPhaseWords;
      if (pct < 66) return t.orbPhaseKeys;
      if (pct < 84) return t.orbPhasePublicId;
      if (pct < 100) return t.orbPhaseRegister;
      return t.orbPhaseComplete;
    };

    interface OrbParticle {
      angle: number;
      orbit: number;
      speed: number;
      size: number;
      phase: number;
      alpha: number;
    }

    const particles: OrbParticle[] = Array.from({ length: 22 }, (_, i) => ({
      angle: (i / 22) * Math.PI * 2,
      orbit: 0.28 + (i % 3) * 0.085,
      speed: (i % 2 === 0 ? 1 : -1) * (0.45 + (i % 5) * 0.14),
      size: 1.6 + (i % 3) * 0.9,
      phase: i * 0.7,
      alpha: 0.45 + (i % 4) * 0.14,
    }));

    const runRegistration = async () => {
      timerIds.forEach((id) => window.clearTimeout(id));
      timerIds = [];
      stopRaf();
      orbWrap.classList.remove('is-complete');
      sheetHost.replaceChildren();

      let currentPct = 0;
      let lastRenderedPct = -1;
      let lastRenderedPhase = '';
      let isComplete = false;
      let tweenStart = performance.now();
      let lastFrame = tweenStart;
      let phase2Active = false;
      let phase2Start = 0;
      let phase2From = 92;
      let resolvePhase1: (() => void) | null = null;
      let resolvePhase2: (() => void) | null = null;

      const PHASE1_DURATION_MS = 3500;
      const PHASE2_DURATION_MS = 420;

      const updateText = (pct: number) => {
        const rounded = Math.max(0, Math.min(100, Math.round(pct)));
        if (rounded !== lastRenderedPct) {
          lastRenderedPct = rounded;
          percentHost.textContent = `${rounded}%`;
        }
        const phase = isComplete ? t.orbPhaseComplete : phaseForPercent(rounded);
        if (phase !== lastRenderedPhase) {
          lastRenderedPhase = phase;
          phaseHost.textContent = phase;
        }
      };

      const drawOrbFrame = (now: number) => {
        if (cancelled) return;
        const dt = Math.min(0.05, Math.max(0, (now - lastFrame) / 1000));
        lastFrame = now;

        // Smooth percentage tweening: 0 -> 92% over ~3.5s, then 93 -> 100% on completion
        if (!phase2Active) {
          const progress = Math.min(1, (now - tweenStart) / PHASE1_DURATION_MS);
          const eased = 1 - Math.pow(1 - progress, 2.2);
          currentPct = eased * 92;
          if (progress >= 1 && resolvePhase1) {
            currentPct = 92;
            const done = resolvePhase1;
            resolvePhase1 = null;
            done();
          }
        } else {
          const progress = Math.min(1, (now - phase2Start) / PHASE2_DURATION_MS);
          const eased = 1 - Math.pow(1 - progress, 2);
          currentPct = phase2From + (100 - phase2From) * eased;
          if (progress >= 1 && resolvePhase2) {
            currentPct = 100;
            const done = resolvePhase2;
            resolvePhase2 = null;
            done();
          }
        }

        updateText(currentPct);

        const ctx = orbCanvas.getContext('2d');
        if (ctx) {
          const w = orbSize;
          const h = orbSize;
          const cx = w / 2;
          const cy = h / 2;
          const tSec = now / 1000;
          const pctNorm = Math.max(0, Math.min(1, currentPct / 100));

          const styles = getComputedStyle(document.documentElement);
          const accent =
            (isComplete ? styles.getPropertyValue('--ag-success') : styles.getPropertyValue('--ag-accent')).trim() ||
            styles.getPropertyValue('--ag-accent').trim();

          ctx.save();
          ctx.clearRect(0, 0, orbCanvas.width, orbCanvas.height);
          ctx.scale(dpr, dpr);

          // 1. Radial glow responding to progress & pulse
          const glowPulse = 0.88 + Math.sin(tSec * 2.4) * 0.12;
          const glowRadius = w * (0.36 + pctNorm * 0.12) * glowPulse;
          const radial = ctx.createRadialGradient(cx, cy, w * 0.06, cx, cy, glowRadius);
          radial.addColorStop(0, colorWithAlpha(accent, 0.34 + pctNorm * 0.14));
          radial.addColorStop(0.55, colorWithAlpha(accent, 0.12));
          radial.addColorStop(1, colorWithAlpha(accent, 0));
          ctx.fillStyle = radial;
          ctx.beginPath();
          ctx.arc(cx, cy, glowRadius, 0, Math.PI * 2);
          ctx.fill();

          // 2. Pulsing concentric energy rings
          for (let rIdx = 0; rIdx < 3; rIdx++) {
            const wave = (tSec * (0.45 + pctNorm * 0.35) + rIdx / 3) % 1;
            const radius = w * (0.21 + wave * 0.25);
            const ringAlpha = (1 - wave) * (0.38 + pctNorm * 0.22);
            ctx.beginPath();
            ctx.arc(cx, cy, radius, 0, Math.PI * 2);
            ctx.strokeStyle = colorWithAlpha(accent, ringAlpha);
            ctx.lineWidth = 1.6 - wave * 0.8;
            ctx.stroke();
          }

          // 3. Rotating energy arcs & progress ring
          const arcRadius = w * 0.32;
          const spinSpeed = 0.9 + pctNorm * 2.1;
          const baseAngle = tSec * spinSpeed;
          ctx.lineCap = 'round';

          ctx.beginPath();
          ctx.arc(cx, cy, arcRadius, baseAngle, baseAngle + Math.PI * 0.65);
          ctx.strokeStyle = colorWithAlpha(accent, 0.72);
          ctx.lineWidth = 2.2;
          ctx.stroke();

          ctx.beginPath();
          ctx.arc(cx, cy, arcRadius * 0.86, -baseAngle * 0.75, -baseAngle * 0.75 + Math.PI * 0.55);
          ctx.strokeStyle = colorWithAlpha(accent, 0.45);
          ctx.lineWidth = 1.6;
          ctx.stroke();

          // Progress arc around inner core
          ctx.beginPath();
          ctx.arc(cx, cy, w * 0.23, -Math.PI / 2, -Math.PI / 2 + Math.PI * 2 * pctNorm);
          ctx.strokeStyle = colorWithAlpha(accent, 0.9);
          ctx.lineWidth = 2.4;
          ctx.stroke();

          // 4. Orbiting particles whose speed & radius respond to currentPct
          const speedBoost = 0.65 + pctNorm * 2.2;
          const radiusScale = 1 + Math.sin(tSec * 2.0) * 0.04 + pctNorm * 0.1;
          for (const p of particles) {
            p.angle += p.speed * speedBoost * dt;
            const r = w * p.orbit * radiusScale + Math.sin(tSec * 2.5 + p.phase) * 3.5;
            const px = cx + Math.cos(p.angle) * r;
            const py = cy + Math.sin(p.angle) * r;

            // Particle soft halo
            ctx.beginPath();
            ctx.arc(px, py, p.size * 2.4, 0, Math.PI * 2);
            ctx.fillStyle = colorWithAlpha(accent, p.alpha * 0.28);
            ctx.fill();

            // Particle core
            ctx.beginPath();
            ctx.arc(px, py, p.size, 0, Math.PI * 2);
            ctx.fillStyle = colorWithAlpha(accent, Math.min(1, p.alpha + pctNorm * 0.25));
            ctx.fill();
          }

          ctx.restore();
        }

        rafId = requestAnimationFrame(drawOrbFrame);
      };

      updateText(0);
      rafId = requestAnimationFrame(drawOrbFrame);

      // Kick off network registration in parallel with the orb animation
      const networkPromise = (async (): Promise<{ ok: true } | { ok: false; offline: boolean; conflict: boolean }> => {
        try {
          if (props.onRegisterNetwork) {
            await props.onRegisterNetwork({
              identity,
              handle: normalizedHandle,
              password: passwordValue,
              pin: pinValue,
            });
          } else {
            // Connectivity check when no custom handler is supplied
            await AuthRemoteApi.fetchChallenge(identity.publicId, 'register');
          }
          return { ok: true };
        } catch (err) {
          if (err instanceof HttpApiException && (err.statusCode === 409 || err.statusCode === 400 || err.statusCode === 422)) {
            return { ok: false, offline: false, conflict: true };
          }
          if (isNetworkFailure(err) || !navigator.onLine) {
            return { ok: false, offline: true, conflict: false };
          }
          return { ok: false, offline: true, conflict: false };
        }
      })();

      const animPhase1Promise = new Promise<void>((resolve) => {
        resolvePhase1 = resolve;
      });

      const [netRes] = await Promise.all([networkPromise, animPhase1Promise]);
      if (cancelled) return;

      if (netRes.ok) {
        isComplete = true;
        phase2From = Math.max(92, currentPct);
        phase2Start = performance.now();
        phase2Active = true;
        await new Promise<void>((resolve) => {
          resolvePhase2 = resolve;
        });
        if (cancelled) return;

        orbWrap.classList.add('is-complete');
        schedule(async () => {
          if (cancelled) return;
          await props.onComplete({
            identity,
            handle: normalizedHandle,
            password: passwordValue,
            pin: pinValue,
            pendingServerSync: false,
          });
        }, 360);
        return;
      }

      if (netRes.conflict) {
        sheetHost.replaceChildren(
          el(
            'div',
            { class: 'ag-orb-sheet' },
            el('h3', { class: 'ag-orb-sheet__title' }, t.orbServerErrorTitle),
            el(
              'div',
              { class: 'ag-orb-sheet__actions' },
              el(
                'button',
                {
                  type: 'button',
                  class: 'ag-cta-gradient',
                  onClick: () => setStep('handle'),
                },
                t.orbEditHandleButton,
              ),
              el(
                'button',
                {
                  type: 'button',
                  class: 'ag-cta-outline',
                  onClick: () => void runRegistration(),
                },
                t.orbRetryButton,
              ),
            ),
          ),
        );
        return;
      }

      // Network / offline fallback sheet
      sheetHost.replaceChildren(
        el(
          'div',
          { class: 'ag-orb-sheet' },
          el('h3', { class: 'ag-orb-sheet__title' }, t.orbOfflineSheetTitle),
          el('p', { class: 'ag-orb-sheet__desc' }, t.orbOfflineSheetDesc),
          el(
            'div',
            { class: 'ag-orb-sheet__actions' },
            el(
              'button',
              {
                type: 'button',
                class: 'ag-cta-gradient',
                onClick: async () => {
                  await props.onComplete({
                    identity,
                    handle: normalizedHandle,
                    password: passwordValue,
                    pin: pinValue,
                    pendingServerSync: true,
                  });
                },
              },
              t.orbContinueOfflineButton,
            ),
            el(
              'button',
              {
                type: 'button',
                class: 'ag-cta-outline',
                onClick: () => void runRegistration(),
              },
              t.orbRetryButton,
            ),
          ),
        ),
      );
    };

    root.replaceChildren(
      createStepHeader(t.brandTitle, 5, null, t),
      el('div', { class: 'ag-orb-stage' }, orbWrap, phaseHost, percentHost),
      sheetHost,
    );

    void runRegistration();

    stepCleanup = () => {
      cancelled = true;
      stopRaf();
      timerIds.forEach((id) => window.clearTimeout(id));
    };
  };

  function renderCurrentStep(): void {
    switch (currentStep) {
      case 'handle':
        renderHandleStep();
        break;
      case 'password':
        renderPasswordStep();
        break;
      case 'seed':
        renderSeedStep();
        break;
      case 'quiz':
        renderQuizStep();
        break;
      case 'pin':
        renderPinStep();
        break;
      case 'orb':
        renderOrbStep();
        break;
    }
  }

  renderCurrentStep();
  root.__cleanup = () => {
    stepCleanup?.();
    stepCleanup = null;
  };
  return root;
}
