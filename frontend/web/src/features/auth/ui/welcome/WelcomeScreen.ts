import { el } from '../../../../core/ui/dom';
import { authT } from '../../i18n';
import { createWelcomeShieldAnimation } from './WelcomeShieldAnimation';

type Cleanable = HTMLElement & { __cleanup?: () => void };

export function renderAuthShield(): HTMLElement {
  const t = authT();
  const shield = createWelcomeShieldAnimation(132) as Cleanable;
  const root = el(
    'div',
    { class: 'ag-auth-screen' },
    el(
      'div',
      { class: 'ag-auth-container ag-welcome-container' },
      el(
        'div',
        { class: 'ag-welcome-hero' },
        shield,
        el('h1', { class: 'ag-welcome-title' }, 'AnonGram'),
        el('p', { class: 'ag-welcome-sub' }, t.welcomeSubtitle),
      ),
    ),
  ) as Cleanable;
  root.__cleanup = shield.__cleanup;
  return root;
}

export function createWelcomeScreen(onCreate: () => void, onLogin: () => void): HTMLElement {
  const t = authT();
  const shield = createWelcomeShieldAnimation(132) as Cleanable;
  const root = el(
    'div',
    { class: 'ag-auth-container ag-welcome-container' },
    el(
      'div',
      { class: 'ag-welcome-hero' },
      shield,
      el('h1', { class: 'ag-welcome-title' }, 'AnonGram'),
      el('p', { class: 'ag-welcome-sub' }, t.welcomeSubtitle),
    ),
    el(
      'div',
      { class: 'ag-auth-bottom' },
      el('button', { class: 'ag-cta-gradient', type: 'button', onClick: onCreate }, t.welcomeStartButton),
      el('button', { class: 'ag-cta-outline', type: 'button', onClick: onLogin }, t.welcomeLoginButton),
    ),
  ) as Cleanable;
  root.__cleanup = shield.__cleanup;
  return root;
}
