package com.anongram.app.features.chats.group.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.AnonGramGroupsDb
import com.anongram.app.core.db.schema.chats.ChatsDbDao
import com.anongram.app.features.auth.data.crypto.KeystoreVault
import com.anongram.app.features.chats.group.GroupChatSession
import com.anongram.app.features.chats.group.domain.ChatHistoryVisibility
import com.anongram.app.features.chats.group.domain.GroupAppearanceUi
import com.anongram.app.features.chats.group.domain.GroupCreateDraft
import com.anongram.app.features.chats.group.domain.GroupDetailsUi
import com.anongram.app.features.chats.group.domain.GroupInviteLinkUi
import com.anongram.app.features.chats.group.domain.GroupMemberRole
import com.anongram.app.features.chats.group.domain.GroupMemberUi
import com.anongram.app.features.chats.group.domain.GroupPermissionsUi
import com.anongram.app.features.chats.group.domain.GroupReactionsMode
import com.anongram.app.features.chats.group.domain.GroupType
import com.anongram.app.features.chats.group.domain.IGroupRepository
import com.anongram.app.features.chats.common.ChatSecurityTier
import com.anongram.app.features.profile.avatar.ProfileAvatar
import com.anongram.app.features.chats.messages.state.SelfDestruct
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Постоянный репозиторий групп поверх SQLCipher ([AnonGramEncryptedDb]) + Zero-Knowledge синхронизация через [GroupRemoteApi].
 */
object DbGroupRepository : IGroupRepository {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _groupsFlow = MutableStateFlow<Map<String, GroupDetailsUi>>(emptyMap())
    override val groupsFlow: StateFlow<Map<String, GroupDetailsUi>> = _groupsFlow.asStateFlow()
    private val pendingCreateIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val pendingRosterHistory = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private data class MembershipRequest(val context: Context, val session: AnonGramEncryptedDb.DbScopeEvent)

    private val membershipRefresh = Channel<MembershipRequest>(Channel.CONFLATED)
    private var loadedGroupsDb: androidx.sqlite.db.SupportSQLiteDatabase? = null

    @Volatile
    private var appContext: Context? = null

    init {
        scope.launch {
            for ((context, session) in membershipRefresh) {
                try {
                    fetchGroupMembership(context, session)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    android.util.Log.w("DbGroupRepository", "Group list refresh could not be applied")
                }
            }
        }
        AnonGramEncryptedDb.addScopeResetListener { _, lockedOrResetting ->
            _groupsFlow.value = emptyMap()
            if (!lockedOrResetting) {
                reloadFromDb()
            }
        }
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        GroupAvatarStore.init(context)
        reloadFromDb()
    }

    fun isGroup(chatId: String): Boolean =
        _groupsFlow.value.containsKey(chatId) || AnonGramGroupsDb.hasGroupChat(chatId)

    fun findByInviteOrHandle(rawCode: String): GroupDetailsUi? {
        val clean = rawCode.trim().removePrefix("+").removePrefix("@").lowercase()
        if (clean.isBlank()) return null
        return _groupsFlow.value.values.firstOrNull { g ->
            (g.publicHandle.isNotBlank() && g.publicHandle.trim().removePrefix("@").equals(clean, ignoreCase = true)) ||
                g.inviteLinks.any { inv ->
                    val invCode = inv.url.substringAfterLast("/+").removePrefix("+").trim()
                    !inv.isRevoked && (invCode.equals(clean, ignoreCase = true) || inv.id.equals(clean, ignoreCase = true))
                }
        }
    }

    /**
     * Вычисляет реальные права участника в группе:
     * Владелец и Админы НИКОГДА не ограничиваются правами группы;
     * для обычных участников действуют индивидуальные исключения ([GroupMemberUi.customPermissions]),
     * либо общие права группы ([GroupDetailsUi.permissions]).
     */
    fun effectivePermissionsFor(group: GroupDetailsUi, publicId: String): GroupPermissionsUi {
        val cleanPid = publicId.trim().lowercase().removePrefix("dm_")
        val member = if (cleanPid.isNotBlank()) {
            group.members.firstOrNull {
                it.id.trim().lowercase().removePrefix("dm_") == cleanPid
            }
        } else null
        if (member?.role == GroupMemberRole.OWNER) {
            return GroupPermissionsUi(blockScreenshots = group.permissions.blockScreenshots, removeMembers = true, moderateMessages = true, editGreeting = true)
        }
        val memberPermissions = member?.customPermissions ?: group.permissions
        if (group.viewerBanned) {
            return memberPermissions.withAllMedia(false).copy(
                sendText = false, sendStickersAndGifs = false, sendVoiceMessages = false,
                sendVideoMessages = false, addMembers = false, pinMessages = false,
                changeGroupInfo = false, changeOwnTag = false, removeMembers = false,
                moderateMessages = false, editGreeting = false
            )
        }
        val permissions = memberPermissions.copy(
            blockScreenshots = group.permissions.blockScreenshots || memberPermissions.blockScreenshots,
            removeMembers = false,
            moderateMessages = false,
            editGreeting = false
        )
        if (member?.role == GroupMemberRole.ADMIN) {
            return permissions.copy(
                addMembers = member.adminPermissions?.addMembers == true,
                changeGroupInfo = permissions.changeGroupInfo || member.adminPermissions?.changeGroupInfo == true,
                pinMessages = permissions.pinMessages || member.adminPermissions?.pinMessages == true,
                removeMembers = member.adminPermissions?.removeMembers == true,
                moderateMessages = member.adminPermissions?.moderateMessages == true,
                editGreeting = member.adminPermissions?.editGreeting == true
            )
        }
        return permissions
    }

    fun effectivePermissionsForSelf(context: Context, chatId: String): GroupPermissionsUi? {
        val group = _groupsFlow.value[chatId] ?: return null
        val myId = KeystoreVault(context).loadIdentity()?.publicId.orEmpty()
        return effectivePermissionsFor(group, myId)
    }

    fun syncFromServer(context: Context) {
        val app = context.applicationContext
        appContext = app
        val session = AnonGramEncryptedDb.scopeStateFlow.value
        if (session.unlocked && AnonGramGroupsDb.isUnlocked()) {
            membershipRefresh.trySend(MembershipRequest(app, session))
        }
    }

