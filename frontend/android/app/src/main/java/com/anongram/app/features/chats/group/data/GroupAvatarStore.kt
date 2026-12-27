package com.anongram.app.features.chats.group.data

import android.content.ContentValues
import android.content.Context
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.features.profile.avatar.ProfileAvatar
import com.anongram.app.features.profile.avatar.ProfileAvatarStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray

/**
 * Постоянное хранилище мульти-аватарок для каждой группы (`groupId -> List<ProfileAvatar>`).
 * Сохраняется в SQLCipher (`groups.avatar_ref` и `chats.avatar_ref`) и синхронизируется с сервером.
 */
object GroupAvatarStore {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _avatarsByGroup = MutableStateFlow<Map<String, List<ProfileAvatar>>>(emptyMap())
    val avatarsByGroup: StateFlow<Map<String, List<ProfileAvatar>>> = _avatarsByGroup.asStateFlow()

    @Volatile
    private var appContext: Context? = null

    init {
        AnonGramEncryptedDb.addScopeResetListener { _, _ ->
            _avatarsByGroup.value = emptyMap()
        }
    }

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun avatarsFor(groupId: String): List<ProfileAvatar> =
        _avatarsByGroup.value[groupId].orEmpty()

    fun primaryAvatarFor(groupId: String): ProfileAvatar =
        _avatarsByGroup.value[groupId]?.firstOrNull() ?: ProfileAvatar.None

    fun primarySpecFor(groupId: String): String =
        encodeSingle(primaryAvatarFor(groupId))

    fun storedSpec(groupId: String): String = JSONArray().apply {
        avatarsFor(groupId).map(::encodeSingle).filter { it.isNotBlank() }.forEach { put(it) }
    }.toString()

    fun loadFromDbSpec(groupId: String, rawSpec: String?) {
        val clean = rawSpec?.trim().orEmpty()
        if (clean.isBlank()) return
        val list = decodeList(clean)
        if (list.isNotEmpty()) {
            _avatarsByGroup.update { it + (groupId to list) }
        }
    }

    fun addAvatar(groupId: String, avatar: ProfileAvatar, publish: Boolean = true) {
        if (avatar is ProfileAvatar.None) return
        _avatarsByGroup.update { map ->
            val current = map[groupId].orEmpty()
            val updated = listOf(avatar) + current.filterNot { it == avatar }
            map + (groupId to updated.take(12))
        }
        if (publish) persistAndSync(groupId, emitServiceAction = "AVATAR_UPDATED")
    }

    fun setPrimaryAvatar(groupId: String, index: Int) {
        _avatarsByGroup.update { map ->
            val current = map[groupId].orEmpty()
            if (index !in current.indices || index == 0) return@update map
            val chosen = current[index]
            val reordered = listOf(chosen) + current.filterIndexed { i, _ -> i != index }
            map + (groupId to reordered)
        }
        persistAndSync(groupId, emitServiceAction = "AVATAR_UPDATED")
    }

    fun removeAvatarAt(groupId: String, index: Int) {
        var remainingEmpty = false
        _avatarsByGroup.update { map ->
            val current = map[groupId].orEmpty()
            if (index !in current.indices) return@update map
            val updated = current.filterIndexed { i, _ -> i != index }
            remainingEmpty = updated.isEmpty()
            if (updated.isEmpty()) map - groupId else map + (groupId to updated)
        }
        persistAndSync(groupId, emitServiceAction = if (remainingEmpty) "AVATAR_REMOVED" else null)
    }

    fun clearGroup(groupId: String) {
        _avatarsByGroup.update { it - groupId }
    }

    fun publishInitial(groupId: String, avatar: ProfileAvatar) {
        addAvatar(groupId, avatar, publish = false)
        persistAndSync(groupId)
    }

    private fun persistAndSync(groupId: String, emitServiceAction: String? = null) {
        val list = _avatarsByGroup.value[groupId].orEmpty()
        val encodedJson = JSONArray().apply {
            list.map { encodeSingle(it) }.filter { it.isNotBlank() }.forEach { put(it) }
        }.toString()
        val primaryAvatar = list.firstOrNull()
        val localPrimarySpec = primaryAvatar?.let { encodeSingle(it) }.orEmpty()

        com.anongram.app.core.db.AnonGramGroupsDb.updateGroupAvatarSpec(
            groupId = groupId,
            encodedListJson = encodedJson,
            primarySpec = localPrimarySpec.ifBlank { null }
        )

        DbGroupRepository.groupsFlow.value[groupId]?.let { details ->
            com.anongram.app.features.chats.data.InMemoryChatListRepository.activeInstance?.upsertGroupSessionFromSync(
                details,
                localPrimarySpec.ifBlank { null }
            )
        }

        val ctx = appContext ?: AnonGramEncryptedDb.getAppContextOrNull()
        if (ctx != null) {
            scope.launch {
                val transportSpec = when (primaryAvatar) {
                    null, is ProfileAvatar.None -> ""
                    is ProfileAvatar.Emoji -> encodeSingle(primaryAvatar)
                    else -> ProfileAvatarStore.encodeContactAvatarSpec(primaryAvatar, ctx) ?: return@launch
                }
                val confirmed = GroupRemoteApi.updateGroup(ctx, groupId, avatarSpec = transportSpec)
                    .getOrNull() ?: return@launch
                DbGroupRepository.upsertFromServerSnapshot(confirmed)
                if (!emitServiceAction.isNullOrBlank()) {
                    com.anongram.app.features.transfer.MultiDeviceChatSyncManager.sendGroupServiceEvent(
                        context = ctx,
                        groupId = groupId,
                        serviceAction = emitServiceAction,
                        photoSpec = if (emitServiceAction == "AVATAR_UPDATED") transportSpec else ""
                    )
                }
            }
        }
    }

    fun encodeSingle(avatar: ProfileAvatar): String = when (avatar) {
        is ProfileAvatar.None -> ""
        is ProfileAvatar.Photo -> avatar.uriString
        is ProfileAvatar.Video -> "video|${avatar.uriString}"
        is ProfileAvatar.Emoji -> "emoji|${avatar.emoji}|${avatar.bgStartArgb}|${avatar.bgEndArgb}"
    }

    private fun decodeList(raw: String): List<ProfileAvatar> {
        val trimmed = raw.trim()
        if (trimmed.startsWith("[")) {
            val arr = runCatching { JSONArray(trimmed) }.getOrNull() ?: return emptyList()
            return (0 until arr.length()).mapNotNull { i ->
                decodeSingle(arr.optString(i, "")).takeIf { it !is ProfileAvatar.None }
            }
        }
        val single = decodeSingle(trimmed)
        return if (single is ProfileAvatar.None) emptyList() else listOf(single)
    }

    private fun decodeSingle(spec: String): ProfileAvatar {
        val clean = spec.trim()
        if (clean.isBlank()) return ProfileAvatar.None
        if (clean.startsWith("video|")) {
            val uri = clean.removePrefix("video|")
            if (uri.isNotBlank()) return ProfileAvatar.Video(uri)
        }
        return ProfileAvatarStore.parseContactAvatarSpec(clean)
    }
}
