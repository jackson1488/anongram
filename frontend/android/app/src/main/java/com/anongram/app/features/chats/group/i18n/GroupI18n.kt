package com.anongram.app.features.chats.group.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.anongram.app.core.i18n.AppLanguage
import com.anongram.app.core.i18n.LanguageSettingsStore

interface GroupStrings {
    val back: String
    val save: String
    val create: String
    val cancel: String
    val search: String
    val copy: String
    val share: String
    val copiedToast: String

    // Создание группы
    val createGroupTitle: String
    val selectMembersSubtitle: String
    val whoWouldYouLikeToAdd: String
    val globalSearchSection: String
    val offlineLabel: String
    val groupNamePlaceholder: String
    val autoDeleteMessages: String
    val autoDeleteOff: String
    val autoDelete1Day: String
    val autoDelete7Days: String
    val autoDelete1Month: String
    val autoDeleteCustom: String
    val autoDeleteFooter: String
    val noContactsYet: String

    // Чат группы
    val addMembers: String
    val youCreatedGroup: String
    val groupCapabilitiesTitle: String
    val capMembersLimit: String
    val capSharedHistory: String
    val capPublicLinks: String
    val capDifferentRights: String
    val menuNotifications: String
    val menuSearch: String
    val menuClearHistory: String
    val clearHistoryConfirmTitle: String
    val clearHistoryConfirmMsg: String
    val clearHistoryForEveryone: String
    val menuDeleteAndLeave: String
    val joinedViaLinkSuffix: String
    fun membersCount(count: Int): String

    // Профиль группы
    val actionChat: String
    val actionSound: String
    val actionMuted: String
    val actionVideoChat: String
    val actionLeave: String
    val tabSaved: String
    val emptySectionLabel: String
    val roleOwner: String
    val roleAdmin: String
    val online: String
    val lastSeenRecently: String
    val videoChatSoonToast: String
    val videoChatTitle: String
    val videoChatE2eeReady: String
    val videoChatMicOn: String
    val videoChatMicOff: String
    val videoChatCamOn: String
    val videoChatCamOff: String
    val videoChatEnd: String
    val makeAdmin: String
    val revokeAdmin: String
    val removeFromGroup: String
    val banFromGroup: String
    val banFromGroupConfirm: String
    fun actionGroupMemberBanned(actor: String): String
    fun actionGroupMemberUnbanned(actor: String): String
    fun actionGroupAdminAppointed(actor: String, target: String): String
    fun actionGroupAdminRevoked(actor: String, target: String): String
    fun actionGroupSettingsChanged(actor: String): String
    fun actionGroupInviteChanged(actor: String): String
    val ownerPermissionsTitle: String
    val groupMemberUpdateFailed: String
    val addAdminTitle: String
    val adminPermissionsTitle: String
    val adminPermissionsHeader: String
    val adminEditRights: String
    val adminInviteLinksRight: String
    val adminRemoveMembersRight: String
    val adminDeleteMessagesRight: String
    val adminBanMembersRight: String
    val adminEditTagsRight: String
    val adminGreetingsRight: String
    val adminBroadcastsRight: String
    val adminAppointRight: String
    val adminAnonymousRight: String
    val adminFutureRight: String
    val adminInheritedRightTitle: String
    val adminInheritedRightMessage: String
    val adminPaletteDescription: String
    val adminTagUseThemeColor: String
    val memberPermissionsHeader: String
    val memberTagColor: String
    val memberTagPlaceholder: String
    val memberTagFooter: String
    val memberTagPreviewSample: String
    val leaveGroupConfirmTitle: String
    val leaveGroupConfirmMsg: String
    val leaveConfirmBtn: String

    // Добавить участников
    val inviteViaLink: String
    val contactsInGroup: String
    val otherContacts: String
    val addMembersFailed: String
    val inviteNetworkError: String
    val addedToGroupToast: String