    private suspend fun fetchGroupMembership(context: Context, session: AnonGramEncryptedDb.DbScopeEvent) {
        if (AnonGramEncryptedDb.scopeStateFlow.value != session) return
        val myId = KeystoreVault(context).loadIdentity()?.publicId?.takeIf { it.isNotBlank() } ?: return
        for ((groupId, role) in AnonGramGroupsDb.listDeletedTombstones()) {
            if (AnonGramEncryptedDb.scopeStateFlow.value != session) return
            if (role == "OWNER") GroupRemoteApi.deleteGroup(context, groupId)
            else if (role == "MEMBER") GroupRemoteApi.manageMember(context, groupId, "leave", myId)
        }

        val before = _groupsFlow.value
        val server = GroupRemoteApi.fetchMyGroups(context).getOrNull() ?: return
        AnonGramEncryptedDb.withNotificationSession(session) {
            applyGroupMembership(before, server)
        }
    }

    @Synchronized
    private fun applyGroupMembership(before: Map<String, GroupDetailsUi>, server: List<GroupDetailsUi>) {
        val change = GroupMembershipRefresh.reconcile(before, _groupsFlow.value, server, pendingCreateIds)
        change.removals.forEach(::removeGroupLocallyPhysically)
        change.upserts.forEach(::upsertFromServerSnapshot)
    }

    @Volatile
    private var memberAvatarColumnCheckedDb: Any? = null

    private fun ensureMemberAvatarColumn(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        if (memberAvatarColumnCheckedDb === db) return
        runCatching {
            var hasCol = false
            db.query("PRAGMA table_info(group_members)").use { c ->
                val nameIdx = c.getColumnIndex("name")
                while (c.moveToNext()) {
                    if (nameIdx >= 0 && c.getString(nameIdx) == "avatar_ref") {
                        hasCol = true
                        break
                    }
                }
            }
            if (!hasCol) {
                db.execSQL("ALTER TABLE group_members ADD COLUMN avatar_ref TEXT NOT NULL DEFAULT ''")
            }
            memberAvatarColumnCheckedDb = db
        }
    }

    @Synchronized
    private fun reloadFromDb() {
        val db = AnonGramGroupsDb.getDbOrNull() ?: return
        if (loadedGroupsDb === db) return
        ensureMemberAvatarColumn(db)
        val loaded = mutableMapOf<String, GroupDetailsUi>()
        runCatching {
            val greetingsByGroup = mutableMapOf<String, MutableList<com.anongram.app.features.chats.group.domain.GroupGreetingUi>>()
            db.query("SELECT group_id, entry_json FROM group_greeting_entries ORDER BY group_id, position").use { cursor ->
                while (cursor.moveToNext()) {
                    val entry = runCatching { GroupRemoteApi.parseGreeting(JSONObject(cursor.getString(1))) }.getOrNull()
                    if (entry != null) greetingsByGroup.getOrPut(cursor.getString(0)) { mutableListOf() }.add(entry)
                }
            }
            val membersByGroup = mutableMapOf<String, MutableList<GroupMemberUi>>()
            db.query(
                "SELECT group_id, public_id, display_name, role, custom_title, avatar_ref, COALESCE(restricted_rights_json, '{}'), admin_rights_json, tag_color, appointed_by, hidden_from_roster FROM group_members ORDER BY joined_at ASC",
                emptyArray()
            ).use { mc ->
                while (mc.moveToNext()) {
                    val gid = mc.getString(0)
                    val role = runCatching { GroupMemberRole.valueOf(mc.getString(3)) }.getOrDefault(GroupMemberRole.MEMBER)
                    membersByGroup.getOrPut(gid) { mutableListOf() }.add(
                        GroupMemberUi(
                            id = mc.getString(1),
                            name = mc.getString(2).ifBlank { mc.getString(1).take(10) },
                            role = role,
                            customTag = mc.getString(4).takeIf { it.isNotBlank() },
                            avatarUri = mc.getString(5).takeIf { it.isNotBlank() },
                            customPermissions = GroupRemoteApi.parsePermissionsOrNull(mc.getString(6)),
                            adminPermissions = if (role == GroupMemberRole.ADMIN) GroupRemoteApi.parseAdminPermissions(mc.getString(7)) else null,
                            tagColor = mc.getInt(8),
                            appointedBy = mc.getString(9),
                            hiddenFromRoster = mc.getInt(10) != 0
                        )
                    )
                }
            }

            val invitesByGroup = mutableMapOf<String, MutableList<GroupInviteLinkUi>>()
            db.query(
                "SELECT code, group_id, label, requires_approval, max_uses, uses, expires_at, revoked, is_primary FROM group_invites ORDER BY is_primary DESC, created_at DESC",
                emptyArray()
            ).use { ic ->
                while (ic.moveToNext()) {
                    val code = ic.getString(0)
                    val gid = ic.getString(1)
                    val list = invitesByGroup.getOrPut(gid) { mutableListOf() }
                    val isPrim = ic.getInt(8) != 0 || list.isEmpty()
                    list.add(
                        GroupInviteLinkUi(
                            id = code,
                            url = "https://api.anongram.kairat.engineer/+$code",
                            label = ic.getString(2),
                            isPrimary = isPrim,
                            requireApproval = ic.getInt(3) != 0,
                            usageLimit = ic.getInt(4).takeIf { it > 0 },
                            usesCount = ic.getInt(5),
                            expireSeconds = ic.getLong(6).takeIf { it > 0 },
                            isRevoked = ic.getInt(7) != 0
                        )
                    )
                }
            }

            db.query(
                "SELECT group_id, title, description, appearance_json, group_type, public_username, history_visibility, permissions_json, slow_mode_seconds, auto_delete_seconds, reactions_mode, encryption_mode, epoch, avatar_ref, COALESCE(join_approval_required, 0), COALESCE(recent_actions_public, 0), COALESCE(protect_content, 0), delivery_devices, hidden_chat_events_json, greeting_config_json, greeting_enabled, viewer_banned, hide_members, recent_actions_revision FROM groups ORDER BY updated_at DESC",
                emptyArray()
            ).use { gc ->
                while (gc.moveToNext()) {
                    val gid = gc.getString(0)
                    if (AnonGramGroupsDb.isGroupDeletedTombstone(gid)) continue
                    val avatarRef = gc.getString(13)
                    GroupAvatarStore.loadFromDbSpec(gid, avatarRef)
                    val permsObj = runCatching { JSONObject(gc.getString(7)) }.getOrNull() ?: JSONObject()
                    val details = GroupDetailsUi(
                        groupId = gid,
                        title = gc.getString(1),
                        description = gc.getString(2),
                        groupType = if (gc.getString(4) == "PUBLIC") GroupType.PUBLIC else GroupType.PRIVATE,
                        publicHandle = gc.getString(5),
                        historyVisibility = if (gc.getString(6) == "VISIBLE") ChatHistoryVisibility.VISIBLE else ChatHistoryVisibility.HIDDEN,
                        reactionsMode = runCatching { GroupReactionsMode.valueOf(gc.getString(10)) }.getOrDefault(GroupReactionsMode.ALL),
                        selfDestruct = run {
                            val targetMs = gc.getInt(9) * 1000L
                            SelfDestruct.entries.minByOrNull { kotlin.math.abs(it.ms - targetMs) } ?: SelfDestruct.OFF
                        },
                        permissions = GroupPermissionsUi(
                            sendText = permsObj.optBoolean("sendText", true),
                            sendPhotos = permsObj.optBoolean("sendPhotos", true),
                            sendVideos = permsObj.optBoolean("sendVideos", true),
                            sendStickersAndGifs = permsObj.optBoolean("sendStickersAndGifs", true),
                            sendMusic = permsObj.optBoolean("sendMusic", true),
                            sendFiles = permsObj.optBoolean("sendFiles", true),
                            sendVoiceMessages = permsObj.optBoolean("sendVoiceMessages", true),
                            sendVideoMessages = permsObj.optBoolean("sendVideoMessages", true),
                            embedLinks = permsObj.optBoolean("embedLinks", true),
                            sendPolls = permsObj.optBoolean("sendPolls", true),
                            sendContactsAndGeo = permsObj.optBoolean("sendContactsAndGeo", true),
                            addMembers = permsObj.optBoolean("addMembers", true),
                            pinMessages = permsObj.optBoolean("pinMessages", true),
                            changeOwnTag = permsObj.optBoolean("changeOwnTag", false),
                            changeGroupInfo = permsObj.optBoolean("changeGroupInfo", true),
                            restrictCopyForward = permsObj.optBoolean("restrictCopyForward", false),
                            blockScreenshots = permsObj.optBoolean("blockScreenshots", false)
                        ),
                        slowModeSeconds = gc.getInt(8),
                        members = membersByGroup[gid].orEmpty(),
                        inviteLinks = invitesByGroup[gid].orEmpty(),
                        appearance = GroupRemoteApi.parseAppearance(gc.getString(3)),
                        encryptionMode = gc.getString(11).ifBlank { "PAIRWISE" },
                        epoch = gc.getInt(12).coerceAtLeast(1),
                        joinApprovalRequired = gc.getInt(14) != 0,
                        recentActionsPublic = gc.getInt(15) != 0,
                        protectContent = gc.getInt(16) != 0,
                        deliveryDevices = gc.getString(17),
                        hiddenChatEvents = GroupRemoteApi.parseHiddenChatEvents(
                            runCatching { JSONArray(gc.getString(18)) }.getOrNull()
                        ),
                        greetings = greetingsByGroup[gid] ?: listOfNotNull(
                            runCatching { JSONObject(gc.getString(19)) }.getOrNull()
                                ?.takeIf { it.optLong("id") > 0 }?.let(GroupRemoteApi::parseGreeting)
                        ),
                        greetingEnabled = gc.getInt(20) != 0,
                        viewerBanned = gc.getInt(21) != 0,
                        hideMembers = gc.getInt(22) != 0,
                        recentActionsRevision = gc.getLong(23)
                    )
                    loaded[gid] = details
                }
            }
        }.getOrElse { return }
        if (AnonGramGroupsDb.getDbOrNull() !== db) return
        _groupsFlow.update { current -> loaded + current }
        loadedGroupsDb = db
        val existingChats = AnonGramGroupsDb.loadAllGroupChatMeta()
        var repaired = false
        for (group in _groupsFlow.value.values) {
            if (group.groupId in existingChats || AnonGramGroupsDb.isGroupDeletedTombstone(group.groupId)) continue
            val avatar = GroupAvatarStore.primarySpecFor(group.groupId).ifBlank { null }
            if (publishGroupChatMeta(group, avatar)) repaired = true
        }
        if (repaired) ChatsDbDao.notifyChatMetaUpdated()
    }

