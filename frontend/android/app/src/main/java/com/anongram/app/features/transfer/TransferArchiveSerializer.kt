package com.anongram.app.features.transfer

import com.anongram.app.core.db.schema.chats.PersistedChatMeta
import com.anongram.app.features.auth.domain.repository.LinkedDeviceBundle
import com.anongram.app.features.chats.media.data.MediaVaultCategory
import com.anongram.app.features.chats.media.data.MediaVaultManager
import com.anongram.app.features.chats.messages.domain.ChatMessage
import com.anongram.app.features.chats.messages.domain.FileKind
import com.anongram.app.features.chats.messages.domain.LinkPreview
import com.anongram.app.features.chats.messages.domain.MessageAttachment
import com.anongram.app.features.chats.messages.domain.MessageDirection
import com.anongram.app.features.chats.messages.domain.MessageStatus
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Чистый JVM-совместимый сериализатор/шифровальщик для потокового E2EE-переноса:
 * - Полностью сохраняет все 11 вариантов [MessageAttachment], реакции, linkPreview и [MessageAttachment.Voice.isVoiceListened].
 * - Принудительно очищает `forwardedFrom = null` для гарантии 100% анонимности.
 * - Шифрует чанки истории и медиафайлов AES-256-GCM с индивидуальным random IV и доменно-привязанным AAD.
 */
object TransferArchiveSerializer {

    private const val VAULT_PREFIX = MediaVaultManager.VAULT_URI_PREFIX
    private val secureRandom = SecureRandom()

    fun generateStreamKeyB64(): String {
        val key = ByteArray(32).also { secureRandom.nextBytes(it) }
        return Base64.getEncoder().encodeToString(key)
    }

    fun encryptStreamChunk(
        streamKeyB64: String,
        sessionId: String,
        seq: Long,
        kind: String,
        plaintext: ByteArray
    ): String {
        val keyBytes = Base64.getDecoder().decode(streamKeyB64)
        require(keyBytes.size == 32) { "Stream key must be 32 bytes" }
        val iv = ByteArray(12).also { secureRandom.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD("anongram/stream/v1:$sessionId:$seq:$kind".toByteArray(StandardCharsets.UTF_8))
        val ct = cipher.doFinal(plaintext)
        keyBytes.fill(0)

        val framed = ByteArray(12 + ct.size)
        System.arraycopy(iv, 0, framed, 0, 12)
        System.arraycopy(ct, 0, framed, 12, ct.size)
        return Base64.getEncoder().encodeToString(framed)
    }

    fun decryptStreamChunk(
        streamKeyB64: String,
        sessionId: String,
        seq: Long,
        kind: String,
        encryptedB64: String
    ): ByteArray {
        val raw = Base64.getDecoder().decode(encryptedB64)
        require(raw.size > 16) { "Corrupt encrypted chunk" }
        val iv = raw.copyOfRange(0, 12)
        val ct = raw.copyOfRange(12, raw.size)
        val keyBytes = Base64.getDecoder().decode(streamKeyB64)
        require(keyBytes.size == 32) { "Stream key must be 32 bytes" }
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
            cipher.updateAAD("anongram/stream/v1:$sessionId:$seq:$kind".toByteArray(StandardCharsets.UTF_8))
            cipher.doFinal(ct)
        } finally {
            keyBytes.fill(0)
        }
    }

