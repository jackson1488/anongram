package com.anongram.app.features.profile.avatar

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Base64
import androidx.compose.ui.graphics.Color
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.core.SecureKvDao
import com.anongram.app.features.chats.media.data.MediaVaultCategory
import com.anongram.app.features.chats.media.data.MediaVaultManager
import com.anongram.app.features.transfer.MultiDeviceChatSyncManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

const val MAX_PROFILE_VIDEO_MS = 20_000L

/**
 * Активный аватар собственного профиля (фото, видео до 20с, эмодзи или монограмма).
 */
sealed interface ProfileAvatar {
    data object None : ProfileAvatar

    data class Photo(
        val uriString: String,
        val zoom: Float = 1f,
        val panX: Float = 0f,
        val panY: Float = 0f,
        val rotationDegrees: Int = 0,
        val mirrorHorizontal: Boolean = false
    ) : ProfileAvatar {
        val uri: Uri get() = Uri.parse(uriString)
    }

    data class Video(
        val uriString: String,
        val trimStartMs: Long = 0L,
        val trimEndMs: Long = MAX_PROFILE_VIDEO_MS,
        val thumbnailFrameMs: Long = 0L,
        val zoom: Float = 1f,
        val panX: Float = 0f,
        val panY: Float = 0f,
        val rotationDegrees: Int = 0,
        val mirrorHorizontal: Boolean = false
    ) : ProfileAvatar {
        val uri: Uri get() = Uri.parse(uriString)
    }

    data class Emoji(
        val emoji: String,
        val bgStartArgb: Long,
        val bgEndArgb: Long
    ) : ProfileAvatar {
        val bgStart: Color get() = Color(bgStartArgb.toInt())
        val bgEnd: Color get() = Color(bgEndArgb.toInt())
    }
}

object ProfileAvatarStore {
    private const val PREFS = "anongram_profile_avatar"
    private const val KEY_AVATARS_JSON = "avatars_json"
    private const val KEY_TYPE = "type"
    private const val KEY_URI = "uri"
    private const val KEY_ZOOM = "zoom"
    private const val KEY_PAN_X = "pan_x"
    private const val KEY_PAN_Y = "pan_y"
    private const val KEY_ROT = "rot"
    private const val KEY_MIRROR = "mirror"
    private const val KEY_TRIM_START = "trim_start"
    private const val KEY_TRIM_END = "trim_end"
    private const val KEY_THUMB_MS = "thumb_ms"
    private const val KEY_EMOJI = "emoji"
    private const val KEY_BG_START = "bg_start"
    private const val KEY_BG_END = "bg_end"

    private const val VAULT_AVATAR_CHAT_ID = "__profile_avatar__"
    private const val DB_KEY_AVATARS_JSON = "profile.avatars_json"

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _avatars = MutableStateFlow<List<ProfileAvatar>>(emptyList())
    val avatars: StateFlow<List<ProfileAvatar>> = _avatars.asStateFlow()

    private val _avatar = MutableStateFlow<ProfileAvatar>(ProfileAvatar.None)
    val avatar: StateFlow<ProfileAvatar> = _avatar.asStateFlow()

    @Volatile
    private var loaded = false

    @Volatile
    private var appContext: Context? = null

    init {
        AnonGramEncryptedDb.addScopeResetListener { _, _ ->
            loaded = false
            applyList(emptyList())
        }
        ioScope.launch {
            AnonGramEncryptedDb.scopeStateFlow.collect { ev ->
                if (ev.unlocked) {
                    appContext?.let { ctx ->
                        reloadFromEncryptedStorage(ctx)
                    }
                }
            }
        }
    }

    fun ensureLoaded(context: Context) {
        val appCtx = context.applicationContext
        appContext = appCtx
        if (loaded) return
        loaded = true
        reloadFromEncryptedStorage(appCtx)
    }

