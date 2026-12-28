package com.anongram.app.features.chats.group.domain

internal data class GroupAppearanceEdits(
    val profileColorIndex: Int? = null,
    val backgroundEmoji: String? = null,
    val chatTheme: String? = null,
    val wallpaperId: String? = null,
    val wallpaperBlur: Boolean? = null,
    val wallpaperPhotoSpec: String? = null,
    val wallpaperDim: Int? = null,
    val wallpaperMotion: Boolean? = null
) {
    fun applyTo(current: GroupAppearanceUi): GroupAppearanceUi = current.copy(
        profileColorIndex = profileColorIndex ?: current.profileColorIndex,
        backgroundEmoji = backgroundEmoji ?: current.backgroundEmoji,
        chatTheme = chatTheme ?: current.chatTheme,
        wallpaperId = wallpaperId ?: current.wallpaperId,
        wallpaperBlur = wallpaperBlur ?: current.wallpaperBlur,
        wallpaperPhotoSpec = wallpaperPhotoSpec ?: current.wallpaperPhotoSpec,
        wallpaperDim = (wallpaperDim ?: current.wallpaperDim).coerceIn(0,100),
        wallpaperMotion = wallpaperMotion ?: current.wallpaperMotion
    )
}