    fun serializeBootstrap(archive: TransferBootstrapArchive): String {
        val root = linkedMapOf<String, Any?>(
            "version" to archive.version,
            "credentials" to linkedMapOf(
                "publicId" to archive.bundle.publicId,
                "masterVkHex" to archive.bundle.masterVkHex,
                "pqMasterVkHex" to archive.bundle.pqMasterVkHex,
                "mldsaVkBase64" to archive.bundle.mldsaVkBase64,
                "handle" to archive.bundle.handle,
                "nickname" to archive.bundle.nickname,
                "deviceIdHex" to archive.bundle.deviceIdHex,
                "deviceSeedHex" to archive.bundle.deviceSeedHex,
                "avatarUri" to archive.bundle.avatarUri
            ),
            "profile" to linkedMapOf(
                "displayName" to archive.displayName,
                "bio" to archive.bio,
                "birthday" to archive.birthday,
                "avatarsJson" to archive.profileAvatarsJson
            ),
            "stream" to linkedMapOf(
                "keyB64" to archive.streamKeyB64,
                "expectedChunks" to archive.expectedStreamChunks
            ),
            "archiveSettings" to linkedMapOf(
                "keepChatsArchived" to archive.keepChatsArchived,
                "autoArchiveUnknown" to archive.autoArchiveUnknown
            ),
            "blockedPeerIds" to archive.blockedPeerIds,
            "pinnedMessagesByChat" to archive.pinnedMessagesByChat,
            "contacts" to archive.contacts.map { c ->
                linkedMapOf(
                    "userId" to c.userId,
                    "displayName" to c.displayName,
                    "username" to c.username,
                    "bio" to c.bio,
                    "publicKey" to c.publicKey,
                    "isBlocked" to c.isBlocked
                )
            },
            "chatSkeletons" to archive.chatSkeletons.map(::serializeMeta),
            "chats" to archive.inlineChats.map { chat ->
                linkedMapOf(
                    "chatId" to chat.meta.chatId,
                    "title" to chat.meta.title,
                    "chatType" to chat.meta.chatType,
                    "fingerprint" to chat.meta.fingerprint,
                    "lastPreview" to chat.meta.lastPreview,
                    "lastTs" to chat.meta.lastTs,
                    "unreadCount" to chat.meta.unreadCount,
                    "isPinned" to chat.meta.isPinned,
                    "isArchived" to chat.meta.isArchived,
                    "mutedUntilMs" to chat.meta.mutedUntilMs,
                    "messages" to chat.messages.map { serializeMessage(it, includeSavedOrigin = chat.meta.chatId == "0") }
                )
            }
        )
        return TransferJson.stringify(root)
    }