    private fun reloadFromEncryptedStorage(appCtx: Context) {
        val prefsName = AnonGramEncryptedDb.scopedPrefsName(PREFS)
        val p = appCtx.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val dbReady = AnonGramEncryptedDb.isUnlocked()
        val dbRaw = if (dbReady) SecureKvDao.get(DB_KEY_AVATARS_JSON) else null

        val list = if (!dbRaw.isNullOrBlank()) {
            decodeList(dbRaw)
        } else {
            val rawJson = p.getString(KEY_AVATARS_JSON, null)
            if (!rawJson.isNullOrBlank()) {
                decodeList(rawJson)
            } else {
                val legacy = loadLegacySingle(p)
                if (legacy != ProfileAvatar.None) listOf(legacy) else emptyList()
            }
        }
        applyList(list)

        if (dbReady && list.isNotEmpty()) {
            ioScope.launch {
                val encryptedList = encryptPendingAvatars(appCtx, list)
                if (encryptedList != list || dbRaw.isNullOrBlank()) {
                    SecureKvDao.put(DB_KEY_AVATARS_JSON, encodeList(encryptedList))
                    applyList(encryptedList)
                }
                cleanupPlaintextAvatarStorage(appCtx, encryptedList, p)
            }
        }
    }

    fun setAvatar(context: Context, avatar: ProfileAvatar) {
        ensureLoaded(context)
        if (avatar is ProfileAvatar.None) {
            val previous = _avatars.value
            saveList(context, emptyList())
            deleteRemovedVaultFiles(previous, emptyList())
        } else {
            addAvatar(context, avatar)
        }
    }

    fun addAvatar(context: Context, avatar: ProfileAvatar) {
        if (avatar is ProfileAvatar.None) return
        ensureLoaded(context)
        val updated = listOf(avatar) + _avatars.value
        saveList(context, updated)
    }

    fun setPrimaryAvatar(context: Context, index: Int) {
        ensureLoaded(context)
        val current = _avatars.value
        if (index !in current.indices || index == 0) return
        val chosen = current[index]
        val updated = listOf(chosen) + current.filterIndexed { i, _ -> i != index }
        saveList(context, updated)
    }

    fun removeAvatarAt(context: Context, index: Int) {
        ensureLoaded(context)
        val current = _avatars.value
        if (index !in current.indices) return
        val updated = current.filterIndexed { i, _ -> i != index }
        saveList(context, updated)
        deleteRemovedVaultFiles(current, updated)
    }

    @JvmOverloads
    fun encodeContactAvatarSpec(
        avatar: ProfileAvatar,
        context: Context? = AnonGramEncryptedDb.getAppContextOrNull()
    ): String? = encodeSizedAvatarSpec(avatar, context, maxDim = 512, quality = 82)

    /**
     * Компактное сжатие реального аватара (96×96, JPEG ~1.2–2.2 КБ) для мгновенной оффлайн-передачи по Bluetooth / BLE.
     */
    @JvmOverloads
    fun encodeCompactNearbyAvatarSpec(
        avatar: ProfileAvatar,
        context: Context? = AnonGramEncryptedDb.getAppContextOrNull()
    ): String? = encodeSizedAvatarSpec(avatar, context, maxDim = 96, quality = 62)

    private fun encodeSizedAvatarSpec(
        avatar: ProfileAvatar,
        context: Context?,
        maxDim: Int,
        quality: Int
    ): String? = when (avatar) {
        is ProfileAvatar.Emoji ->
            "emoji|${avatar.emoji}|${avatar.bgStartArgb}|${avatar.bgEndArgb}"
        is ProfileAvatar.Photo -> {
            val raw = avatar.uriString.trim()
            if (raw.startsWith("img|") && maxDim >= 512) {
                raw
            } else {
                val ctx = context ?: appContext
                val bmp = if (ctx != null && raw.isNotBlank()) decodeAvatarBitmap(ctx, raw) else null
                bmp?.let { compressBitmapToAvatarSpec(it, maxDim, quality) }
                    ?: raw.takeIf { it.startsWith("img|") }
            }
        }
        is ProfileAvatar.Video -> {
            val ctx = context ?: appContext
            val bmp = if (ctx != null && avatar.uriString.isNotBlank()) {
                extractAvatarVideoFrameBitmap(ctx, avatar.uriString, Uri.parse(avatar.uriString), avatar.thumbnailFrameMs)
            } else null
            bmp?.let { compressBitmapToAvatarSpec(it, maxDim, quality) }
        }
        else -> null
    }