    // Изменить группу
    val editTitle: String
    val selectPhoto: String
    val descriptionOptional: String
    val groupType: String
    val groupTypePrivate: String
    val groupTypePublic: String
    val chatHistory: String
    val historyHidden: String
    val historyVisible: String
    val topics: String
    val topicsFooter: String
    val reactions: String
    val reactionsAll: String
    val reactionsSome: String
    val reactionsOff: String
    val greeting: String
    val groupChatEventSettings: String
    val groupChatEventJoins: String
    val groupChatEventAdditions: String
    val groupChatEventProfile: String
    val groupChatEventOther: String
    val groupChatEventFooter: String
    val groupChatEventSaveFailed: String
    val groupGreetingIntro: String
    val groupGreetingNewMembers: String
    val groupGreetingTapHint: String
    val groupGreetingDeleteConfirm: String
    val groupGreetingEmpty: String
    val groupGreetingPlaceholder: String
    val groupGreetingDetails: String
    val groupGreetingPhoto: String
    val groupGreetingRemovePhoto: String
    val groupGreetingDisable: String
    val groupGreetingFailed: String
    val groupGreetingPhotoFailed: String
    val groupGreetingLimit: String
    fun actionChatEventsUpdated(actor: String): String
    fun actionGreetingUpdated(actor: String): String
    fun actionGreetingRemoved(actor: String): String
    val greetingOff: String
    val greetingOn: String
    val permissions: String
    val inviteLinks: String
    val administrators: String
    val members: String
    val addToCommunity: String
    val addToCommunityFooter: String
    val deleteAndLeaveGroup: String
    val encryptionSettings: String
    val rosterVerification: String
    val rosterReadOnly: String
    val rosterReview: String
    val rosterConfirm: String
    val rosterCode: String
    val rosterVerified: String
    val rosterRefreshing: String
    val rosterRefreshFailed: String
    val rosterWaitingForOwner: String
    val rosterSavedOwner: String
    val rosterOwnerMaster: String
    val rosterRefresh: String
    val protectedEntryPrompt: String
    val inviteMembershipVerifying: String
    val groupEntryMode: String
    val groupEntryOrdinary: String
    val groupEntryProtected: String
    val groupEntryOrdinaryHint: String
    val groupEntryProtectedHint: String
    val rosterVerificationFailed: String
    val pairwiseMode: String
    val senderKeysMode: String
    val groupMasterOnly: String
    val groupAllDevices: String
    val groupDeliveryDevices: String
    val pairwiseMemberLimit: String
    val groupEncryptionSaveFailed: String
    val groupMasterOnlyHere: String
    val groupInviteJoinFilter: String
    val groupJoinRequestRejected: String
    val groupJoinRequestApproved: String
    fun actionGroupJoinRequestCreated(actor: String): String
    fun actionGroupJoinRequestApproved(actor: String, target: String): String
    fun actionGroupOwnershipTransferred(actor: String, target: String): String
    val groupMemberRightsChanged: String
    val groupEncryptionChanged: String
    val protectContent: String
    val protectContentFooter: String
    val publicLinkLabel: String
    val publicLinkPlaceholder: String
    val groupTypePrivateDesc: String
    val groupTypePublicDesc: String

    // Разрешения
    val permissionsTitle: String
    val memberCapabilitiesHeader: String
    val permSendText: String
    val permSendMedia: String
    val permPhotos: String
    val permVideos: String
    val permStickersGifs: String
    val permMusic: String
    val permFiles: String
    val permVoice: String
    val permVideoMessages: String
    val permEmbedLinks: String
    val permPolls: String
    val permContactsGeo: String
    val permAddMembers: String
    val permPinMessages: String
    val permChangeOwnTag: String
    val permChangeGroupInfo: String
    val permRestrictCopyForward: String
    val permBlockScreenshots: String
    val slowModeTitle: String
    val slowModeFooter: String

    // Пригласительные ссылки и Новая ссылка
    val inviteLinksTitle: String
    val inviteLinksCaption: String
    val inviteLinkCardTitle: String
    val getQrCode: String
    val resetLink: String
    val linkResetToast: String
    val createLink: String
    val createLinkFooter: String
    val additionalLinksHeader: String
    val qrCodeTitle: String
    val qrCodeCaption: String
    val newLinkTitle: String
    val timeLimitTitle: String
    val time1Hour: String
    val time1Day: String
    val time1Week: String
    val infinitySymbol: String
    val chooseOtherPeriod: String
    val timeLimitFooter: String
    val userLimitTitle: String
    val chooseOtherNumber: String
    val userLimitFooter: String
    val joinRequestsTitle: String
    val joinRequestsFooter: String
    val linkNameOptional: String
    val linkNameFooter: String
    val revokeLink: String
    val linkRevokedLabel: String

    // Мульти-аватары
    val menuSetPrimaryPhoto: String
    val menuDeletePhoto: String
    val photoCounterOf: String
    val addPhotoToGroup: String