    @Suppress("UNCHECKED_CAST")
    fun deserializeBootstrap(raw: String): TransferBootstrapArchive {
        val root = TransferJson.parseObject(raw)
        val cred = root["credentials"] as? Map<String, Any?> ?: error("Missing credentials")
        val profile = root["profile"] as? Map<String, Any?>
        val stream = root["stream"] as? Map<String, Any?>
        val bundle = LinkedDeviceBundle(
            publicId = cred["publicId"] as String,
            masterVkHex = cred["masterVkHex"] as String,
            pqMasterVkHex = (cred["pqMasterVkHex"] as? String)?.ifBlank { null },
            mldsaVkBase64 = (cred["mldsaVkBase64"] as? String)?.ifBlank { null },
            handle = (cred["handle"] as? String)?.ifBlank { null },
            nickname = (cred["nickname"] as? String)?.ifBlank { null } ?: "AnonUser",
            deviceIdHex = cred["deviceIdHex"] as String,
            deviceSeedHex = cred["deviceSeedHex"] as String,
            avatarUri = (cred["avatarUri"] as? String)?.ifBlank { null }
        )

        val contactsList = root["contacts"] as? List<Any?> ?: emptyList()
        val contacts = contactsList.mapNotNull { item ->
            val o = item as? Map<String, Any?> ?: return@mapNotNull null
            TransferContactEntry(
                userId = (o["userId"] as? String).orEmpty(),
                displayName = (o["displayName"] as? String).orEmpty(),
                username = (o["username"] as? String).orEmpty(),
                bio = (o["bio"] as? String).orEmpty(),
                publicKey = (o["publicKey"] as? String).orEmpty(),
                isBlocked = (o["isBlocked"] as? Boolean) ?: false
            )
        }

        val skeletonList = (root["chatSkeletons"] as? List<Any?> ?: emptyList()).mapNotNull { item ->
            (item as? Map<String, Any?>)?.let(::deserializeMeta)
        }

        val inlineList = (root["chats"] as? List<Any?> ?: emptyList()).mapNotNull { item ->
            val o = item as? Map<String, Any?> ?: return@mapNotNull null
            val meta = deserializeMeta(o) ?: return@mapNotNull null
            val msgs = (o["messages"] as? List<Any?> ?: emptyList()).mapNotNull { m ->
                (m as? Map<String, Any?>)?.let { deserializeMessage(it, includeSavedOrigin = meta.chatId == "0") }
            }
            TransferChatBundle(meta = meta, messages = msgs)
        }

        val archiveSettings = root["archiveSettings"] as? Map<String, Any?>
        val blockedPeerIds = (root["blockedPeerIds"] as? List<Any?> ?: emptyList())
            .mapNotNull { (it as? String)?.trim()?.takeIf(String::isNotEmpty) }
        val pinnedMapRaw = root["pinnedMessagesByChat"] as? Map<String, Any?> ?: emptyMap()
        val pinnedMessagesByChat = pinnedMapRaw.entries.mapNotNull { (cid, listRaw) ->
            val cleanCid = cid.trim()
            val arr = (listRaw as? List<Any?>)?.mapNotNull { (it as? String)?.trim()?.takeIf(String::isNotEmpty) }.orEmpty()
            if (cleanCid.isNotEmpty() && arr.isNotEmpty()) cleanCid to arr else null
        }.toMap()

        return TransferBootstrapArchive(
            version = (root["version"] as? Number)?.toInt() ?: 1,
            bundle = bundle,
            displayName = (profile?.get("displayName") as? String)?.ifBlank { null } ?: bundle.nickname,
            bio = (profile?.get("bio") as? String).orEmpty(),
            birthday = (profile?.get("birthday") as? String).orEmpty(),
            profileAvatarsJson = (profile?.get("avatarsJson") as? String).orEmpty(),
            contacts = contacts,
            chatSkeletons = skeletonList,
            inlineChats = inlineList,
            streamKeyB64 = (stream?.get("keyB64") as? String).orEmpty(),
            expectedStreamChunks = (stream?.get("expectedChunks") as? Number)?.toInt() ?: 0,
            keepChatsArchived = (archiveSettings?.get("keepChatsArchived") as? Boolean) ?: false,
            autoArchiveUnknown = (archiveSettings?.get("autoArchiveUnknown") as? Boolean) ?: false,
            blockedPeerIds = blockedPeerIds,
            pinnedMessagesByChat = pinnedMessagesByChat
        )
    }

    fun serializeChatBatchPayload(chatId: String, isLastForChat: Boolean, messages: List<ChatMessage>): ByteArray {
        val obj = linkedMapOf<String, Any?>(
            "chatId" to chatId,
            "isLastForChat" to isLastForChat,
            "messages" to messages.map { serializeMessage(it, includeSavedOrigin = chatId == "0") }
        )
        return TransferJson.stringify(obj).toByteArray(StandardCharsets.UTF_8)
    }

    @Suppress("UNCHECKED_CAST")
    fun deserializeChatBatchPayload(bytes: ByteArray): Triple<String, Boolean, List<ChatMessage>> {
        val root = TransferJson.parseObject(String(bytes, StandardCharsets.UTF_8))
        val chatId = (root["chatId"] as? String).orEmpty()
        val isLast = (root["isLastForChat"] as? Boolean) ?: false
        val msgs = (root["messages"] as? List<Any?> ?: emptyList()).mapNotNull { m ->
            (m as? Map<String, Any?>)?.let { deserializeMessage(it, includeSavedOrigin = chatId == "0") }
        }
        return Triple(chatId, isLast, msgs)
    }