    private fun publishGroupChatMeta(group: GroupDetailsUi, avatar: String?): Boolean =
        AnonGramGroupsDb.upsertGroupChatFromMembership(group.groupId, group.title, avatar, group.viewerBanned)

    private fun persistGroupToDb(details: GroupDetailsUi) {
        if (AnonGramGroupsDb.isGroupDeletedTombstone(details.groupId)) return
        val db = AnonGramGroupsDb.getDbOrNull() ?: return
        ensureMemberAvatarColumn(db)
        val now = System.currentTimeMillis()
        runCatching {
            val ownerId = details.members.firstOrNull { it.role == GroupMemberRole.OWNER }?.id.orEmpty()
            val gCv = ContentValues().apply {
                put("group_id", details.groupId)
                put("title", details.title)
                put("description", details.description)
                put("appearance_json", GroupRemoteApi.encodeAppearance(details.appearance))
                put("group_type", details.groupType.name)
                put("public_username", details.publicHandle)
                put("history_visibility", details.historyVisibility.name)
                put("permissions_json", GroupRemoteApi.encodePermissions(details.permissions))
                put("slow_mode_seconds", details.slowModeSeconds)
                put("auto_delete_seconds", (details.selfDestruct.ms / 1000L).toInt())
                put("reactions_mode", details.reactionsMode.name)
                put("encryption_mode", details.encryptionMode)
                put("delivery_devices", details.deliveryDevices)
                put("avatar_ref", GroupAvatarStore.storedSpec(details.groupId))
                put("epoch", details.epoch)
                put("owner_id", ownerId)
                put("join_approval_required", if (details.joinApprovalRequired) 1 else 0)
                put("recent_actions_public", if (details.recentActionsPublic) 1 else 0)
                put("protect_content", if (details.protectContent) 1 else 0)
                put("viewer_banned", if (details.viewerBanned) 1 else 0)
                put("hide_members", if (details.hideMembers) 1 else 0)
                put("recent_actions_revision", details.recentActionsRevision)
                put("hidden_chat_events_json", JSONArray(details.hiddenChatEvents.map { it.name }).toString())
                put("greeting_config_json", "{}")
                put("greeting_enabled", if (details.greetingEnabled) 1 else 0)
                put("updated_at", now)
            }
            db.insert("groups", SQLiteDatabase.CONFLICT_REPLACE, gCv)

            db.delete("group_greeting_entries", "group_id = ?", arrayOf(details.groupId))
            details.greetings.forEachIndexed { index, greeting ->
                val value = JSONObject().put("id", greeting.id).put("text", greeting.text)
                    .put("photoSpec", greeting.photoSpec).put("clientId", greeting.clientId)
                db.insert("group_greeting_entries", android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE,
                    ContentValues().apply {
                        put("group_id", details.groupId)
                        put("position", index)
                        put("entry_json", value.toString())
                    })
            }
            db.delete("group_members", "group_id = ?", arrayOf(details.groupId))
            details.members.forEach { m ->
                val mCv = ContentValues().apply {
                    put("group_id", details.groupId)
                    put("public_id", m.id)
                    put("display_name", m.name)
                    put("role", m.role.name)
                    put("custom_title", m.customTag.orEmpty())
                    put("tag_color", m.tagColor)
                    put("appointed_by", m.appointedBy)
                    put("hidden_from_roster", if (m.hiddenFromRoster) 1 else 0)
                    put("avatar_ref", m.avatarUri.orEmpty())
                    put("admin_rights_json", m.adminPermissions?.let(GroupRemoteApi::encodeAdminPermissions) ?: "{}")
                    put("restricted_rights_json", m.customPermissions?.let { GroupRemoteApi.encodePermissions(it) } ?: "{}")
                    put("joined_at", now)
                }
                db.insert("group_members", SQLiteDatabase.CONFLICT_REPLACE, mCv)
            }

            db.delete("group_invites", "group_id = ?", arrayOf(details.groupId))
            details.inviteLinks.forEach { inv ->
                val code = inv.url.substringAfterLast("/+").ifBlank { inv.id }
                val iCv = ContentValues().apply {
                    put("code", code)
                    put("group_id", details.groupId)
                    put("label", inv.label)
                    put("is_primary", if (inv.isPrimary) 1 else 0)
                    put("requires_approval", if (inv.requireApproval) 1 else 0)
                    put("max_uses", inv.usageLimit ?: 0)
                    put("uses", inv.usesCount)
                    put("expires_at", inv.expireSeconds ?: 0L)
                    put("revoked", if (inv.isRevoked) 1 else 0)
                    put("created_at", now)
                }
                db.insert("group_invites", SQLiteDatabase.CONFLICT_REPLACE, iCv)
            }
        }
    }

