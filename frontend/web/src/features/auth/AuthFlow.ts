import { clear, el } from '../../core/ui/dom';
import { settingsStore } from '../settings/settingsStore';
import './auth.css';
import { authStore } from './authStore';
import { createLoginScreen } from './ui/login/LoginScreen';
import { createQrLoginScreen } from './ui/login/QrLoginScreen';
import { createRestoreAccountScreen } from './ui/login/RestoreAccountScreen';
import { createRegistrationFlow } from './ui/registration/RegistrationFlow';
import { createWelcomeScreen, renderAuthShield } from './ui/welcome/WelcomeScreen';

export { renderAuthShield };

type AuthStep = 'welcome' | 'login' | 'qrLogin' | 'create' | 'restore';
type Cleanable = HTMLElement & { __cleanup?: () => void };

/** Mirrors Android AuthNavGraph: welcome -> 6-step registration, welcome -> login -> 24-word seed recovery. */
export function createAuthFlow(): HTMLElement {
  const root = el('div', { class: 'ag-auth-screen' }) as Cleanable;
  let childCleanup: (() => void) | null = null;

  const go = (step: AuthStep) => {
    childCleanup?.();
    childCleanup = null;
    clear(root);
    let screen: Cleanable;
    switch (step) {
      case 'login':
        screen = createLoginScreen({
          onBack: () => go('welcome'),
          onOpenSeedRecovery: () => go('restore'),
          onOpenQrLogin: () => go('qrLogin'),
        });
        break;
      case 'qrLogin':
        screen = createQrLoginScreen({
          onBack: () => go('login'),
        });
        break;
      case 'create':
        screen = createRegistrationFlow({
          onBackToWelcome: () => go('welcome'),
          onGoToLogin: () => go('login'),
          onRegisterNetwork: ({ identity, handle, password }) =>
            authStore.registerOnServer({ identity, handle, password }),
          onComplete: ({ identity, pin, pendingServerSync }) => {
            if (pin) {
              settingsStore.setPasscode(pin);
            }
            authStore.confirmIdentity({
              ...identity,
              isPinSet: Boolean(pin),
              pendingServerSync,
            });
          },
        });
        break;
      case 'restore':
        screen = createRestoreAccountScreen({
          onBack: () => go('login'),
        });
        break;
      default:
        screen = createWelcomeScreen(() => go('create'), () => go('login'));
    }
    childCleanup = screen.__cleanup ?? null;
    root.appendChild(screen);
  };

  go('welcome');
  root.__cleanup = () => childCleanup?.();
  return root;
}