    fun serializeMediaPartPayload(
        fileId: String,
        chatId: String,
        category: MediaVaultCategory,
        mimeType: String,
        durationMs: Long,
        partIndex: Int,
        totalParts: Int,
        data: ByteArray
    ): ByteArray {
        val obj = linkedMapOf<String, Any?>(
            "fileId" to fileId,
            "chatId" to chatId,
            "category" to category.folderName,
            "mimeType" to mimeType,
            "durationMs" to durationMs,
            "partIndex" to partIndex,
            "totalParts" to totalParts,
            "dataB64" to Base64.getEncoder().encodeToString(data)
        )
        return TransferJson.stringify(obj).toByteArray(StandardCharsets.UTF_8)
    }

    data class MediaPartDecoded(
        val fileId: String,
        val chatId: String,
        val category: MediaVaultCategory,
        val mimeType: String,
        val durationMs: Long,
        val partIndex: Int,
        val totalParts: Int,
        val data: ByteArray
    )

    fun deserializeMediaPartPayload(bytes: ByteArray): MediaPartDecoded {
        val root = TransferJson.parseObject(String(bytes, StandardCharsets.UTF_8))
        val catFolder = (root["category"] as? String).orEmpty()
        val category = MediaVaultCategory.entries.firstOrNull { it.folderName == catFolder }
            ?: MediaVaultCategory.FILES
        return MediaPartDecoded(
            fileId = (root["fileId"] as? String).orEmpty(),
            chatId = (root["chatId"] as? String).orEmpty(),
            category = category,
            mimeType = (root["mimeType"] as? String).orEmpty().ifBlank { "application/octet-stream" },
            durationMs = (root["durationMs"] as? Number)?.toLong() ?: 0L,
            partIndex = (root["partIndex"] as? Number)?.toInt() ?: 0,
            totalParts = (root["totalParts"] as? Number)?.toInt() ?: 1,
            data = Base64.getDecoder().decode((root["dataB64"] as? String).orEmpty())
        )
    }

    fun collectVaultFileIdsFromMessages(messages: List<ChatMessage>): Set<String> {
        val out = linkedSetOf<String>()
        fun addUri(uri: String?) {
            if (!uri.isNullOrBlank() && uri.startsWith(VAULT_PREFIX)) {
                val id = uri.removePrefix(VAULT_PREFIX).substringBefore("?")
                if (id.isNotBlank()) out += id
            }
        }
        for (msg in messages) {
            when (val att = msg.attachment) {
                is MessageAttachment.Photo -> {
                    addUri(att.uri)
                    addUri(att.coverUri)
                }
                is MessageAttachment.MediaAlbum -> att.items.forEach { item ->
                    addUri(item.uri)
                    addUri(item.coverUri)
                }
                is MessageAttachment.File -> addUri(att.uri)
                is MessageAttachment.FileGroup -> att.items.forEach { addUri(it.uri) }
                is MessageAttachment.Music -> addUri(att.uri)
                is MessageAttachment.MusicGroup -> att.items.forEach { addUri(it.uri) }
                is MessageAttachment.Voice -> addUri(att.uri)
                is MessageAttachment.VideoCircle -> addUri(att.uri)
                else -> Unit
            }
        }
        return out
    }

    fun collectVaultFileIdsFromText(raw: String): Set<String> {
        if (raw.isBlank()) return emptySet()
        val regex = Regex("""content://com\.anongram\.app\.vault/([a-zA-Z0-9._-]+)""")
        return regex.findAll(raw).map { it.groupValues[1] }.toSet()
    }

    private fun serializeMeta(meta: PersistedChatMeta): Map<String, Any?> = linkedMapOf(
        "chatId" to meta.chatId,
        "title" to meta.title,
        "chatType" to meta.chatType,
        "avatarUri" to portableAvatar(meta.avatarUri),
        "fingerprint" to meta.fingerprint,
        "lastPreview" to meta.lastPreview,
        "lastTs" to meta.lastTs,
        "unreadCount" to meta.unreadCount,
        "isPinned" to meta.isPinned,
        "isArchived" to meta.isArchived,
        "mutedUntilMs" to meta.mutedUntilMs
    )