    fun upsertJoinedGroupFromServerSnapshot(group: GroupDetailsUi) {
        AnonGramGroupsDb.clearGroupDeletedTombstone(group.groupId)
        upsertFromServerSnapshot(group)
    }

    internal suspend fun refreshRosterVerification(context: Context, groupId: String): Boolean {
        val db = AnonGramGroupsDb.getDbOrNull() ?: return false
        appContext = context.applicationContext
        val snapshot = GroupRemoteApi.fetchGroupSnapshot(context, groupId).getOrNull() ?: return false
        if (snapshot.groupId != groupId || AnonGramGroupsDb.getDbOrNull() !== db) return false
        upsertFromServerSnapshot(snapshot)
        return true
    }

    @Synchronized
    override fun upsertFromServerSnapshot(group: GroupDetailsUi) {
        if (!AnonGramGroupsDb.isUnlocked() || AnonGramGroupsDb.isGroupDeletedTombstone(group.groupId)) return
        val roster = com.anongram.app.features.chats.group.crypto.GroupRosterTrust
        val previousEpoch = roster.head(group.groupId)?.epoch ?: 0
        val accepted = roster.accept(group)
        val current = _groupsFlow.value[group.groupId]
        if (current != null && (current.epoch > group.epoch ||
            current.recentActionsRevision > group.recentActionsRevision && group.recentActionsRevision > 0L)) return
        group.avatarSpecFromServer?.let { spec ->
            if (spec.isNotBlank()) GroupAvatarStore.loadFromDbSpec(group.groupId, spec)
            else if (!group.viewerBanned) GroupAvatarStore.clearGroup(group.groupId)
        }
        _groupsFlow.update { it + (group.groupId to group) }
        persistGroupToDb(group)
        val primarySpec = GroupAvatarStore.primarySpecFor(group.groupId).ifBlank { null }
        if (publishGroupChatMeta(group, primarySpec)) ChatsDbDao.notifyChatMetaUpdated()
        val ctx = appContext
        if (accepted && ctx != null && group.epoch > previousEpoch) {
            com.anongram.app.features.transfer.MultiDeviceChatSyncManager.retryGroupInbox(ctx)
        }
        if (!accepted && ctx != null && group.rosterCheckpoint != null && roster.hasTrustAnchor(ctx, group) &&
            pendingRosterHistory.add(group.groupId)
        ) {
            scope.launch {
                try {
                    if (roster.catchUp(ctx, group)) {
                        com.anongram.app.features.transfer.MultiDeviceChatSyncManager.retryGroupInbox(ctx)
                    }
                } finally {
                    pendingRosterHistory.remove(group.groupId)
                }
            }
        }
        if (group.moderatedMessageIds.isNotEmpty()) {
            val removed = group.moderatedMessageIds.filterNot { ChatsDbDao.isMessageDeletedTombstone(group.groupId, it) }
            removed.forEach { id ->
                ChatsDbDao.markMessageDeletedTombstone(group.groupId, id)
                ChatsDbDao.markMessageDeleted(id, expectedChatId = group.groupId)
            }
            if (removed.isNotEmpty()) ChatsDbDao.notifyChatUpdated(group.groupId)
        }
        if (ctx != null && (group.deliveryDevices != "MASTER_ONLY" || KeystoreVault(ctx).isMasterDevice())) {
            val cleared = ChatsDbDao.getChatClearedBefore(group.groupId)
            val notices = group.memberJoinEvents.mapNotNull { event ->
                val id = "group_join_${event.id}"
                if (event.createdAtSec * 1000L <= cleared || ChatsDbDao.isMessageDeletedTombstone(group.groupId, id)) return@mapNotNull null
                com.anongram.app.features.chats.messages.domain.ChatMessage(
                    id = id,
                    direction = com.anongram.app.features.chats.messages.domain.MessageDirection.INCOMING,
                    text = "",
                    epochMs = event.createdAtSec * 1000L,
                    status = com.anongram.app.features.chats.messages.domain.MessageStatus.READ,
                    senderId = event.actorId,
                    senderName = event.actorName,
                    isSystemEvent = true,
                    serviceAction = event.serviceAction,
                    serviceTargetName = event.displayName.takeIf { it.isNotBlank() }
                )
            }
            val welcomes = group.receivedGreetings.mapIndexedNotNull { index, greeting ->
                val id = "group_welcome_${greeting.id}_${greeting.joinedAtSec}"
                if (greeting.id <= 0 || greeting.joinedAtSec * 1000L <= cleared ||
                    ChatsDbDao.hasMessageInChat(group.groupId, id) ||
                    ChatsDbDao.isMessageDeletedTombstone(group.groupId, id)
                ) return@mapIndexedNotNull null
                com.anongram.app.features.chats.messages.domain.ChatMessage(
                    id = id,
                    direction = com.anongram.app.features.chats.messages.domain.MessageDirection.INCOMING,
                    text = greeting.text,
                    epochMs = greeting.joinedAtSec * 1000L + index + 1,
                    status = com.anongram.app.features.chats.messages.domain.MessageStatus.READ,
                    senderAvatarUri = greeting.photoSpec.takeIf { it.startsWith("img|") },
                    isSystemEvent = true,
                    serviceAction = "GROUP_GREETING"
                )
            }
            val incoming = notices + welcomes
            if (incoming.isNotEmpty()) {
                ChatsDbDao.upsertMessagesBatch(group.groupId, incoming)
                ChatsDbDao.notifyChatUpdated(group.groupId)
            }
        }
    }