    private fun compressBitmapToAvatarSpec(src: Bitmap, maxDim: Int = 512, quality: Int = 82): String? = runCatching {
        val w = src.width.coerceAtLeast(1)
        val h = src.height.coerceAtLeast(1)
        val scale = (maxDim.toFloat() / maxOf(w, h).toFloat()).coerceAtMost(1f)
        val dstW = (w * scale).toInt().coerceAtLeast(1)
        val dstH = (h * scale).toInt().coerceAtLeast(1)
        val scaled = if (dstW != w || dstH != h) Bitmap.createScaledBitmap(src, dstW, dstH, true) else src
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
        if (scaled !== src) scaled.recycle()
        "img|" + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }.getOrNull()

    fun encodeAllAvatarsForServer(context: Context): String {
        ensureLoaded(context)
        val arr = JSONArray()
        for (item in _avatars.value.take(6)) {
            val spec = encodeContactAvatarSpec(item, context)?.takeIf { it.isNotBlank() }
            if (spec != null) arr.put(spec)
        }
        return arr.toString()
    }

    fun restoreFromServerIfEmpty(context: Context, primarySpec: String?, avatarsJson: String?) {
        ensureLoaded(context)
        val hasValidLocal = _avatars.value.any { item ->
            when (item) {
                is ProfileAvatar.None -> false
                is ProfileAvatar.Emoji -> true
                is ProfileAvatar.Photo -> {
                    val fid = MediaVaultManager.extractFileId(item.uriString)
                    fid == null || MediaVaultManager.getIndexedMetadata(fid) != null
                }
                is ProfileAvatar.Video -> {
                    val fid = MediaVaultManager.extractFileId(item.uriString)
                    fid == null || MediaVaultManager.getIndexedMetadata(fid) != null
                }
            }
        }
        if (hasValidLocal) return

        val restored = buildList {
            if (!avatarsJson.isNullOrBlank()) {
                runCatching {
                    val arr = JSONArray(avatarsJson)
                    for (i in 0 until arr.length()) {
                        val spec = arr.optString(i, "").trim()
                        if (spec.isNotBlank() && !spec.equals("null", true)) {
                            add(parseContactAvatarSpec(spec))
                        }
                    }
                }
            }
            if (isEmpty() && !primarySpec.isNullOrBlank() && !primarySpec.equals("null", true)) {
                add(parseContactAvatarSpec(primarySpec))
            }
        }
        if (restored.isEmpty()) return

        loaded = true
        applyList(restored)
        val appCtx = context.applicationContext
        val raw = encodeList(restored)
        if (AnonGramEncryptedDb.isUnlocked()) {
            SecureKvDao.put(DB_KEY_AVATARS_JSON, raw)
        } else {
            val prefsName = AnonGramEncryptedDb.scopedPrefsName(PREFS)
            appCtx.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
                .edit().putString(KEY_AVATARS_JSON, raw).apply()
        }
    }

    /**
     * Применяет актуальный аватар собственного аккаунта из live WebSocket-события или HTTP-пулла,
     * даже если локально уже был задан предыдущий аватар.
     */
    fun applyRemoteSelfAvatar(context: Context, primarySpec: String?, avatarsJson: String?) {
        val appCtx = context.applicationContext
        ensureLoaded(appCtx)
        val parsed = buildList {
            if (!avatarsJson.isNullOrBlank()) {
                runCatching {
                    val arr = JSONArray(avatarsJson)
                    for (i in 0 until arr.length()) {
                        val spec = arr.optString(i, "").trim()
                        if (spec.isNotBlank() && !spec.equals("null", true)) {
                            add(parseContactAvatarSpec(spec))
                        }
                    }
                }
            }
            if (isEmpty() && !primarySpec.isNullOrBlank() && !primarySpec.equals("null", true)) {
                add(parseContactAvatarSpec(primarySpec))
            }
        }
        val current = _avatars.value
        if (parsed == current) return
        loaded = true
        applyList(parsed)
        val raw = encodeList(parsed)
        if (AnonGramEncryptedDb.isUnlocked()) {
            SecureKvDao.put(DB_KEY_AVATARS_JSON, raw)
        } else {
            val prefsName = AnonGramEncryptedDb.scopedPrefsName(PREFS)
            appCtx.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
                .edit().putString(KEY_AVATARS_JSON, raw).apply()
        }
    }

