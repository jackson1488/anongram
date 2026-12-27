import { i18nStore } from '../../core/i18n/i18nStore';
import {
  closeOverlay,
  createTransitionScreen,
  openOverlay,
  snapBackOverlay,
  swipeBackGesture,
  type TransitionScreen,
} from '../../core/navigation/AnimationEngine';
import { backHistory } from '../../core/navigation/BackHistory';
import {
  defaultNavigationConfig,
  type NavigationTransitionConfig,
} from '../../core/navigation/TransitionModels';
import { kvStore } from '../../core/storage/kvStore';
import { clear, el } from '../../core/ui/dom';
import { icons } from '../../core/ui/icons';
import { createCallsView } from '../calls/CallsView';
import { createChatListView } from '../chats/ChatListView';
import { createChatRoomView } from '../chats/ChatRoomView';
import '../chats/chats.css';
import { chatStore } from '../chats/chatStore';
import { openContactsOverlay } from '../contacts/ContactsOverlay';
import { createProfileView } from '../profile/ProfileView';
import { openQrHubOverlay } from '../qr/QrHubOverlay';
import { createServicesView } from '../services/ServicesView';
import { settingsStore } from '../settings/settingsStore';
import { mountPasscodeLock } from '../settings/security/PasscodeLockOverlay';
import {
  createSettingsDetailView,
  createSettingsListPane,
  type SettingsRoute,
} from '../settings/SettingsView';
import { isPrivacySubRoute } from '../settings/navigation/SettingsRoute';
import '../settings/settings.css';
import { createAppHeader } from './components/AppHeader';
import { openDesktopSidebarMenu } from './DesktopSidebarMenu';
import { NavigationI18n } from './i18n';
import { createMainFloatingIsland, type MainTab } from './MainFloatingIsland';
import './navigation.css';

type Cleanable = HTMLElement & {
  __cleanup?: () => void;
  __refresh?: () => void;
  __openArchive?: () => void;
};

/**
 * Responsive shell mirroring Android MainAppShell.kt:
 *  - Mobile (<840px): AppHeader on Services/Profile + 4-tab MainFloatingIsland with elevated Stealth button,
 *    and AnimationEngine-driven detail overlays with swipe-back gesture.
 *  - Desktop (>=840px): Telegram Web two-pane layout with DesktopSidebarMenu.
 */