    private fun deserializeMeta(o: Map<String, Any?>): PersistedChatMeta? {
        val cid = (o["chatId"] as? String).orEmpty()
        if (cid.isBlank()) return null
        return PersistedChatMeta(
            chatId = cid,
            title = (o["title"] as? String).orEmpty(),
            avatarUri = portableAvatar(o["avatarUri"] as? String),
            chatType = (o["chatType"] as? String).orEmpty().ifBlank { "direct" },
            fingerprint = (o["fingerprint"] as? String).orEmpty(),
            lastPreview = (o["lastPreview"] as? String).orEmpty(),
            lastTs = (o["lastTs"] as? Number)?.toLong() ?: 0L,
            unreadCount = (o["unreadCount"] as? Number)?.toInt() ?: 0,
            isPinned = (o["isPinned"] as? Boolean) ?: false,
            isArchived = (o["isArchived"] as? Boolean) ?: false,
            mutedUntilMs = (o["mutedUntilMs"] as? Number)?.toLong(),
            isDeleted = false
        )
    }

    // A content:// or vault URI refers to storage on the source device only.
    internal fun portableAvatar(raw: String?): String? =
        raw?.takeIf { it.startsWith("img|") || it.startsWith("emoji|") }

    fun serializeMessage(rawMsg: ChatMessage): Map<String, Any?> = serializeMessage(rawMsg, false)

    fun serializeMessage(rawMsg: ChatMessage, includeSavedOrigin: Boolean): Map<String, Any?> {
        // Абсолютная анонимность: forwardedFrom всегда null
        val msg = rawMsg.copy(forwardedFrom = null)
        return linkedMapOf<String, Any?>(
            "id" to msg.id,
            "direction" to msg.direction.name,
            "text" to msg.text,
            "epochMs" to msg.epochMs,
            "status" to msg.status.name,
            "replyToId" to msg.replyToId,
            "replyToSubIndex" to msg.replyToSubIndex,
            "senderId" to msg.senderId,
            "senderName" to msg.senderName,
            "senderAvatarUri" to portableAvatar(msg.senderAvatarUri),
            "isSystemEvent" to msg.isSystemEvent,
            "serviceAction" to msg.serviceAction,
            "serviceTargetName" to msg.serviceTargetName,
            "isEdited" to msg.isEdited,
            "isUnread" to msg.isUnread,
            "forwardedFrom" to null,
            "savedOrigin" to msg.savedOrigin?.takeIf { includeSavedOrigin }?.let { origin ->
                linkedMapOf("v" to 1, "chatId" to origin.chatId, "messageId" to origin.messageId,
                    "chatTitle" to origin.chatTitle, "authorId" to origin.authorId,
                    "authorName" to origin.authorName, "wasMine" to origin.wasMine, "subIndex" to origin.subIndex,
                    "authorAvatarSpec" to portableAvatar(origin.authorAvatarSpec), "chatAvatarSpec" to portableAvatar(origin.chatAvatarSpec))
            },
            "savedUpdatedAt" to msg.savedUpdatedAt.takeIf { includeSavedOrigin },
            "savedUpdateId" to msg.savedUpdateId.takeIf { includeSavedOrigin },
            "savedTags" to msg.savedTags.takeIf { includeSavedOrigin && it.isNotEmpty() }?.toList(),
            "myReaction" to msg.myReaction,
            "reactions" to msg.reactions.takeIf { it.isNotEmpty() },
            "linkPreview" to msg.linkPreview?.let { lp ->
                linkedMapOf(
                    "url" to lp.url,
                    "domain" to lp.domain,
                    "title" to lp.title,
                    "description" to lp.description
                )
            },
            "attachment" to msg.attachment?.let(::serializeAttachment)
        )
    }

