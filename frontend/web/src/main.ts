import './core/ui/base.css';
import './core/ui/components.css';
import './core/ui/menu.css';
import { encryptedDb } from './core/storage/encryptedDb';
import { clear } from './core/ui/dom';
import { renderAuthShield } from './features/auth/ui/welcome/WelcomeScreen';

const appEl = document.getElementById('app');
if (!appEl) {
  throw new Error('#app mount element not found');
}

// Show instant shield while encrypted IndexedDB vault initializes
appEl.appendChild(renderAuthShield());

async function bootstrap(): Promise<void> {
  await encryptedDb.init();
  const { setAccountScope } = await import('./core/storage/kvStore');
  try {
    const rawIdentity = encryptedDb.getSync('auth.identity');
    if (rawIdentity) {
      const parsed = JSON.parse(rawIdentity) as { publicId?: string };
      if (typeof parsed.publicId === 'string' && parsed.publicId.trim()) {
        setAccountScope(parsed.publicId);
      }
    }
  } catch {
    // Unscoped vault is still usable for a fresh session.
  }
  const { initNativeCore } = await import('./core/crypto/NativeCryptoBridge');
  await initNativeCore();

  const [
    { i18nStore },
    { relayMessagingBridge },
    { relayWsClient },
    { themeStore },
    { createAuthFlow },
    { authStore },
    { createAppShell },
    { settingsStore },
    { applyWallpaper },
  ] = await Promise.all([
    import('./core/i18n/i18nStore'),
    import('./core/network/RelayMessagingBridge'),
    import('./core/network/RelayWsClient'),
    import('./core/theme/themeStore'),
    import('./features/auth/AuthFlow'),
    import('./features/auth/authStore'),
    import('./features/navigation/AppShell'),
    import('./features/settings/settingsStore'),
    import('./features/wallpapers'),
  ]);

  // Initialize theme CSS variables, fonts/animations prefs, and chat wallpaper immediately
  void themeStore.scheme;
  void i18nStore.language;
  void settingsStore.all;
  applyWallpaper();
  authStore.hydrateFromVault();
  void encryptedDb.flush();

  let activeCleanup: (() => void) | null = null;
  let renderedStatus: string | null = null;

  function mountRoot(): void {
    const status = authStore.authStatus;
    if (status === renderedStatus) return;
    renderedStatus = status;

    if (activeCleanup) {
      activeCleanup();
      activeCleanup = null;
    }
    clear(appEl!);

    let view: HTMLElement;
    if (status === 'loading') {
      view = renderAuthShield();
    } else if (status === 'unauthenticated') {
      view = createAuthFlow();
    } else {
      view = createAppShell();
    }
    activeCleanup = (view as unknown as { __cleanup?: () => void }).__cleanup ?? null;
    appEl!.appendChild(view);
  }

  authStore.subscribe(mountRoot);
  mountRoot();
  relayWsClient.init();
  relayMessagingBridge.init();
  const { bindGroupRelay } = await import('./features/chats/group/GroupChatSession');
  const { bindCallRelay } = await import('./features/calls/CallSession');
  bindGroupRelay();
  bindCallRelay();
  const { localDevicePermissionsStore } = await import(
    './features/settings/devices/remote/data/LocalDevicePermissionsStore'
  );
  localDevicePermissionsStore.bindAuth(authStore);
}

void bootstrap().catch((err) => {
  const message = err instanceof Error ? err.message : String(err);
  appEl.textContent = message;
});