export function createAppShell(): HTMLElement {
  const root = el('div', { class: 'ag-shell' });
  let activeTab: MainTab = 'chats';
  let activeChatId: string | null = null;
  let mobileChatOpen = false;
  let settingsRoute: SettingsRoute = 'chatAppearance';
  let mobileSettingsOpen = false;
  let desktopSettingsSubOpen = false;
  let focusChatSearchFn: (() => void) | null = null;

  let cleanupLeft: (() => void) | null = null;
  let cleanupRight: (() => void) | null = null;
  let cleanupHeader: (() => void) | null = null;
  let chatListRef: Cleanable | null = null;
  let leftPaneRef: HTMLElement | null = null;
  let rightPaneRef: HTMLElement | null = null;

  let detailScreen: TransitionScreen | null = null;
  let detailSwipeCleanup: (() => void) | null = null;
  let isClosingDetail = false;
  let escHandledByChild = false;

  const SELF_CLOSING_OVERLAY_SELECTOR = [
    '.ag-menu-backdrop',
    '.ag-cs-menu-layer',
    '.ag-overlay.is-open',
    '.ag-up-sheet-backdrop',
    '.ag-fwd-modal-backdrop',
    '.ag-pl-overlay',
    '.ag-wp-overlay',
    '.ag-dv-overlay',
    '.ag-mv-overlay',
    '.ag-cam-overlay',
    '.ag-inchat-search',
  ].join(',');

  const isDesktop = () => window.innerWidth >= 840;

  const isModuleSubRoute = (route: SettingsRoute): boolean =>
    route === 'moduleVoice' ||
    route === 'moduleTranslation' ||
    route === 'moduleLocalAi' ||
    route === 'moduleFonts' ||
    route === 'deleteAccount' ||
    route === 'chatTheme' ||
    route === 'chatWallpapers' ||
    isPrivacySubRoute(route) ||
    route === 'animationsMessages' ||
    route === 'animationsTransitions';

  const getNavConfig = (): NavigationTransitionConfig => {
    const prefs = settingsStore.all;
    const animationsOn =
      prefs.animationsEnabled && prefs.screenTransitionsEnabled && !prefs.reduceMotion && !prefs.powerSavingMode;
    const speedMap: Record<string, number> = { '0.5x': 0.5, '1.0x': 1, '1.5x': 1.5, '2.0x': 2 };
    return {
      ...defaultNavigationConfig,
      transitionType: animationsOn ? prefs.transitionType : 'INSTANT',
      speedMultiplier: speedMap[prefs.animationSpeed] ?? 1,
    };
  };

  const teardownDetailOverlay = () => {
    detailSwipeCleanup?.();
    detailSwipeCleanup = null;
    if (detailScreen) {
      detailScreen.animation?.cancel();
      detailScreen.el.remove();
      detailScreen = null;
    }
    isClosingDetail = false;
  };

  const closeMobileDetail = () => {
    backHistory.remove('shell:mobile-detail');
    if (isClosingDetail) return;
    if (!detailScreen) {
      if (mobileChatOpen || mobileSettingsOpen) {
        mobileChatOpen = false;
        mobileSettingsOpen = false;
        cleanupRight?.();
        cleanupRight = null;
        teardownDetailOverlay();
      }
      return;
    }
    const screen = detailScreen;
    isClosingDetail = true;
    void closeOverlay(screen, () => {
      if (detailScreen === screen) {
        teardownDetailOverlay();
        cleanupRight?.();
        cleanupRight = null;
        mobileChatOpen = false;
        mobileSettingsOpen = false;
      } else {
        screen.el.remove();
      }
    });
  };

  const openMobileDetail = () => {
    teardownDetailOverlay();
    cleanupRight?.();
    cleanupRight = null;

    const content = buildRightContent();
    const screen = createTransitionScreen(content, getNavConfig, 'ag-mobile-detail');
    detailScreen = screen;

    detailSwipeCleanup = swipeBackGesture(screen.el, {
      enabled: () =>
        !isDesktop() &&
        !isClosingDetail &&
        detailScreen === screen &&
        !detailScreen.el.querySelector('.ag-device-remote'),
      onDragStart: () => {
        screen.setExiting(true);
      },
      onDragProgress: (p) => {
        screen.setProgress(p);
      },
      onDragEnd: (shouldClose) => {
        if (shouldClose) {
          closeMobileDetail();
        } else {
          void snapBackOverlay(screen, () => {
            screen.setExiting(false);
          });
        }
      },
    });

    backHistory.push({
      id: 'shell:mobile-detail',
      tag: 'overlay',
      onBack: () => closeMobileDetail(),
    });

    void openOverlay(screen, () => {
      root.appendChild(screen.el);
    });
  };

  const stepBackDesktopSettings = () => {
    if (settingsRoute === 'deleteAccount') {
      settingsRoute = 'account';
      desktopSettingsSubOpen = true;
    } else if (settingsRoute === 'chatTheme' || settingsRoute === 'chatWallpapers') {
      settingsRoute = 'chatAppearance';
      desktopSettingsSubOpen = true;
    } else if (isPrivacySubRoute(settingsRoute)) {
      settingsRoute = 'privacy';
      desktopSettingsSubOpen = true;
    } else if (settingsRoute === 'animationsMessages' || settingsRoute === 'animationsTransitions') {
      settingsRoute = 'animations';
      desktopSettingsSubOpen = true;
    } else if (isModuleSubRoute(settingsRoute)) {
      settingsRoute = 'modules';
      desktopSettingsSubOpen = true;
    } else {
      desktopSettingsSubOpen = false;
    }
    mountLeft();
  };

  const goTab = (tab: MainTab) => {
    backHistory.remove('shell:mobile-detail');
    if (tab !== 'chats') {
      backHistory.push({
        id: 'shell:tab',
        tag: 'tab',
        onBack: () => goTab('chats'),
      });
    } else {
      backHistory.remove('shell:tab');
    }
    activeTab = tab;
    mobileChatOpen = false;
    mobileSettingsOpen = false;
    desktopSettingsSubOpen = false;
    if (isDesktop() && leftPaneRef && rightPaneRef) {
      mountLeft();
    } else {
      render();
    }
  };

  const buildRightContent = (): HTMLElement => {
    const s = NavigationI18n.current;
    if (!isDesktop() && activeTab === 'settings') {
      const detail = createSettingsDetailView(
        settingsRoute,
        (next) => {
          settingsRoute = next;
          openMobileDetail();
        },
        () => {
          closeMobileDetail();
        },
      ) as Cleanable;
      cleanupRight = detail.__cleanup ?? null;
      return detail;
    }
    if (activeChatId) {
      const room = createChatRoomView(activeChatId, () => {
        if (isDesktop()) {
          activeChatId = null;
          mobileChatOpen = false;
          mountRight();
          chatListRef?.__refresh?.();
        } else {
          closeMobileDetail();
        }
      }) as Cleanable;
      cleanupRight = room.__cleanup ?? null;
      return room;
    }
    cleanupRight = null;
    return el('div', { class: 'ag-empty-stage' }, s.selectChatHint);
  };

  /** Rebuilds only the left pane — the desktop right pane keeps its active chat room intact. */
  const mountLeft = () => {
    if (!leftPaneRef) return;
    cleanupLeft?.();
    cleanupHeader?.();
    cleanupLeft = null;
    cleanupHeader = null;
    chatListRef = null;
    clear(leftPaneRef);

    const s = NavigationI18n.current;
    const desktop = isDesktop();

    if (desktop && (activeTab === 'services' || activeTab === 'profile')) {
      const titles: Record<MainTab, string> = {
        chats: s.chats,
        services: s.services,
        settings: s.settings,
        profile: s.profile,
      };
      leftPaneRef.appendChild(
        el(
          'div',
          { class: 'ag-chat-header' },
          el('button', { class: 'ag-icon-btn', onClick: () => goTab('chats') }, icons.back(22)),
          el('div', { class: 'ag-chat-header__title' }, titles[activeTab]),
        ),
      );
    } else if (!desktop && (activeTab === 'services' || activeTab === 'profile')) {
      const header = createAppHeader() as Cleanable;
      cleanupHeader = header.__cleanup ?? null;
      leftPaneRef.appendChild(header);
    }

    let leftContent: Cleanable;
    if (activeTab === 'chats') {
      leftContent = createChatListView({
        getActiveChatId: () => activeChatId,
        onSelectChat: selectChat,
        onOpenMenu: desktop ? openDrawer : undefined,
        focusSearchSignal: (fn) => {
          focusChatSearchFn = fn;
        },
      }) as Cleanable;
      chatListRef = leftContent;
    } else if (activeTab === 'services') {
      leftContent = createServicesView() as Cleanable;
    } else if (activeTab === 'profile') {
      leftContent = createProfileView() as Cleanable;
    } else if (desktop && desktopSettingsSubOpen) {
      const detail = createSettingsDetailView(
        settingsRoute,
        (next) => {
          settingsRoute = next;
          desktopSettingsSubOpen = true;
          mountLeft();
        },
        () => {
          stepBackDesktopSettings();
        },
      ) as Cleanable;
      detail.addEventListener(
        'click',
        (e: Event) => {
          const target = e.target as HTMLElement | null;
          if (target?.closest('.ag-settings-back')) {
            e.stopImmediatePropagation();
            e.preventDefault();
            stepBackDesktopSettings();
          }
        },
        true,
      );
      leftContent = detail;
    } else {
      leftContent = createSettingsListPane(
        () => 'main',
        (route) => {
          settingsRoute = route;
          if (isDesktop()) {
            desktopSettingsSubOpen = true;
            mountLeft();
          } else {
            mobileSettingsOpen = true;
            openMobileDetail();
          }
        },
        desktop ? () => goTab('chats') : undefined,
      ) as Cleanable;
    }
    cleanupLeft = leftContent.__cleanup ?? null;
    leftPaneRef.appendChild(leftContent);
  };

  /** Rebuilds only the right pane (desktop) — the left pane keeps its search text and focus. */
  const mountRight = () => {
    if (!rightPaneRef) return;
    cleanupRight?.();
    cleanupRight = null;
    clear(rightPaneRef);
    rightPaneRef.appendChild(buildRightContent());
  };

  const selectChat = (chatId: string) => {
    activeChatId = chatId;
    if (isDesktop()) {
      mountRight();
      chatListRef?.__refresh?.();
    } else {
      mobileChatOpen = true;
      openMobileDetail();
    }
  };

  const openCallsModal = () => {
    const s = NavigationI18n.current;
    const overlay = el('div', {
      class: 'ag-modal-overlay',
      onClick: (e: Event) => {
        if (e.target === overlay) overlay.remove();
      },
    });
    const box = el(
      'div',
      {
        class: 'ag-card ag-forward-modal',
        style:
          'max-width:420px;height:70vh;display:flex;flex-direction:column;padding:0;overflow:hidden;',
      },
      el(
        'div',
        { class: 'ag-chat-header' },
        el('div', { class: 'ag-chat-header__title' }, s.calls),
        el('button', { class: 'ag-icon-btn', onClick: () => overlay.remove() }, icons.close(18)),
      ),
      createCallsView(),
    );
    overlay.appendChild(box);
    document.body.appendChild(overlay);
  };

  const openDrawer = () => {
    const archivedCount = chatStore.threads.filter((th) => th.isArchived).length;
    openDesktopSidebarMenu({
      archivedCount,
      onSavedMessages: () => {
        goTab('chats');
        selectChat('saved');
      },
      onOpenArchive: () => {
        goTab('chats');
        chatListRef?.__openArchive?.();
      },
      onOpenContacts: () =>
        openContactsOverlay((chatId) => {
          goTab('chats');
          selectChat(chatId);
        }),
      onOpenCalls: openCallsModal,
      onOpenServices: () => goTab('services'),
      onOpenQrHub: () => openQrHubOverlay(),
      onOpenSettings: () => goTab('settings'),
    });
  };

  const render = () => {
    teardownDetailOverlay();
    cleanupLeft?.();
    cleanupRight?.();
    cleanupHeader?.();
    cleanupLeft = cleanupRight = cleanupHeader = null;
    chatListRef = null;
    leftPaneRef = null;
    rightPaneRef = null;
    clear(root);

    const desktop = isDesktop();
    const body = el('div', { class: 'ag-shell-body' });

    // ---------------- Left pane ----------------
    const leftPane = el('section', { class: 'ag-left-pane' });
    leftPaneRef = leftPane;
    mountLeft();
    body.appendChild(leftPane);

    // ---------------- Resizer + Right pane (desktop only: ALWAYS chat room or empty stage) ----------------
    if (desktop) {
      const MIN_W = 300;
      const maxPaneWidth = () => Math.max(MIN_W, Math.floor(window.innerWidth * 0.5));
      const applyWidth = (w: number) => {
        const clamped = Math.max(MIN_W, Math.min(maxPaneWidth(), Math.round(w)));
        leftPane.style.width = `${clamped}px`;
        return clamped;
      };
      applyWidth(kvStore.getNumber('layout.leftPaneWidth', 380));

      const resizer = el('div', {
        class: 'ag-pane-resizer',
        role: 'separator',
        'aria-orientation': 'vertical',
        title: 'Resize',
      });
      resizer.addEventListener('pointerdown', (ev: PointerEvent) => {
        ev.preventDefault();
        try {
          resizer.setPointerCapture(ev.pointerId);
        } catch {
          // ignore on synthetic events
        }
        resizer.classList.add('is-dragging');
        document.body.classList.add('ag-resizing');
        const startX = ev.clientX;
        const startW = leftPane.getBoundingClientRect().width;
        const onMove = (e: PointerEvent) => {
          applyWidth(startW + (e.clientX - startX));
        };
        const onUp = (e: PointerEvent) => {
          try {
            resizer.releasePointerCapture(e.pointerId);
          } catch {
            // ignore
          }
          window.removeEventListener('pointermove', onMove);
          window.removeEventListener('pointerup', onUp);
          window.removeEventListener('pointercancel', onUp);
          resizer.classList.remove('is-dragging');
          document.body.classList.remove('ag-resizing');
          kvStore.setNumber('layout.leftPaneWidth', Math.round(leftPane.getBoundingClientRect().width));
        };
        window.addEventListener('pointermove', onMove);
        window.addEventListener('pointerup', onUp);
        window.addEventListener('pointercancel', onUp);
      });
      resizer.addEventListener('dblclick', () => {
        applyWidth(380);
        kvStore.setNumber('layout.leftPaneWidth', 380);
      });
      body.appendChild(resizer);

      const rightPane = el('main', { class: 'ag-right-pane' });
      rightPaneRef = rightPane;
      mountRight();
      body.appendChild(rightPane);
    }

    root.appendChild(body);

    // ---------------- Mobile: floating island & optional restored detail ----------------
    if (!desktop) {
      root.appendChild(
        createMainFloatingIsland({
          activeTab,
          onTabSelected: goTab,
          onQrClick: () => openQrHubOverlay(),
        }),
      );

      const showDetail =
        (activeTab === 'chats' && mobileChatOpen && activeChatId !== null) ||
        (activeTab === 'settings' && mobileSettingsOpen);
      if (showDetail) {
        openMobileDetail();
      }
    }
  };

  const tryClearSearchInput = (selector: string, typing: boolean): boolean => {
    const input = root.querySelector<HTMLInputElement>(selector);
    if (!input || input.getClientRects().length === 0) return false;
    const focused = document.activeElement === input;
    if (!focused && (input.value.length === 0 || typing)) return false;
    if (input.value.length > 0) {
      input.value = '';
      input.dispatchEvent(new Event('input', { bubbles: true }));
    }
    if (focused) input.blur();
    return true;
  };

  const handleEscape = (e: KeyboardEvent, typing: boolean): void => {
    const childHandled = escHandledByChild;
    escHandledByChild = false;
    if (e.defaultPrevented || childHandled) return;

    const scrim = document.querySelector('.ag-pop-scrim');
    if (scrim) {
      scrim.remove();
      e.preventDefault();
      return;
    }

    const modals = document.querySelectorAll<HTMLElement>('.ag-modal-overlay');
    const topModal = modals[modals.length - 1];
    if (topModal) {
      topModal.dispatchEvent(new MouseEvent('click', { bubbles: false }));
      if (!topModal.isConnected) {
        e.preventDefault();
        return;
      }
    }

    const profileCloseBtn = root.querySelector<HTMLButtonElement>(
      '.ag-user-profile .ag-up-topbar > .ag-up-topbar__btn:first-child',
    );
    if (profileCloseBtn) {
      profileCloseBtn.click();
      e.preventDefault();
      return;
    }

    if (mobileChatOpen || mobileSettingsOpen) {
      closeMobileDetail();
      e.preventDefault();
      return;
    }

    if (
      tryClearSearchInput('.ag-mm .ag-search-row input', typing) ||
      tryClearSearchInput('.ag-archive-search-wrap input', typing)
    ) {
      e.preventDefault();
      return;
    }

    if (isDesktop() && activeTab === 'settings' && desktopSettingsSubOpen && !typing) {
      stepBackDesktopSettings();
      e.preventDefault();
      return;
    }

    const archiveBackBtn = root.querySelector<HTMLButtonElement>('.ag-archive-header .ag-icon-btn');
    if (archiveBackBtn && archiveBackBtn.getClientRects().length > 0 && !typing) {
      archiveBackBtn.click();
      e.preventDefault();
      return;
    }

    const servicesBackBtn = root.querySelector<HTMLButtonElement>(
      '.ag-left-pane > .ag-list-pane > .ag-chat-header > .ag-icon-btn:first-child, .ag-left-pane > .ag-list-pane > .ag-ai-shell .ag-ai-topbar .ag-icon-btn:first-child',
    );
    if (servicesBackBtn && servicesBackBtn.getClientRects().length > 0 && !typing) {
      servicesBackBtn.click();
      e.preventDefault();
      return;
    }

    if (isDesktop() && activeChatId && !typing) {
      activeChatId = null;
      mountRight();
      chatListRef?.__refresh?.();
      e.preventDefault();
      return;
    }
  };

  const onKeyDownCapture = (e: KeyboardEvent) => {
    if (e.key === 'Escape') {
      escHandledByChild = Boolean(document.querySelector(SELF_CLOSING_OVERLAY_SELECTOR));
    }
  };

  const onKeyDown = (e: KeyboardEvent) => {
    const target = e.target as HTMLElement | null;
    const typing =
      !!target &&
      (target.tagName === 'INPUT' || target.tagName === 'TEXTAREA' || target.isContentEditable);

    if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'k') {
      e.preventDefault();
      if (activeTab !== 'chats') goTab('chats');
      if (mobileChatOpen || mobileSettingsOpen) {
        closeMobileDetail();
      }
      requestAnimationFrame(() => focusChatSearchFn?.());
      return;
    }

    if (e.key === 'Escape') {
      handleEscape(e, typing);
      return;
    }

    // Telegram Web behaviour: typing anywhere focuses the composer of the open chat.
    if (
      isDesktop() &&
      !typing &&
      activeTab === 'chats' &&
      activeChatId &&
      !e.ctrlKey &&
      !e.metaKey &&
      !e.altKey &&
      e.key.length === 1
    ) {
      const input = root.querySelector('.ag-msg-input') as HTMLInputElement | null;
      input?.focus();
    }
  };

  let wasDesktop = isDesktop();
  const onResize = () => {
    const now = isDesktop();
    if (now !== wasDesktop) {
      wasDesktop = now;
      render();
      return;
    }
    if (now && leftPaneRef) {
      const maxW = Math.max(300, Math.floor(window.innerWidth * 0.5));
      const current = leftPaneRef.getBoundingClientRect().width;
      if (current > maxW) leftPaneRef.style.width = `${maxW}px`;
    }
  };

  window.addEventListener('keydown', onKeyDownCapture, true);
  window.addEventListener('keydown', onKeyDown);
  window.addEventListener('resize', onResize);
  const unsubI18n = i18nStore.subscribe(render);
  const unsubChats = chatStore.subscribe(() => {});

  render();
  const unlockPasscode = mountPasscodeLock(root);

  (root as unknown as { __cleanup?: () => void }).__cleanup = () => {
    unlockPasscode();
    window.removeEventListener('keydown', onKeyDownCapture, true);
    window.removeEventListener('keydown', onKeyDown);
    window.removeEventListener('resize', onResize);
    unsubI18n();
    unsubChats();
    teardownDetailOverlay();
    cleanupLeft?.();
    cleanupRight?.();
    cleanupHeader?.();
  };

  return root;
}