    @Suppress("UNCHECKED_CAST")
    fun deserializeMessage(m: Map<String, Any?>): ChatMessage? = deserializeMessage(m, false)

    fun deserializeMessage(m: Map<String, Any?>, includeSavedOrigin: Boolean): ChatMessage? {
        val mid = (m["id"] as? String).orEmpty()
        if (mid.isBlank()) return null
        val dir = runCatching { MessageDirection.valueOf((m["direction"] as? String).orEmpty()) }
            .getOrDefault(MessageDirection.INCOMING)
        val rawStatus = runCatching { MessageStatus.valueOf((m["status"] as? String).orEmpty()) }
            .getOrDefault(MessageStatus.READ)
        val status = if (dir == MessageDirection.OUTGOING &&
            (rawStatus == MessageStatus.SENDING || rawStatus == MessageStatus.FAILED)
        ) {
            MessageStatus.SENT
        } else {
            rawStatus
        }
        val reactions = (m["reactions"] as? Map<String, Any?>)?.entries?.associate { (k, v) ->
            k to ((v as? Number)?.toInt() ?: 1)
        }.orEmpty()
        val lpMap = m["linkPreview"] as? Map<String, Any?>
        val lp = lpMap?.let {
            LinkPreview(
                url = (it["url"] as? String).orEmpty(),
                domain = (it["domain"] as? String).orEmpty(),
                title = (it["title"] as? String).orEmpty(),
                description = (it["description"] as? String).orEmpty()
            )
        }
        val att = (m["attachment"] as? Map<String, Any?>)?.let(::deserializeAttachment)
        return ChatMessage(
            id = mid,
            direction = dir,
            text = (m["text"] as? String).orEmpty(),
            epochMs = (m["epochMs"] as? Number)?.toLong() ?: System.currentTimeMillis(),
            status = status,
            replyToId = (m["replyToId"] as? String)?.ifBlank { null },
            replyToSubIndex = (m["replyToSubIndex"] as? Number)?.toInt(),
            senderId = m["senderId"] as? String,
            senderName = m["senderName"] as? String,
            senderAvatarUri = portableAvatar(m["senderAvatarUri"] as? String),
            isSystemEvent = m["isSystemEvent"] == true,
            serviceAction = m["serviceAction"] as? String,
            serviceTargetName = m["serviceTargetName"] as? String,
            isEdited = (m["isEdited"] as? Boolean) ?: false,
            isUnread = (m["isUnread"] as? Boolean) ?: false,
            forwardedFrom = null,
            attachment = att,
            linkPreview = lp,
            reactions = reactions,
            myReaction = (m["myReaction"] as? String)?.ifBlank { null },
            savedUpdatedAt = if (includeSavedOrigin) (m["savedUpdatedAt"] as? Number)?.toLong() ?: 0L else 0L,
            savedUpdateId = if (includeSavedOrigin) (m["savedUpdateId"] as? String).orEmpty() else "",
            savedTags = if (includeSavedOrigin) (m["savedTags"] as? List<*>)?.filterIsInstance<String>()?.toSet().orEmpty() else emptySet(),
            savedOrigin = (m["savedOrigin"] as? Map<*, *>)?.takeIf { includeSavedOrigin && (it["v"] as? Number)?.toInt() == 1 }?.let {
                val cid = it["chatId"] as? String ?: return@let null
                val mid = it["messageId"] as? String ?: return@let null
                if (cid.isBlank() || cid == "0" || mid.isBlank()) return@let null
                com.anongram.app.features.chats.saved.domain.SavedOrigin(cid, mid,
                    (it["chatTitle"] as? String).orEmpty(), it["authorId"] as? String,
                    it["authorName"] as? String, it["wasMine"] == true, (it["subIndex"] as? Number)?.toInt(),
                    portableAvatar(it["authorAvatarSpec"] as? String), portableAvatar(it["chatAvatarSpec"] as? String))
            }
        )
    }