    // Оформление группы и передача прав
    val appearance: String
    val appearanceResetColor: String
    val appearanceBgEmoji: String
    val appearanceEmojiPack: String
    val appearanceEmojiStatus: String
    val appearanceColorFooter: String
    val appearanceEmojiPackFooter: String
    val appearanceStatusFooter: String
    val appearanceUseWallpaper: String
    val appearanceEditWallpaper: String
    val appearanceCurrentWallpaper: String
    val appearanceChooseGallery: String
    val appearancePhotoLoading: String
    val appearancePhotoFailed: String
    val appearanceWallpaperDim: String
    val appearanceWallpaperMotion: String
    val appearanceSharedPhotoNotice: String
    val appearanceWallpaperTitle: String
    val appearanceWallpaperFooter: String
    val appearanceNoWallpaper: String
    fun actionWallpaperUpdated(actor: String): String
    fun actionAppearanceUpdated(actor: String): String
    val appearancePreviewGreeting: String
    val appearancePreviewQuestion: String
    val appearancePreviewReply: String
    val appearanceThemeFooter: String
    val appearanceChatTheme: String
    val appearanceOpenPalette: String
    val appearanceUseAppTheme: String
    val appearanceThemeLight: String
    val appearanceThemeDark: String
    val appearanceThemeViolet: String
    val appearanceThemeBlue: String
    val appearanceThemeGreen: String
    val appearanceUseAppWallpaper: String
    val appearanceLocalWallpaper: String
    val appearanceWallpaperAurora: String
    val appearanceWallpaperSunset: String
    val appearanceWallpaperForest: String
    val appearanceWallpaperGraphite: String
    val appearanceWallpaperBlur: String
    val appearanceSaving: String
    val appearanceSaveFailed: String
    val appearanceProfileColor: String
    val appearanceThemeMonochrome: String
    val appearanceThemeRed: String
    val appearanceThemeAmber: String
    val appearancePreviewLight: String
    val appearancePreviewDark: String
    val appearanceMatchChatTheme: String
    val recentActionsVisibilityFailed: String
    val groupModerationDeleteFailed: String
    fun actionScreenshotsBlocked(actor: String): String
    fun actionScreenshotsAllowed(actor: String): String
    fun actionCopyForwardBlocked(actor: String): String
    fun actionCopyForwardAllowed(actor: String): String
    fun actionRecentActionsOpened(actor: String): String
    fun actionRecentActionsClosed(actor: String): String
    fun actionMessageModerated(actor: String): String
    val appearanceApplyChanges: String
    val appearanceNone: String
    val transferOwnership: String
    val transferOwnershipConfirmTitle: String
    val transferOwnershipConfirmMsg: String
    val slowModeWaitToast: String
    val permissionDeniedToast: String
    val addSelectedMembersBtn: String
    val inviteRestrictedTitle: String
    val inviteRestrictedSingle: String
    val inviteRestrictedMulti: String
    val sendInviteLinkBtn: String
    val inviteLinkSentToast: String
    val recentActions: String
    val allActions: String
    val recentActionsInfoTitle: String
    val recentActionsInfoBody: String
    val recentActionsSettings: String
    val recentActionsSelectTypes: String
    val recentActionsSelectAdmins: String
    val recentActionsAllAdmins: String
    val recentActionsApplyFilter: String
    val recentActionsEmpty: String
    val recentActionsCatMembers: String
    val recentActionsCatSettings: String
    val recentActionsCatMessages: String
    val recentActionsVisibilityHeader: String
    val recentActionsForAllLabel: String
    val recentActionsForAllFooter: String
    val leaveGroupOnly: String
    val resetCustomPermissions: String
    val groupMessagingRestrictedBanner: String
    val groupYouAreBanned: String
    val groupBannedMembers: String
    val groupBannedMembersEmpty: String
    val groupUnbanMember: String
    val groupUnbanConfirm: String
    val groupHideMembers: String
    val groupHideMembersHint: String
    val memberPermissionsTitle: String
    val groupChatEventsAll: String
    val groupChatEventsAllHint: String
    val groupTextRestrictedPlaceholder: String
    val joinRequestsToggle: String
    val applyToExistingLinksTitle: String
    val applyToExistingLinksMsg: String
    val applyBtn: String
    val doNotApplyBtn: String

    // Счётчики ссылок, профиль публичной группы и сервисные события
    fun inviteJoinedCount(count: Int): String
    val inviteNoJoinedYet: String
    val inviteJoinedUsersHeader: String
    val inviteLinkInfoTitle: String
    val invitePermanentLabel: String
    val inviteExpiredStatus: String
    val inviteLimitReachedStatus: String
    val inviteRemainingPrefix: String
    val inviteUsesLeftSuffix: String
    val openGroupBtn: String
    val publicGroupLinkLabel: String
    val invitedMembersHeader: String
    val invitedMembersEmptyHint: String
    val inviteExpiredError: String
    val inviteLimitError: String
    val inviteRevokedError: String
    val inviteInvalidError: String
    fun serviceGroupCreated(actor: String, title: String): String
    fun serviceMemberJoined(actor: String): String
    fun serviceMemberJoinedViaLink(actor: String): String
    fun serviceMemberAdded(actor: String, target: String): String
    fun serviceMemberRemoved(actor: String, target: String): String
    fun serviceMemberLeft(actor: String): String
    fun serviceTitleChanged(actor: String, title: String): String
    fun serviceAvatarUpdated(actor: String): String
    fun serviceAvatarRemoved(actor: String): String
    fun serviceMsgDeletedByAdmin(actor: String, target: String): String
    fun serviceMessagePinned(actor: String): String
}

object GroupI18n {
    fun forLanguage(language: AppLanguage): GroupStrings =
        if (language == AppLanguage.EN) GroupStringsEn else GroupStringsRu

    val current: GroupStrings
        @Composable get() {
            val lang by LanguageSettingsStore.language.collectAsState()
            return forLanguage(lang)
        }
}