    fun parseContactAvatarSpec(spec: String): ProfileAvatar {
        val clean = spec.trim()
        if (clean.startsWith("emoji|")) {
            val parts = clean.split("|")
            if (parts.size >= 4) {
                val emoji = parts[1].ifBlank { "🦆" }
                val s = parts[2].toLongOrNull() ?: 0xFF62C8FA
                val e = parts[3].toLongOrNull() ?: 0xFF2B6FD9
                return ProfileAvatar.Emoji(emoji = emoji, bgStartArgb = s, bgEndArgb = e)
            }
        }
        return ProfileAvatar.Photo(uriString = clean)
    }

    fun exportRawJson(context: Context): String {
        ensureLoaded(context)
        return encodeList(_avatars.value)
    }

    fun importRawJsonAndReload(context: Context, rawJson: String) {
        if (rawJson.isBlank()) return
        val decoded = decodeList(rawJson)
        if (decoded.isEmpty()) return
        loaded = true
        applyList(decoded)
        val appCtx = context.applicationContext
        if (AnonGramEncryptedDb.isUnlocked()) {
            SecureKvDao.put(DB_KEY_AVATARS_JSON, encodeList(decoded))
        } else {
            val prefsName = AnonGramEncryptedDb.scopedPrefsName(PREFS)
            appCtx.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
                .edit().putString(KEY_AVATARS_JSON, encodeList(decoded)).apply()
        }
    }

    private fun applyList(list: List<ProfileAvatar>) {
        _avatars.value = list
        _avatar.value = list.firstOrNull() ?: ProfileAvatar.None
    }

    private fun saveList(context: Context, list: List<ProfileAvatar>) {
        loaded = true
        applyList(list)
        val appCtx = context.applicationContext
        val prefsName = AnonGramEncryptedDb.scopedPrefsName(PREFS)
        if (AnonGramEncryptedDb.isUnlocked()) {
            ioScope.launch {
                val encryptedList = encryptPendingAvatars(appCtx, list)
                SecureKvDao.put(DB_KEY_AVATARS_JSON, encodeList(encryptedList))
                if (encryptedList != list) {
                    applyList(encryptedList)
                }
                val p = appCtx.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
                cleanupPlaintextAvatarStorage(appCtx, encryptedList, p)
                MultiDeviceChatSyncManager.publishOwnAvatarUpdate(appCtx)
                MultiDeviceChatSyncManager.publishFullProfileSync(appCtx)
            }
        } else {
            val p = appCtx.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            p.edit().putString(KEY_AVATARS_JSON, encodeList(list)).apply()
            ioScope.launch {
                MultiDeviceChatSyncManager.publishOwnAvatarUpdate(appCtx)
                MultiDeviceChatSyncManager.publishFullProfileSync(appCtx)
            }
        }
    }

    private fun encryptPendingAvatars(context: Context, list: List<ProfileAvatar>): List<ProfileAvatar> {
        return list.map { item ->
            when (item) {
                is ProfileAvatar.Photo -> {
                    val encUri = MediaVaultManager.encryptFromUri(
                        context, VAULT_AVATAR_CHAT_ID, MediaVaultCategory.PHOTO, item.uriString
                    ) ?: item.uriString
                    if (encUri != item.uriString) {
                        deletePlainAvatarFileIfOwned(context, item.uriString)
                        item.copy(uriString = encUri)
                    } else item
                }
                is ProfileAvatar.Video -> {
                    val encUri = MediaVaultManager.encryptFromUri(
                        context, VAULT_AVATAR_CHAT_ID, MediaVaultCategory.VIDEO, item.uriString
                    ) ?: item.uriString
                    if (encUri != item.uriString) {
                        deletePlainAvatarFileIfOwned(context, item.uriString)
                        item.copy(uriString = encUri)
                    } else item
                }
                else -> item
            }
        }
    }