    private fun serializeAttachment(att: MessageAttachment): Map<String, Any?> = when (att) {
        is MessageAttachment.Photo -> linkedMapOf(
            "type" to "photo",
            "label" to att.label,
            "colorSeed" to att.colorSeed,
            "isVideo" to att.isVideo,
            "uri" to att.uri,
            "hasSpoiler" to att.hasSpoiler,
            "coverUri" to att.coverUri,
            "isHd" to att.isHd
        )
        is MessageAttachment.MediaAlbum -> linkedMapOf(
            "type" to "album",
            "hasSpoiler" to att.hasSpoiler,
            "items" to att.items.map { item ->
                linkedMapOf(
                    "uri" to item.uri,
                    "isVideo" to item.isVideo,
                    "hasSpoiler" to item.hasSpoiler,
                    "coverUri" to item.coverUri,
                    "isHd" to item.isHd
                )
            }
        )
        is MessageAttachment.File -> serializeFile(att)
        is MessageAttachment.FileGroup -> linkedMapOf(
            "type" to "file_group",
            "items" to att.items.map(::serializeFile)
        )
        is MessageAttachment.Music -> serializeMusic(att)
        is MessageAttachment.MusicGroup -> linkedMapOf(
            "type" to "music_group",
            "items" to att.items.map(::serializeMusic)
        )
        is MessageAttachment.Voice -> linkedMapOf(
            "type" to "voice",
            "durationLabel" to att.durationLabel,
            "waveform" to att.waveform,
            "uri" to att.uri,
            "isVoiceListened" to att.isVoiceListened
        )
        is MessageAttachment.VideoCircle -> linkedMapOf(
            "type" to "video_circle",
            "durationLabel" to att.durationLabel,
            "colorSeed" to att.colorSeed,
            "uri" to att.uri
        )
        is MessageAttachment.Contact -> linkedMapOf(
            "type" to "contact",
            "name" to att.name,
            "phone" to att.phone,
            "fingerprint" to att.fingerprint,
            "isSasVerified" to att.isSasVerified
        )
        is MessageAttachment.Geo -> linkedMapOf(
            "type" to "geo",
            "address" to att.address,
            "lat" to att.lat,
            "lon" to att.lon
        )
        is MessageAttachment.Sticker -> linkedMapOf(
            "type" to "sticker",
            "symbol" to att.symbol,
            "colorSeed" to att.colorSeed
        )
    }

    private fun serializeFile(f: MessageAttachment.File): Map<String, Any?> = linkedMapOf(
        "type" to "file",
        "name" to f.name,
        "sizeLabel" to f.sizeLabel,
        "kind" to f.kind.name,
        "uri" to f.uri,
        "isHd" to f.isHd
    )

    private fun serializeMusic(m: MessageAttachment.Music): Map<String, Any?> = linkedMapOf(
        "type" to "music",
        "title" to m.title,
        "artist" to m.artist,
        "durationLabel" to m.durationLabel,
        "colorSeed" to m.colorSeed,
        "uri" to m.uri,
        "sizeLabel" to m.sizeLabel
    )