    override fun ensureGroup(session: GroupChatSession, ownerName: String): GroupDetailsUi {
        _groupsFlow.value[session.id]?.let { return it }
        val cleanOwner = ownerName.ifBlank { "Вы" }
        val myId = appContext?.let { KeystoreVault(it).loadIdentity()?.publicId } ?: "self_owner"
        val owner = GroupMemberUi(id = myId, name = cleanOwner, role = GroupMemberRole.OWNER, isOnline = true)
        val created = GroupDetailsUi(
            groupId = session.id,
            title = session.title,
            description = session.description,
            groupType = if (session.isPublic) GroupType.PUBLIC else GroupType.PRIVATE,
            slowModeSeconds = session.slowModeSec,
            members = listOf(owner),
            inviteLinks = emptyList(),
            showAddMembersBanner = true
        )
        upsertFromServerSnapshot(created)
        return created
    }

    override fun createGroup(draft: GroupCreateDraft, ownerName: String): GroupChatSession {
        val id = UUID.randomUUID().toString().replace("-", "").take(32)
        val cleanTitle = draft.title.trim().ifBlank { "Новая группа" }
        val myId = appContext?.let { KeystoreVault(it).loadIdentity()?.publicId } ?: "self_owner"
        val owner = GroupMemberUi(id = myId, name = ownerName.ifBlank { "Вы" }, role = GroupMemberRole.OWNER, isOnline = true)
        val members = buildList {
            add(owner)
            draft.initialMembers
                .map { it.copy(id = it.id.removePrefix("dm_").lowercase(), role = GroupMemberRole.MEMBER) }
                .filter { it.id != owner.id && it.id.isNotBlank() }
                .forEach { add(it) }
            val existingIds = map { it.id }.toSet()
            draft.memberIds
                .map { it.removePrefix("dm_").lowercase() }
                .filter { it !in existingIds && it.isNotBlank() }
                .forEach { mid ->
                    add(GroupMemberUi(id = mid, name = "Участник ${mid.take(6)}", role = GroupMemberRole.MEMBER))
                }
        }
        val encryptionMode = if (members.size > 20) "SENDER_KEYS" else "PAIRWISE"
        val details = GroupDetailsUi(
            groupId = id,
            title = cleanTitle,
            selfDestruct = draft.selfDestruct,
            members = members,
            inviteLinks = emptyList(),
            showAddMembersBanner = true,
            encryptionMode = encryptionMode,
            epoch = 1
        )
        pendingCreateIds.add(id)
        upsertJoinedGroupFromServerSnapshot(details)
        draft.initialAvatar?.let { GroupAvatarStore.addAvatar(id, it, publish = false) }

        appContext?.let { ctx ->
            scope.launch {
                try {
                    GroupRemoteApi.createGroup(
                        context = ctx,
                        groupId = id,
                        title = cleanTitle,
                        description = "",
                        memberIds = members.filter { it.id != myId }.map { it.id },
                        permissionsJson = GroupRemoteApi.encodePermissions(details.permissions),
                        appearanceJson = GroupRemoteApi.encodeAppearance(details.appearance)
                    ).onSuccess { serverSnap ->
                        upsertFromServerSnapshot(serverSnap)
                        if (serverSnap.deliveryDevices == "LEGACY" &&
                            serverSnap.members.all { actual -> members.any { it.id == actual.id && it.role == actual.role } }
                        ) {
                            // The create action already authorized these members. Device passports and
                            // the server's live membership are checked again when signing the roster.
                            confirmGroupRoster(ctx, serverSnap, requireEntryCode = false)
                        }
                        draft.initialAvatar?.let { GroupAvatarStore.publishInitial(id, it) }
                        com.anongram.app.features.transfer.MultiDeviceChatSyncManager.sendGroupServiceEvent(
                            context = ctx,
                            groupId = id,
                            serviceAction = "GROUP_CREATED",
                            targetName = cleanTitle,
                            actorNameOverride = ownerName
                        )
                    }
                } finally {
                    pendingCreateIds.remove(id)
                }
            }
        } ?: pendingCreateIds.remove(id)

        val avatarUri = (draft.initialAvatar as? ProfileAvatar.Photo)?.uriString
            ?: (draft.initialAvatar as? ProfileAvatar.Video)?.uriString

        return GroupChatSession(
            id = id,
            title = cleanTitle,
            fingerprint = "GRP-" + id.takeLast(8).uppercase(),
            lastMessagePreview = "",
            lastMessageEpochMs = System.currentTimeMillis(),
            tier = ChatSecurityTier.POST_QUANTUM,
            avatarUri = avatarUri,
            memberCount = members.size,
            description = "",
            isPublic = false,
            slowModeSec = 0
        )
    }

    internal suspend fun confirmGroupRoster(
        context: Context,
        group: GroupDetailsUi,
        requireEntryCode: Boolean? = null,
        devices: String = group.deliveryDevices.takeUnless { it == "LEGACY" } ?: "ALL"
    ): Result<GroupDetailsUi> {
        val db = AnonGramGroupsDb.getDbOrNull()
            ?: return Result.failure(IllegalStateException("group_db_locked"))
        val roster = com.anongram.app.features.chats.group.crypto.GroupRosterTrust
        val candidate = roster.prepare(context, group, devices, requireEntryCode)
            ?: return Result.failure(IllegalStateException("group_owner_master_required"))
        val proof = roster.sign(context, candidate)
            ?: return Result.failure(IllegalStateException("group_owner_master_required"))
        return GroupRemoteApi.confirmRoster(context, group.groupId, proof).mapCatching { signed ->
            check(AnonGramGroupsDb.getDbOrNull() === db && roster.accept(signed, candidate.digest))
            if (requireEntryCode == true) roster.rememberVerifiedCode(group.groupId, candidate.body.optInt("codeEpoch"))
            upsertFromServerSnapshot(signed)
            com.anongram.app.features.transfer.MultiDeviceChatSyncManager.retryGroupInbox(context)
            signed
        }
    }