    private fun deletePlainAvatarFileIfOwned(context: Context, uriString: String) {
        runCatching {
            val parsed = Uri.parse(uriString)
            if (parsed.scheme == "file" || parsed.scheme == null) {
                val f = File(parsed.path ?: return)
                val inFiles = f.canonicalPath.startsWith(context.filesDir.canonicalPath + File.separator)
                if (inFiles && f.name.startsWith("profile_avatar_") && f.exists()) {
                    f.delete()
                }
            }
        }
    }

    private fun cleanupPlaintextAvatarStorage(
        context: Context,
        encryptedList: List<ProfileAvatar>,
        prefs: android.content.SharedPreferences
    ) {
        val allVaulted = encryptedList.all { item ->
            when (item) {
                is ProfileAvatar.Photo -> item.uriString.startsWith(MediaVaultManager.VAULT_URI_PREFIX)
                is ProfileAvatar.Video -> item.uriString.startsWith(MediaVaultManager.VAULT_URI_PREFIX)
                else -> true
            }
        }
        if (allVaulted) {
            prefs.edit().clear().apply()
            runCatching { context.deleteSharedPreferences(PREFS) }
            context.filesDir.listFiles()?.forEach { f ->
                if (f.isFile && f.name.startsWith("profile_avatar_")) {
                    runCatching { f.delete() }
                }
            }
        }
    }

    private fun deleteRemovedVaultFiles(previous: List<ProfileAvatar>, current: List<ProfileAvatar>) {
        val keepIds = current.mapNotNull { avatar ->
            when (avatar) {
                is ProfileAvatar.Photo -> MediaVaultManager.extractFileId(avatar.uriString)
                is ProfileAvatar.Video -> MediaVaultManager.extractFileId(avatar.uriString)
                else -> null
            }
        }.toSet()
        previous.forEach { avatar ->
            val id = when (avatar) {
                is ProfileAvatar.Photo -> MediaVaultManager.extractFileId(avatar.uriString)
                is ProfileAvatar.Video -> MediaVaultManager.extractFileId(avatar.uriString)
                else -> null
            }
            if (id != null && id !in keepIds) {
                ioScope.launch { MediaVaultManager.deleteMediaFile(id) }
            }
        }
    }

    private fun loadLegacySingle(p: android.content.SharedPreferences): ProfileAvatar {
        return when (p.getString(KEY_TYPE, "none")) {
            "photo" -> {
                val uri = p.getString(KEY_URI, null)
                if (uri.isNullOrBlank()) ProfileAvatar.None
                else ProfileAvatar.Photo(
                    uriString = uri,
                    zoom = p.getFloat(KEY_ZOOM, 1f),
                    panX = p.getFloat(KEY_PAN_X, 0f),
                    panY = p.getFloat(KEY_PAN_Y, 0f),
                    rotationDegrees = p.getInt(KEY_ROT, 0),
                    mirrorHorizontal = p.getBoolean(KEY_MIRROR, false)
                )
            }
            "video" -> {
                val uri = p.getString(KEY_URI, null)
                if (uri.isNullOrBlank()) ProfileAvatar.None
                else ProfileAvatar.Video(
                    uriString = uri,
                    trimStartMs = p.getLong(KEY_TRIM_START, 0L),
                    trimEndMs = p.getLong(KEY_TRIM_END, MAX_PROFILE_VIDEO_MS),
                    thumbnailFrameMs = p.getLong(KEY_THUMB_MS, 0L),
                    zoom = p.getFloat(KEY_ZOOM, 1f),
                    panX = p.getFloat(KEY_PAN_X, 0f),
                    panY = p.getFloat(KEY_PAN_Y, 0f),
                    rotationDegrees = p.getInt(KEY_ROT, 0),
                    mirrorHorizontal = p.getBoolean(KEY_MIRROR, false)
                )
            }
            "emoji" -> ProfileAvatar.Emoji(
                emoji = p.getString(KEY_EMOJI, "🦆") ?: "🦆",
                bgStartArgb = p.getLong(KEY_BG_START, 0xFF62C8FA),
                bgEndArgb = p.getLong(KEY_BG_END, 0xFF2B6FD9)
            )
            else -> ProfileAvatar.None
        }
    }

