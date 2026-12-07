import { el } from '../../../../core/ui/dom';
import { icons, tgIcons } from '../../../../core/ui/icons';
import { showToast } from '../../../../core/ui/toast';
import { authStore, type AnonIdentity } from '../../authStore';
import { AuthRemoteApi, parsePublicKeyInput } from '../../data/AuthRemoteApi';
import { authT } from '../../i18n';

export interface LoginScreenOptions {
  onBack: () => void;
  onOpenSeedRecovery: () => void;
  onOpenQrLogin?: () => void;
  onLoginSuccess?: (identity: AnonIdentity) => void;
  onSubmitLite?: (identifier: string, password: string) => Promise<void>;
}

type Cleanable = HTMLElement & { __cleanup?: () => void };

function mapLiteError(err: unknown): string {
  const t = authT();
  const msg = err instanceof Error ? err.message : String(err ?? '');
  if (msg === 'lite_recovery_not_configured') return t.loginLiteNotConfiguredError;
  if (msg === 'account_burned') return t.loginLookupBurned;
  if (msg === 'offline') return t.loginLookupOffline;
  if (msg === 'invalid') return t.loginLiteInvalidError;
  return msg || t.loginLiteInvalidError;
}

/** Login screen: all inputs are created once and updated in place so focus is never lost. */
export function createLoginScreen(opts: LoginScreenOptions): HTMLElement {
  const t = authT();
  let debounceTimer: number | null = null;
  let lookupAbort: AbortController | null = null;
  let lookupSeq = 0;
  let submitting = false;
  let passwordVisible = false;

  const lookupBadge = el('div', { class: 'ag-lookup-badge', hidden: true });
  const errorEl = el('div', { class: 'ag-auth-error' });

  const setLookupState = (
    kind: 'hidden' | 'checking' | 'found' | 'not_found' | 'burned' | 'offline',
  ) => {
    lookupBadge.className = 'ag-lookup-badge';
    if (kind === 'hidden') {
      lookupBadge.hidden = true;
      lookupBadge.textContent = '';
      return;
    }
    lookupBadge.hidden = false;
    lookupBadge.classList.add(`is-${kind}`);
    const labels: Record<Exclude<typeof kind, 'hidden'>, string> = {
      checking: t.loginLookupChecking,
      found: t.loginLookupFound,
      not_found: t.loginLookupNotFound,
      burned: t.loginLookupBurned,
      offline: t.loginLookupOffline,
    };
    lookupBadge.textContent = labels[kind];
  };

  const triggerLookup = (raw: string) => {
    if (debounceTimer !== null) {
      window.clearTimeout(debounceTimer);
      debounceTimer = null;
    }
    lookupAbort?.abort();
    lookupAbort = null;

    const trimmed = raw.trim();
    if (!trimmed) {
      setLookupState('hidden');
      return;
    }

    const seq = ++lookupSeq;
    setLookupState('checking');

    debounceTimer = window.setTimeout(async () => {
      const controller = new AbortController();
      lookupAbort = controller;
      try {
        const res = await AuthRemoteApi.lookupAccountByLogin(trimmed, controller.signal);
        if (seq !== lookupSeq) return;
        setLookupState(res.status);
      } catch (err) {
        if (err instanceof DOMException && err.name === 'AbortError') return;
        if (seq !== lookupSeq) return;
        setLookupState('offline');
      }
    }, 350);
  };

  const identifierInput = el('input', {
    class: 'ag-input',
    type: 'text',
    placeholder: t.loginIdentifierPlaceholder,
    autocomplete: 'username',
    autocapitalize: 'none',
    spellcheck: 'false',
    onInput: () => {
      errorEl.textContent = '';
      triggerLookup(identifierInput.value);
    },
  }) as HTMLInputElement;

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
        const parsed = parsePublicKeyInput(content);
        if (!parsed) {
          showToast(t.loginLookupNotFound);
          return;
        }
        identifierInput.value = parsed;
        errorEl.textContent = '';
        triggerLookup(parsed);
      } catch {
        showToast(t.loginLookupNotFound);
      }
    },
  }) as HTMLInputElement;

  const loadKeyBtn = el(
    'button',
    {
      class: 'ag-input-action-btn',
      type: 'button',
      onClick: () => fileInput.click(),
    },
    tgIcons.upload(15),
    el('span', null, t.loginLoadKeyButton),
  );

  const passwordInput = el('input', {
    class: 'ag-input',
    type: 'password',
    placeholder: t.loginPasswordPlaceholder,
    autocomplete: 'current-password',
    onInput: () => {
      errorEl.textContent = '';
    },
    onKeydown: (e: Event) => {
      if ((e as KeyboardEvent).key === 'Enter') {
        void handleSubmit();
      }
    },
  }) as HTMLInputElement;

  const eyeBtn = el(
    'button',
    {
      class: 'ag-input-icon-btn',
      type: 'button',
      'aria-label': t.passwordShowDesc,
      onClick: () => {
        passwordVisible = !passwordVisible;
        passwordInput.type = passwordVisible ? 'text' : 'password';
        eyeBtn.setAttribute('aria-label', passwordVisible ? t.passwordHideDesc : t.passwordShowDesc);
        eyeBtn.replaceChildren(passwordVisible ? tgIcons.eyeOff(18) : tgIcons.eye(18));
      },
    },
    tgIcons.eye(18),
  );

  const submitBtn = el(
    'button',
    {
      class: 'ag-cta-gradient',
      type: 'button',
      onClick: () => void handleSubmit(),
    },
    t.loginEnterButton,
  ) as HTMLButtonElement;

  const handleSubmit = async () => {
    if (submitting) return;
    const identifier = identifierInput.value.trim();
    const password = passwordInput.value;
    if (!identifier || !password) {
      errorEl.textContent = t.loginLiteInvalidError;
      return;
    }

    submitting = true;
    submitBtn.disabled = true;
    submitBtn.textContent = `${t.loginEnterButton}…`;
    errorEl.textContent = '';

    try {
      if (opts.onSubmitLite) {
        await opts.onSubmitLite(identifier, password);
      } else {
        const identity = await authStore.loginLite(identifier, password);
        opts.onLoginSuccess?.(identity);
      }
    } catch (err) {
      errorEl.textContent = mapLiteError(err);
    } finally {
      submitting = false;
      submitBtn.disabled = false;
      submitBtn.textContent = t.loginEnterButton;
    }
  };

  const root = el(
    'div',
    { class: 'ag-auth-container ag-login-container' },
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
        el('h2', null, t.loginTitle),
        el(
          'button',
          {
            class: 'ag-qr-corner-btn',
            type: 'button',
            'aria-label': t.loginQrButtonDesc,
            onClick: () => opts.onOpenQrLogin?.(),
          },
          icons.qr(16),
          el('span', null, t.loginQrHoldPill),
        ),
      ),
      el(
        'div',
        { class: 'ag-field-group' },
        el('label', { class: 'ag-field-label' }, t.loginIdentifierPlaceholder),
        el('div', { class: 'ag-input-row' }, identifierInput, loadKeyBtn, fileInput),
        lookupBadge,
      ),
      el(
        'div',
        { class: 'ag-field-group' },
        el('label', { class: 'ag-field-label' }, t.loginPasswordPlaceholder),
        el('div', { class: 'ag-input-row' }, passwordInput, eyeBtn),
      ),
      errorEl,
      submitBtn,
      el(
        'div',
        { class: 'ag-info-note' },
        tgIcons.info(16),
        el('span', null, t.loginLiteNotice),
      ),
    ),
    el(
      'div',
      { class: 'ag-login-footer' },
      el('span', { class: 'ag-login-footer__prompt' }, t.loginForgotCredentialsPrompt),
      el(
        'button',
        {
          class: 'ag-link-btn',
          type: 'button',
          onClick: opts.onOpenSeedRecovery,
        },
        t.loginRecoverViaSeedAction,
      ),
    ),
  ) as Cleanable;

  root.__cleanup = () => {
    if (debounceTimer !== null) window.clearTimeout(debounceTimer);
    lookupAbort?.abort();
  };

  return root;
}