    suspend fun updateGroupEncryption(groupId: String, mode: String, devices: String): Result<GroupDetailsUi> {
        val ctx = appContext ?: return Result.failure(IllegalStateException("group_not_initialized"))
        return GroupRemoteApi.updateGroup(ctx, groupId, encryptionMode = mode, deliveryDevices = devices)
            .onSuccess { upsertFromServerSnapshot(it) }
    }

    override fun updateGroupInfo(groupId: String, title: String, description: String) {
        val prevTitle = _groupsFlow.value[groupId]?.title.orEmpty()
        val nextTitle = title.trim().ifBlank { prevTitle }
        update(groupId) { it.copy(title = nextTitle, description = description.trim()) }
        appContext?.let { ctx ->
            scope.launch {
                GroupRemoteApi.updateGroup(ctx, groupId, title = title, description = description)
                    .onSuccess {
                        upsertFromServerSnapshot(it)
                        if (nextTitle.isNotBlank() && nextTitle != prevTitle) {
                            com.anongram.app.features.transfer.MultiDeviceChatSyncManager.sendGroupServiceEvent(
                                context = ctx,
                                groupId = groupId,
                                serviceAction = "TITLE_CHANGED",
                                targetName = nextTitle
                            )
                        }
                    }
            }
        }
    }

    override fun updateGroupSettings(
        groupId: String,
        groupType: GroupType,
        publicHandle: String,
        historyVisibility: ChatHistoryVisibility,
        topicsEnabled: Boolean,
        reactionsMode: GroupReactionsMode,
        greetingEnabled: Boolean,
        protectContent: Boolean,
        joinApprovalRequired: Boolean?,
        applyToExistingLinks: Boolean,
        recentActionsPublic: Boolean?
    ) {
        update(groupId) {
            it.copy(
                groupType = groupType,
                publicHandle = publicHandle.trim(),
                historyVisibility = historyVisibility,
                topicsEnabled = topicsEnabled,
                reactionsMode = reactionsMode,
                greetingEnabled = greetingEnabled,
                protectContent = protectContent,
                joinApprovalRequired = joinApprovalRequired ?: it.joinApprovalRequired,
                recentActionsPublic = recentActionsPublic ?: it.recentActionsPublic
            )
        }
        appContext?.let { ctx ->
            scope.launch {
                GroupRemoteApi.updateGroup(
                    context = ctx,
                    groupId = groupId,
                    groupType = groupType,
                    publicHandle = publicHandle,
                    historyVisibility = historyVisibility,
                    reactionsMode = reactionsMode,
                    joinApprovalRequired = joinApprovalRequired,
                    applyToExistingLinks = if (joinApprovalRequired != null) applyToExistingLinks else null,
                    recentActionsPublic = recentActionsPublic,
                    protectContent = protectContent
                ).onSuccess { upsertFromServerSnapshot(it) }
            }
        }
    }

    override fun updateSelfDestruct(groupId: String, selfDestruct: SelfDestruct) {
        update(groupId) { it.copy(selfDestruct = selfDestruct) }
        appContext?.let { ctx ->
            scope.launch {
                GroupRemoteApi.updateGroup(ctx, groupId, autoDeleteSeconds = (selfDestruct.ms / 1000L).toInt())
                    .onSuccess { upsertFromServerSnapshot(it) }
            }
        }
    }

    override fun updatePermissions(groupId: String, permissions: GroupPermissionsUi, slowModeSeconds: Int) {
        update(groupId) { it.copy(permissions = permissions, slowModeSeconds = slowModeSeconds) }
        appContext?.let { ctx ->
            scope.launch {
                GroupRemoteApi.updateGroup(
                    ctx,
                    groupId,
                    permissionsJson = GroupRemoteApi.encodePermissions(permissions),
                    slowModeSeconds = slowModeSeconds
                ).onSuccess { upsertFromServerSnapshot(it) }
            }
        }
    }

    override suspend fun updateAppearance(groupId: String, appearance: GroupAppearanceUi): Result<Unit> {
        val ctx = appContext ?: return Result.failure(IllegalStateException("group_not_initialized"))
        return GroupRemoteApi.updateGroup(
            ctx,
            groupId,
            appearanceJson = GroupRemoteApi.encodeAppearance(appearance)
        ).map { snapshot -> upsertFromServerSnapshot(snapshot) }
    }

    suspend fun moderateGroupMessages(groupId: String, messageIds: List<String>): Result<Unit> {
        val ctx = appContext ?: return Result.failure(IllegalStateException("group_not_initialized"))
        val result = GroupRemoteApi.moderateMessages(ctx, groupId, messageIds)
        val confirmed = result.getOrNull() ?: GroupRemoteApi.fetchGroupSnapshot(ctx, groupId).getOrNull()
        if (confirmed == null || !confirmed.moderatedMessageIds.containsAll(messageIds)) {
            return Result.failure(result.exceptionOrNull() ?: IllegalStateException("group_moderation_not_confirmed"))
        }
        upsertFromServerSnapshot(confirmed)
        return Result.success(Unit)
    }

    override suspend fun updateGreeting(
        groupId: String,
        greeting: com.anongram.app.features.chats.group.domain.GroupGreetingUi
    ): Result<Unit> {
        val ctx = appContext ?: return Result.failure(IllegalStateException("group_not_initialized"))
        val result = GroupRemoteApi.updateGreeting(ctx, groupId, greeting)
        val confirmed = result.getOrNull() ?: GroupRemoteApi.fetchGroupSnapshot(ctx, groupId).getOrNull()
        val confirmedChange = confirmed?.let { snapshot ->
            val matching = snapshot.greetings.firstOrNull {
                if (greeting.id > 0) it.id == greeting.id else it.clientId == greeting.clientId
            }
            snapshot.canEditGreeting && if (greeting.text.isBlank() && greeting.photoSpec.isBlank()) {
                matching == null
            } else {
                matching != null && matching.text == greeting.text.trim() && matching.photoSpec == greeting.photoSpec
            }
        } == true
        if (confirmed == null || !confirmedChange) {
            confirmed?.let(::upsertFromServerSnapshot)
            return Result.failure(result.exceptionOrNull() ?: IllegalStateException("group_greeting_not_confirmed"))
        }
        upsertFromServerSnapshot(confirmed)
        return Result.success(Unit)
    }

