import {
  findSuggestions,
  isValidWord,
  normalizeSeed,
  validateMnemonic24,
} from '../../../../core/crypto/bip39';
import { el } from '../../../../core/ui/dom';
import { icons, tgIcons } from '../../../../core/ui/icons';
import { showToast } from '../../../../core/ui/toast';
import { authStore } from '../../authStore';
import { authT } from '../../i18n';

const WORD_COUNT = 24;

export interface RestoreAccountScreenOptions {
  onBack: () => void;
  onRestore?: (words: string[]) => Promise<void>;
}

/** Restore screen: 24 inputs are created once; updates are in-place so focus is never lost. */
export function createRestoreAccountScreen(
  arg: (() => void) | RestoreAccountScreenOptions,
): HTMLElement {
  const opts: RestoreAccountScreenOptions =
    typeof arg === 'function' ? { onBack: arg } : arg;
  const t = authT();
  const words = Array.from({ length: WORD_COUNT }, () => '');
  let active = 0;
  let submitting = false;
  let validationSeq = 0;

  const errorEl = el('div', { class: 'ag-auth-error' });
  const sugRow = el('div', { class: 'ag-suggestions-row' });
  const inputs: HTMLInputElement[] = [];
  const slots: HTMLElement[] = [];

  const updateSlotState = (idx: number) => {
    const val = words[idx];
    const slot = slots[idx];
    slot.classList.toggle('is-valid', Boolean(val) && isValidWord(val));
    slot.classList.toggle('is-invalid', Boolean(val) && !isValidWord(val) && idx !== active);
  };

  const runLiveChecksumCheck = async () => {
    const seq = ++validationSeq;
    const allFilled = words.every((w) => w.trim().length > 0);
    if (!allFilled) {
      errorEl.textContent = '';
      return;
    }
    const bad = words.findIndex((w) => !isValidWord(w));
    if (bad >= 0) {
      errorEl.textContent = t.restoreInvalidWord(bad + 1);
      return;
    }
    const ok = await validateMnemonic24(words);
    if (seq !== validationSeq) return;
    errorEl.textContent = ok ? '' : t.loginSeedInvalidError;
  };

  const setActive = (idx: number) => {
    const prev = active;
    active = idx;
    slots.forEach((s, i) => s.classList.toggle('is-active', i === idx));
    updateSlotState(prev);
    updateSlotState(idx);
    renderSuggestions();
  };

  const applyAll = (list: string[], startIdx = 0) => {
    if (startIdx === 0 && list.every((w) => w === '')) {
      for (let i = 0; i < WORD_COUNT; i++) {
        words[i] = '';
        inputs[i].value = '';
        slots[i].classList.remove('is-valid', 'is-invalid');
      }
      errorEl.textContent = '';
      renderSuggestions();
      return;
    }
    const offset = list.length >= WORD_COUNT ? 0 : startIdx;
    list.slice(0, WORD_COUNT - offset).forEach((w, i) => {
      const target = offset + i;
      words[target] = w;
      inputs[target].value = w;
      updateSlotState(target);
    });
    errorEl.textContent = '';
    renderSuggestions();
    void runLiveChecksumCheck();
  };

  function renderSuggestions(): void {
    sugRow.replaceChildren(
      ...findSuggestions(words[active] || '', 6).map((sug) =>
        el(
          'button',
          {
            class: 'ag-chip',
            type: 'button',
            onMouseDown: (e: Event) => e.preventDefault(),
            onClick: () => {
              words[active] = sug;
              inputs[active].value = sug;
              updateSlotState(active);
              const next = Math.min(active + 1, WORD_COUNT - 1);
              inputs[next].focus();
              setActive(next);
              void runLiveChecksumCheck();
            },
          },
          sug,
        ),
      ),
    );
  }

  for (let idx = 0; idx < WORD_COUNT; idx++) {
    const inp = el('input', {
      type: 'text',
      placeholder: t.wordPlaceholder,
      autocomplete: 'off',
      autocapitalize: 'none',
      spellcheck: 'false',
      onFocus: () => setActive(idx),
      onBlur: () => updateSlotState(idx),
      onPaste: (e: Event) => {
        const ce = e as ClipboardEvent;
        const text = ce.clipboardData?.getData('text') ?? '';
        const split = normalizeSeed(text);
        if (split.length > 1) {
          ce.preventDefault();
          applyAll(split, idx);
          const nextFocus = Math.min(
            (split.length >= WORD_COUNT ? 0 : idx) + split.length,
            WORD_COUNT - 1,
          );
          inputs[nextFocus].focus();
        }
      },
      onKeydown: (e: Event) => {
        const k = e as KeyboardEvent;
        if ((k.key === ' ' || k.key === 'Enter') && idx < WORD_COUNT - 1) {
          k.preventDefault();
          inputs[idx + 1].focus();
        } else if (k.key === 'Backspace' && !inputs[idx].value && idx > 0) {
          k.preventDefault();
          inputs[idx - 1].focus();
        }
      },
      onInput: (e: Event) => {
        const val = (e.target as HTMLInputElement).value;
        const split = normalizeSeed(val);
        if (split.length > 1) {
          applyAll(split, idx);
          const nextFocus = Math.min(
            (split.length >= WORD_COUNT ? 0 : idx) + split.length,
            WORD_COUNT - 1,
          );
          inputs[nextFocus].focus();
          return;
        }
        words[idx] = val.trim().toLowerCase();
        updateSlotState(idx);
        errorEl.textContent = '';
        renderSuggestions();
        void runLiveChecksumCheck();
      },
    }) as HTMLInputElement;
    inputs.push(inp);
    slots.push(
      el(
        'div',
        { class: `ag-restore-slot ${idx === 0 ? 'is-active' : ''}` },
        el('span', null, `${t.loginSeedSlotPrefix}${idx + 1}`),
        inp,
      ),
    );
  }

  const fileInput = el('input', {
    type: 'file',
    accept: '.txt,text/plain',
    style: 'display:none;',
    onChange: async () => {
      const file = fileInput.files?.[0];
      fileInput.value = '';
      if (!file) return;
      try {
        const content = await file.text();
        const parsed = normalizeSeed(content);
        if (parsed.length < WORD_COUNT) {
          showToast(t.loginSeedInvalidError);
          return;
        }
        applyAll(parsed.slice(0, WORD_COUNT), 0);
      } catch {
        showToast(t.loginSeedInvalidError);
      }
    },
  }) as HTMLInputElement;

  const submitBtn = el(
    'button',
    {
      class: 'ag-cta-gradient',
      type: 'button',
      onClick: () => void submit(),
    },
    t.loginSeedEnterButton,
  ) as HTMLButtonElement;

  const submit = async () => {
    if (submitting) return;
    if (words.some((w) => !w.trim())) {
      errorEl.textContent = t.loginSeedInvalidError;
      return;
    }
    const bad = words.findIndex((w) => !isValidWord(w));
    if (bad >= 0) {
      errorEl.textContent = t.restoreInvalidWord(bad + 1);
      return;
    }
    if (!(await validateMnemonic24(words))) {
      errorEl.textContent = t.loginSeedInvalidError;
      return;
    }

    submitting = true;
    submitBtn.disabled = true;
    submitBtn.textContent = `${t.loginSeedEnterButton}…`;
    errorEl.textContent = '';

    try {
      if (opts.onRestore) {
        await opts.onRestore([...words]);
      } else {
        const identity = await authStore.restoreFromSeed(words.join(' '));
        if (!identity) {
          errorEl.textContent = t.loginSeedInvalidError;
        }
      }
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err ?? '');
      errorEl.textContent =
        msg === 'account_burned'
          ? t.loginLookupBurned
          : msg === 'offline'
            ? t.qrLoginErrorOffline
            : msg || t.loginSeedInvalidError;
    } finally {
      submitting = false;
      submitBtn.disabled = false;
      submitBtn.textContent = t.loginSeedEnterButton;
    }
  };

  return el(
    'div',
    { class: 'ag-auth-container' },
    el(
      'div',
      { class: 'ag-auth-body' },
      el(
        'div',
        { class: 'ag-auth-toolbar' },
        el(
          'button',
          {
            class: 'ag-icon-btn',
            type: 'button',
            'aria-label': t.backContentDescription,
            onClick: opts.onBack,
          },
          icons.back(22),
        ),
        el('h2', null, t.loginSeedTitle),
      ),
      el('p', { class: 'ag-auth-desc' }, t.loginSeedHonestDesc),
      el(
        'div',
        { class: 'ag-restore-actions' },
        el(
          'button',
          {
            class: 'ag-restore-action-btn',
            type: 'button',
            onClick: async () => {
              try {
                const pasted = normalizeSeed(await navigator.clipboard.readText());
                if (pasted.length >= WORD_COUNT) {
                  applyAll(pasted.slice(0, WORD_COUNT), 0);
                } else {
                  showToast(t.loginSeedInvalidError);
                }
              } catch {
                showToast(t.pasteFail);
              }
            },
          },
          icons.copy(15),
          el('span', null, t.loginSeedPasteFromClipboard),
        ),
        el(
          'button',
          {
            class: 'ag-restore-action-btn',
            type: 'button',
            onClick: () => fileInput.click(),
          },
          tgIcons.upload(15),
          el('span', null, t.loginSeedImportFile),
        ),
        el(
          'button',
          {
            class: 'ag-restore-action-btn ag-restore-action-btn--danger',
            type: 'button',
            'aria-label': t.cancel,
            onClick: () => applyAll(Array.from({ length: WORD_COUNT }, () => ''), 0),
          },
          icons.trash(15),
        ),
        fileInput,
      ),
      el('div', { class: 'ag-restore-grid' }, ...slots),
      sugRow,
      errorEl,
    ),
    el('div', { class: 'ag-auth-bottom' }, submitBtn),
  );
}
