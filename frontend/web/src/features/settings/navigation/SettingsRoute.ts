export type SettingsRoute =
  | 'main'
  | 'search'
  | 'myQr'
  | 'account'
  | 'chatAppearance'
  | 'privacy'
  | 'security'
  | 'notifications'
  | 'dataStorage'
  | 'animations'
  | 'devices'
  | 'battery'
  | 'language'
  | 'modules'
  | 'moduleVoice'
  | 'moduleTranslation'
  | 'moduleLocalAi'
  | 'moduleFonts'
  | 'deleteAccount'
  | 'chatTheme'
  | 'chatWallpapers'
  | 'blockedUsers'
  | 'privacyLastSeen'
  | 'privacyTyping'
  | 'privacyProfilePhotos'
  | 'privacyCalls'
  | 'privacyVoice'
  | 'privacyVideo'
  | 'privacyBirthday'
  | 'privacyBio'
  | 'privacyInvites'
  | 'animationsMessages'
  | 'animationsTransitions';

export function isPrivacySubRoute(route: SettingsRoute): boolean {
  return (
    route === 'blockedUsers' ||
    route === 'privacyLastSeen' ||
    route === 'privacyTyping' ||
    route === 'privacyProfilePhotos' ||
    route === 'privacyCalls' ||
    route === 'privacyVoice' ||
    route === 'privacyVideo' ||
    route === 'privacyBirthday' ||
    route === 'privacyBio' ||
    route === 'privacyInvites'
  );
}