    override suspend fun setChatEventVisibility(
        groupId: String,
        hidden: Set<com.anongram.app.features.chats.group.domain.GroupChatEventCategory>
    ): Result<Unit> {
        val ctx = appContext ?: return Result.failure(IllegalStateException("group_not_initialized"))
        return GroupRemoteApi.updateGroup(ctx, groupId, hiddenChatEvents = hidden)
            .map { upsertFromServerSnapshot(it) }
    }

    override suspend fun setRecentActionsAccess(groupId: String, allowAllMembers: Boolean): Result<Unit> {
        val ctx = appContext ?: return Result.failure(IllegalStateException("group_not_initialized"))
        return GroupRemoteApi.updateGroup(ctx, groupId, recentActionsPublic = allowAllMembers)
            .map { upsertFromServerSnapshot(it) }
    }

    suspend fun addMemberConfirmed(groupId: String, member: GroupMemberUi): Result<Unit> {
        val ctx = appContext ?: return Result.failure(IllegalStateException("group_not_initialized"))
        val target = member.id.removePrefix("dm_").removePrefix("p2p_").lowercase()
        return GroupRemoteApi.manageMember(ctx, groupId, "add", target).map { upsertFromServerSnapshot(it) }
    }

    override fun addMembers(groupId: String, members: List<GroupMemberUi>) {
        scope.launch { members.forEach { addMemberConfirmed(groupId, it) } }
    }

    override fun removeMember(groupId: String, memberId: String) {
        val removedName = _groupsFlow.value[groupId]?.members?.firstOrNull { it.id == memberId }?.name.orEmpty()
        appContext?.let { ctx ->
            scope.launch {
                GroupRemoteApi.manageMember(ctx, groupId, "remove", memberId)
                    .onSuccess {
                        upsertFromServerSnapshot(it)
                        com.anongram.app.features.transfer.MultiDeviceChatSyncManager.sendGroupServiceEvent(
                            context = ctx,
                            groupId = groupId,
                            serviceAction = "MEMBER_REMOVED",
                            targetName = removedName.ifBlank { memberId.take(8) }
                        )
                    }
            }
        }
    }

    override fun updateMemberRole(groupId: String, memberId: String, role: GroupMemberRole) {
        if (role == GroupMemberRole.OWNER) {
            transferOwnership(groupId, memberId)
            return
        }
        appContext?.let { ctx ->
            scope.launch {
                val action = if (role == GroupMemberRole.ADMIN) "promote" else "demote"
                GroupRemoteApi.manageMember(ctx, groupId, action, memberId, role = role)
                    .onSuccess { upsertFromServerSnapshot(it) }
            }
        }
    }

    override fun transferOwnership(groupId: String, newOwnerId: String) {
        update(groupId) { current ->
            if (current.members.none { it.id == newOwnerId }) return@update current
            current.copy(
                members = current.members.map { m ->
                    when {
                        m.id == newOwnerId -> m.copy(role = GroupMemberRole.OWNER)
                        m.role == GroupMemberRole.OWNER -> m.copy(role = GroupMemberRole.ADMIN)
                        else -> m
                    }
                }
            )
        }
        appContext?.let { ctx ->
            scope.launch {
                GroupRemoteApi.transferOwnership(ctx, groupId, newOwnerId)
                    .onSuccess { upsertFromServerSnapshot(it) }
            }
        }
    }

    override fun updateMemberTag(groupId: String, memberId: String, customTag: String?) {
        val cleanTag = customTag?.trim()?.take(16)?.takeIf { it.isNotEmpty() }
        update(groupId) { current ->
            current.copy(
                members = current.members.map { m ->
                    if (m.id == memberId) m.copy(customTag = cleanTag) else m
                }
            )
        }
        appContext?.let { ctx ->
            scope.launch {
                GroupRemoteApi.manageMember(ctx, groupId, "update", memberId, customTitle = cleanTag.orEmpty())
                    .onSuccess { upsertFromServerSnapshot(it) }
            }
        }
    }

    suspend fun saveAdminPermissions(
        groupId: String,
        memberId: String,
        permissions: GroupPermissionsUi?,
        tag: String?,
        tagColor: Int,
        promote: Boolean
    ): Result<Unit> {
        val ctx = appContext ?: return Result.failure(IllegalStateException("group_not_initialized"))
        return GroupRemoteApi.manageMember(
            context = ctx, groupId = groupId, action = if (promote) "promote" else "update",
            targetPublicId = memberId, customTitle = tag.orEmpty(), tagColor = tagColor,
            adminRightsJson = permissions?.let(GroupRemoteApi::encodeAdminPermissions)
        ).map { upsertFromServerSnapshot(it) }
    }

    suspend fun banMember(groupId: String, memberId: String): Result<Unit> =
        updateGroupBan(groupId, memberId, banned = true)

    suspend fun updateGroupBan(groupId: String, memberId: String, banned: Boolean): Result<Unit> {
        val ctx = appContext ?: return Result.failure(IllegalStateException("group_not_initialized"))
        return GroupRemoteApi.manageMember(ctx, groupId, if (banned) "ban" else "unban", memberId)
            .map { upsertFromServerSnapshot(it) }
    }

    suspend fun setMembersHidden(groupId: String, hidden: Boolean): Result<Unit> {
        val ctx = appContext ?: return Result.failure(IllegalStateException("group_not_initialized"))
        return GroupRemoteApi.updateGroup(ctx, groupId, hideMembers = hidden)
            .map { upsertFromServerSnapshot(it) }
    }

    suspend fun saveMemberRestrictions(
        groupId: String,
        memberId: String,
        permissions: GroupPermissionsUi?,
        tag: String?,
        tagColor: Int,
        canEditTag: Boolean
    ): Result<Unit> {
        val ctx = appContext ?: return Result.failure(IllegalStateException("group_not_initialized"))
        val rights = permissions?.let(GroupRemoteApi::encodePermissions) ?: "{}"
        return GroupRemoteApi.manageMember(
            ctx, groupId, "restrict", memberId,
            restrictedRightsJson = rights,
            customTitle = if (canEditTag) tag.orEmpty() else null,
            tagColor = tagColor.takeIf { canEditTag }
        ).map { upsertFromServerSnapshot(it) }
    }