    @Suppress("UNCHECKED_CAST")
    private fun deserializeAttachment(o: Map<String, Any?>): MessageAttachment? = when (o["type"] as? String) {
        "photo" -> MessageAttachment.Photo(
            label = (o["label"] as? String).orEmpty(),
            colorSeed = (o["colorSeed"] as? Number)?.toInt() ?: 0,
            isVideo = (o["isVideo"] as? Boolean) ?: false,
            uri = (o["uri"] as? String)?.ifBlank { null },
            hasSpoiler = (o["hasSpoiler"] as? Boolean) ?: false,
            coverUri = (o["coverUri"] as? String)?.ifBlank { null },
            isHd = (o["isHd"] as? Boolean) ?: false
        )
        "album" -> {
            val items = (o["items"] as? List<Any?> ?: emptyList()).mapNotNull { rawItem ->
                val item = rawItem as? Map<String, Any?> ?: return@mapNotNull null
                MessageAttachment.AlbumMediaItem(
                    uri = (item["uri"] as? String).orEmpty(),
                    isVideo = (item["isVideo"] as? Boolean) ?: false,
                    hasSpoiler = (item["hasSpoiler"] as? Boolean) ?: false,
                    coverUri = (item["coverUri"] as? String)?.ifBlank { null },
                    isHd = (item["isHd"] as? Boolean) ?: false
                )
            }
            MessageAttachment.MediaAlbum(
                items = items,
                hasSpoiler = (o["hasSpoiler"] as? Boolean) ?: false
            )
        }
        "file" -> deserializeFile(o)
        "file_group" -> MessageAttachment.FileGroup(
            (o["items"] as? List<Any?> ?: emptyList()).mapNotNull {
                (it as? Map<String, Any?>)?.let(::deserializeFile)
            }
        )
        "music" -> deserializeMusic(o)
        "music_group" -> MessageAttachment.MusicGroup(
            (o["items"] as? List<Any?> ?: emptyList()).mapNotNull {
                (it as? Map<String, Any?>)?.let(::deserializeMusic)
            }
        )
        "voice" -> {
            val wave = (o["waveform"] as? List<Any?> ?: emptyList()).map { (it as? Number)?.toInt() ?: 6 }
            MessageAttachment.Voice(
                durationLabel = (o["durationLabel"] as? String).orEmpty().ifBlank { "0:05" },
                waveform = wave,
                uri = (o["uri"] as? String)?.ifBlank { null },
                isVoiceListened = (o["isVoiceListened"] as? Boolean) ?: false
            )
        }
        "video_circle" -> MessageAttachment.VideoCircle(
            durationLabel = (o["durationLabel"] as? String).orEmpty().ifBlank { "0:05" },
            colorSeed = (o["colorSeed"] as? Number)?.toInt() ?: 0,
            uri = (o["uri"] as? String)?.ifBlank { null }
        )
        "contact" -> MessageAttachment.Contact(
            name = (o["name"] as? String).orEmpty(),
            phone = (o["phone"] as? String).orEmpty(),
            fingerprint = (o["fingerprint"] as? String).orEmpty(),
            isSasVerified = (o["isSasVerified"] as? Boolean) ?: false
        )
        "geo" -> MessageAttachment.Geo(
            address = (o["address"] as? String).orEmpty(),
            lat = (o["lat"] as? Number)?.toDouble() ?: 0.0,
            lon = (o["lon"] as? Number)?.toDouble() ?: 0.0
        )
        "sticker" -> MessageAttachment.Sticker(
            symbol = (o["symbol"] as? String).orEmpty(),
            colorSeed = (o["colorSeed"] as? Number)?.toInt() ?: 0
        )
        else -> null
    }

    private fun deserializeFile(o: Map<String, Any?>) = MessageAttachment.File(
        name = (o["name"] as? String).orEmpty(),
        sizeLabel = (o["sizeLabel"] as? String).orEmpty(),
        kind = FileKind.entries.firstOrNull { it.name == (o["kind"] as? String) } ?: FileKind.UNKNOWN,
        uri = (o["uri"] as? String)?.ifBlank { null },
        isHd = (o["isHd"] as? Boolean) ?: false
    )

    private fun deserializeMusic(o: Map<String, Any?>) = MessageAttachment.Music(
        title = (o["title"] as? String).orEmpty(),
        artist = (o["artist"] as? String).orEmpty(),
        durationLabel = (o["durationLabel"] as? String).orEmpty(),
        colorSeed = (o["colorSeed"] as? Number)?.toInt() ?: 0,
        uri = (o["uri"] as? String)?.ifBlank { null },
        sizeLabel = (o["sizeLabel"] as? String).orEmpty().ifBlank { "3.7 MB" }
    )
}