    private fun encodeList(list: List<ProfileAvatar>): String {
        val arr = JSONArray()
        for (item in list) {
            val obj = JSONObject()
            when (item) {
                is ProfileAvatar.None -> continue
                is ProfileAvatar.Photo -> {
                    obj.put(KEY_TYPE, "photo")
                    obj.put(KEY_URI, item.uriString)
                    obj.put(KEY_ZOOM, item.zoom.toDouble())
                    obj.put(KEY_PAN_X, item.panX.toDouble())
                    obj.put(KEY_PAN_Y, item.panY.toDouble())
                    obj.put(KEY_ROT, item.rotationDegrees)
                    obj.put(KEY_MIRROR, item.mirrorHorizontal)
                }
                is ProfileAvatar.Video -> {
                    obj.put(KEY_TYPE, "video")
                    obj.put(KEY_URI, item.uriString)
                    obj.put(KEY_TRIM_START, item.trimStartMs)
                    obj.put(KEY_TRIM_END, item.trimEndMs)
                    obj.put(KEY_THUMB_MS, item.thumbnailFrameMs)
                    obj.put(KEY_ZOOM, item.zoom.toDouble())
                    obj.put(KEY_PAN_X, item.panX.toDouble())
                    obj.put(KEY_PAN_Y, item.panY.toDouble())
                    obj.put(KEY_ROT, item.rotationDegrees)
                    obj.put(KEY_MIRROR, item.mirrorHorizontal)
                }
                is ProfileAvatar.Emoji -> {
                    obj.put(KEY_TYPE, "emoji")
                    obj.put(KEY_EMOJI, item.emoji)
                    obj.put(KEY_BG_START, item.bgStartArgb)
                    obj.put(KEY_BG_END, item.bgEndArgb)
                }
            }
            arr.put(obj)
        }
        return arr.toString()
    }

    private fun decodeList(raw: String): List<ProfileAvatar> {
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    when (obj.optString(KEY_TYPE)) {
                        "photo" -> {
                            val uri = obj.optString(KEY_URI)
                            if (uri.isNotBlank()) {
                                add(
                                    ProfileAvatar.Photo(
                                        uriString = uri,
                                        zoom = obj.optDouble(KEY_ZOOM, 1.0).toFloat(),
                                        panX = obj.optDouble(KEY_PAN_X, 0.0).toFloat(),
                                        panY = obj.optDouble(KEY_PAN_Y, 0.0).toFloat(),
                                        rotationDegrees = obj.optInt(KEY_ROT, 0),
                                        mirrorHorizontal = obj.optBoolean(KEY_MIRROR, false)
                                    )
                                )
                            }
                        }
                        "video" -> {
                            val uri = obj.optString(KEY_URI)
                            if (uri.isNotBlank()) {
                                add(
                                    ProfileAvatar.Video(
                                        uriString = uri,
                                        trimStartMs = obj.optLong(KEY_TRIM_START, 0L),
                                        trimEndMs = obj.optLong(KEY_TRIM_END, MAX_PROFILE_VIDEO_MS),
                                        thumbnailFrameMs = obj.optLong(KEY_THUMB_MS, 0L),
                                        zoom = obj.optDouble(KEY_ZOOM, 1.0).toFloat(),
                                        panX = obj.optDouble(KEY_PAN_X, 0.0).toFloat(),
                                        panY = obj.optDouble(KEY_PAN_Y, 0.0).toFloat(),
                                        rotationDegrees = obj.optInt(KEY_ROT, 0),
                                        mirrorHorizontal = obj.optBoolean(KEY_MIRROR, false)
                                    )
                                )
                            }
                        }
                        "emoji" -> add(
                            ProfileAvatar.Emoji(
                                emoji = obj.optString(KEY_EMOJI, "🦆"),
                                bgStartArgb = obj.optLong(KEY_BG_START, 0xFF62C8FA),
                                bgEndArgb = obj.optLong(KEY_BG_END, 0xFF2B6FD9)
                            )
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }
}