    override fun updateMemberPermissionsAndTag(
        groupId: String,
        memberId: String,
        permissions: GroupPermissionsUi?,
        customTag: String?
    ) {
        val cleanTag = customTag?.trim()?.take(16)?.takeIf { it.isNotEmpty() }
        update(groupId) { current ->
            current.copy(
                members = current.members.map { m ->
                    if (m.id == memberId) {
                        m.copy(customTag = cleanTag, customPermissions = permissions)
                    } else m
                }
            )
        }
        appContext?.let { ctx ->
            scope.launch {
                val rightsJson = permissions?.let { GroupRemoteApi.encodePermissions(it) } ?: "{}"
                GroupRemoteApi.manageMember(
                    context = ctx,
                    groupId = groupId,
                    action = "restrict",
                    targetPublicId = memberId,
                    customTitle = cleanTag.orEmpty(),
                    restrictedRightsJson = rightsJson
                ).onSuccess { upsertFromServerSnapshot(it) }
            }
        }
    }

    private suspend fun showInviteError(context: Context) {
        val message = if (com.anongram.app.core.i18n.LanguageSettingsStore.language.value ==
            com.anongram.app.core.i18n.AppLanguage.EN)
            com.anongram.app.features.chats.group.i18n.GroupStringsEn.inviteNetworkError
        else com.anongram.app.features.chats.group.i18n.GroupStringsRu.inviteNetworkError
        kotlinx.coroutines.withContext(Dispatchers.Main) {
            android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    override fun createInviteLink(
        groupId: String,
        expireSeconds: Long?,
        usageLimit: Int?,
        requireApproval: Boolean,
        label: String
    ): GroupInviteLinkUi {
        val link = GroupInviteLinkUi(
            id = UUID.randomUUID().toString().take(8),
            url = "",
            label = label.trim(),
            isPrimary = false,
            expireSeconds = expireSeconds,
            usageLimit = usageLimit,
            requireApproval = requireApproval
        )
        appContext?.let { ctx ->
            scope.launch {
                GroupRemoteApi.createInvite(ctx, groupId, label.trim(), requireApproval, usageLimit, expireSeconds)
                    .onSuccess { upsertFromServerSnapshot(it) }
                    .onFailure { showInviteError(ctx) }
            }
        }
        return link
    }

    override fun resetPrimaryInviteLink(groupId: String): GroupInviteLinkUi {
        val newPrimary = GroupInviteLinkUi(
            id = "primary_${UUID.randomUUID().toString().take(6)}",
            url = "",
            label = "primary",
            isPrimary = true
        )
        appContext?.let { ctx ->
            scope.launch {
                GroupRemoteApi.createInvite(ctx, groupId, "primary", false, null, null, isPrimary = true)
                    .onSuccess { upsertFromServerSnapshot(it) }
                    .onFailure { showInviteError(ctx) }
            }
        }
        return newPrimary
    }

    override fun revokeInviteLink(groupId: String, linkId: String) {
        update(groupId) { current ->
            current.copy(
                inviteLinks = current.inviteLinks.map { l ->
                    if (l.id == linkId) l.copy(isRevoked = true) else l
                }
            )
        }
        appContext?.let { ctx ->
            scope.launch {
                GroupRemoteApi.revokeInvite(ctx, groupId, linkId)
                    .onSuccess { upsertFromServerSnapshot(it) }
            }
        }
    }

    override fun dismissAddMembersBanner(groupId: String) {
        update(groupId) { it.copy(showAddMembersBanner = false) }
    }

    override fun setMuted(groupId: String, muted: Boolean) {
        update(groupId) { it.copy(isMuted = muted) }
    }

    override fun addGroupAvatar(groupId: String, avatar: ProfileAvatar) {
        GroupAvatarStore.addAvatar(groupId, avatar)
    }

    override fun setPrimaryGroupAvatar(groupId: String, index: Int) {
        GroupAvatarStore.setPrimaryAvatar(groupId, index)
    }

    override fun removeGroupAvatar(groupId: String, index: Int) {
        GroupAvatarStore.removeAvatarAt(groupId, index)
    }

    private fun removeGroupLocallyPhysically(groupId: String) {
        _groupsFlow.update { it - groupId }
        GroupAvatarStore.clearGroup(groupId)
        com.anongram.app.features.chats.data.InMemoryChatListRepository.activeInstance?.removeSessionImmediately(groupId)
        AnonGramGroupsDb.deleteGroupPhysically(groupId)
        ChatsDbDao.deleteChatCompletely(groupId)
    }

    fun handleRemoteGroupDeleted(groupId: String) {
        AnonGramGroupsDb.markGroupDeletedTombstone(groupId, "REMOTE_DELETED")
        removeGroupLocallyPhysically(groupId)
    }

    override fun deleteOrLeaveGroup(groupId: String) {
        val current = _groupsFlow.value[groupId]
        val ctx = appContext ?: AnonGramEncryptedDb.getAppContextOrNull()
        val myId = ctx?.let { KeystoreVault(it).loadIdentity()?.publicId }?.trim()?.lowercase().orEmpty()
        val myRole = current?.members?.firstOrNull {
            it.id.trim().lowercase().removePrefix("dm_") == myId
        }?.role
        val isOwner = myRole == GroupMemberRole.OWNER
        if (!isOwner && ctx != null && current != null && myId.isNotBlank()) {
            com.anongram.app.features.transfer.MultiDeviceChatSyncManager.sendGroupServiceEvent(
                context = ctx,
                groupId = groupId,
                serviceAction = "MEMBER_LEFT",
                groupOverride = current,
                skipLocalInsert = true
            )
        }
        AnonGramGroupsDb.markGroupDeletedTombstone(groupId, if (isOwner) "OWNER" else "MEMBER")
        removeGroupLocallyPhysically(groupId)
        ctx?.let { context ->
            scope.launch {
                if (isOwner) {
                    GroupRemoteApi.deleteGroup(context, groupId)
                } else if (myId.isNotBlank()) {
                    kotlinx.coroutines.delay(250L)
                    GroupRemoteApi.manageMember(context, groupId, "leave", myId)
                } else {
                    GroupRemoteApi.deleteGroup(context, groupId)
                }
            }
        }
    }

    private fun update(groupId: String, transform: (GroupDetailsUi) -> GroupDetailsUi) {
        var updated: GroupDetailsUi? = null
        _groupsFlow.update { map ->
            val current = map[groupId] ?: return@update map
            val next = transform(current)
            updated = next
            map + (groupId to next)
        }
        updated?.let { persistGroupToDb(it) }
    }
}
