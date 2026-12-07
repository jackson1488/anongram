package com.anongram.app.features.chats.group.data

import com.anongram.app.features.profile.avatar.ProfileAvatar
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Локальное хранилище мульти-аватарок для каждой группы (`groupId -> List<ProfileAvatar>`).
 * Поддерживает несколько фото/видео/эмодзи в группе, выбор главного и удаление —
 * полностью совместимо с [com.anongram.app.features.profile.avatar.ProfileAvatarView].
 */
object GroupAvatarStore {
    private val _avatarsByGroup = MutableStateFlow<Map<String, List<ProfileAvatar>>>(emptyMap())
    val avatarsByGroup: StateFlow<Map<String, List<ProfileAvatar>>> = _avatarsByGroup.asStateFlow()

    fun avatarsFor(groupId: String): List<ProfileAvatar> =
        _avatarsByGroup.value[groupId].orEmpty()

    fun primaryAvatarFor(groupId: String): ProfileAvatar =
        _avatarsByGroup.value[groupId]?.firstOrNull() ?: ProfileAvatar.None

    fun addAvatar(groupId: String, avatar: ProfileAvatar) {
        if (avatar is ProfileAvatar.None) return
        _avatarsByGroup.update { map ->
            val current = map[groupId].orEmpty()
            val updated = listOf(avatar) + current.filterNot { it == avatar }
            map + (groupId to updated.take(12))
        }
    }

    fun setPrimaryAvatar(groupId: String, index: Int) {
        _avatarsByGroup.update { map ->
            val current = map[groupId].orEmpty()
            if (index !in current.indices || index == 0) return@update map
            val chosen = current[index]
            val reordered = listOf(chosen) + current.filterIndexed { i, _ -> i != index }
            map + (groupId to reordered)
        }
    }

    fun removeAvatarAt(groupId: String, index: Int) {
        _avatarsByGroup.update { map ->
            val current = map[groupId].orEmpty()
            if (index !in current.indices) return@update map
            val updated = current.filterIndexed { i, _ -> i != index }
            if (updated.isEmpty()) map - groupId else map + (groupId to updated)
        }
    }

    fun clearGroup(groupId: String) {
        _avatarsByGroup.update { it - groupId }
    }
}
