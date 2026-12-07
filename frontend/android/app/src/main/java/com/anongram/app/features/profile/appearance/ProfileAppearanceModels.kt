package com.anongram.app.features.profile.appearance

import android.content.Context
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs

/**
 * Пресет цвета/градиента обложки профиля (8 сплошных + 8 двухцветных градиентов).
 */
data class ProfileColorPreset(
    val id: String,
    val primary: Color,
    val secondary: Color,
    val isGradient: Boolean
)

/**
 * Состояние оформления профиля (обложка, фоновый эмодзи, цвет имени).
 */
data class ProfileAppearanceState(
    val colorPresetId: String? = null,
    val backgroundEmoji: String? = null,
    val nameColorPresetId: String? = null
) {
    val preset: ProfileColorPreset?
        get() = ProfileColorPresets.findById(colorPresetId)

    val namePreset: ProfileColorPreset?
        get() = ProfileColorPresets.findById(nameColorPresetId) ?: preset
}

object ProfileColorPresets {
    val solidPresets: List<ProfileColorPreset> = listOf(
        ProfileColorPreset("solid_blue", Color(0xFF2D7FF9), Color(0xFF1E5EC2), false),
        ProfileColorPreset("solid_green", Color(0xFF39A935), Color(0xFF237A21), false),
        ProfileColorPreset("solid_amber", Color(0xFFD9821E), Color(0xFFA65D0E), false),
        ProfileColorPreset("solid_crimson", Color(0xFFC94A38), Color(0xFF8F2E20), false),
        ProfileColorPreset("solid_violet", Color(0xFF7B4FD6), Color(0xFF5432A8), false),
        ProfileColorPreset("solid_teal", Color(0xFF2AA7B8), Color(0xFF1A7785), false),
        ProfileColorPreset("solid_rose", Color(0xFFC24C84), Color(0xFF8C2D5A), false),
        ProfileColorPreset("solid_slate", Color(0xFF6B7B8C), Color(0xFF475563), false)
    )

    val gradientPresets: List<ProfileColorPreset> = listOf(
        ProfileColorPreset("grad_sky", Color(0xFF62C8FA), Color(0xFF2B6FD9), true),
        ProfileColorPreset("grad_lime", Color(0xFF87CC4B), Color(0xFF318A3A), true),
        ProfileColorPreset("grad_gold", Color(0xFFF5B749), Color(0xFFC26D19), true),
        ProfileColorPreset("grad_coral", Color(0xFFFF8866), Color(0xFFB83E30), true),
        ProfileColorPreset("grad_orchid", Color(0xFFD87BFF), Color(0xFF6A3AC4), true),
        ProfileColorPreset("grad_mint", Color(0xFF6EE2C7), Color(0xFF1F8796), true),
        ProfileColorPreset("grad_berry", Color(0xFFFF7AA8), Color(0xFFA83269), true),
        ProfileColorPreset("grad_silver", Color(0xFFA7B5C4), Color(0xFF576573), true)
    )

    val all: List<ProfileColorPreset> = solidPresets + gradientPresets

    val emojiOptions: List<String> = listOf(
        "🔥", "⚡", "✨", "🛡️", "🎭", "💎", "🌙", "🦊",
        "🐉", "🌸", "🍀", "🎵", "🚀", "❄️", "👑", "🖤"
    )

    fun findById(id: String?): ProfileColorPreset? =
        if (id == null) null else all.firstOrNull { it.id == id }
}

/**
 * Реактивный движок оформления профиля.
 * Управляет стилем собственного профиля и стилями профилей собеседников в чате.
 */
object ProfileAppearanceStore {
    private const val PREFS = "anongram_profile_appearance"
    private const val KEY_COLOR = "my_color_preset"
    private const val KEY_EMOJI = "my_bg_emoji"
    private const val KEY_NAME_COLOR = "my_name_color"

    private val _myAppearance = MutableStateFlow(ProfileAppearanceState())
    val myAppearance: StateFlow<ProfileAppearanceState> = _myAppearance.asStateFlow()

    private val _peerAppearances = MutableStateFlow<Map<String, ProfileAppearanceState>>(emptyMap())
    val peerAppearances: StateFlow<Map<String, ProfileAppearanceState>> = _peerAppearances.asStateFlow()

    @Volatile
    private var loaded = false

    @Volatile
    private var loadedScope: String = ""

    init {
        com.anongram.app.core.db.AnonGramEncryptedDb.addScopeResetListener { _, _ ->
            loaded = false
            loadedScope = ""
            _myAppearance.value = ProfileAppearanceState()
            _peerAppearances.value = emptyMap()
        }
    }

    fun ensureLoaded(context: Context) {
        val curScope = com.anongram.app.core.db.AnonGramEncryptedDb.activeAccountScope
        if (loaded && loadedScope == curScope) return
        loaded = true
        loadedScope = curScope
        val prefsName = com.anongram.app.core.db.AnonGramEncryptedDb.scopedPrefsName(PREFS, curScope)
        val prefs = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        _myAppearance.value = ProfileAppearanceState(
            colorPresetId = prefs.getString(KEY_COLOR, null),
            backgroundEmoji = prefs.getString(KEY_EMOJI, null),
            nameColorPresetId = prefs.getString(KEY_NAME_COLOR, null)
        )
    }

    fun updateMyAppearance(context: Context, state: ProfileAppearanceState) {
        val curScope = com.anongram.app.core.db.AnonGramEncryptedDb.activeAccountScope
        loaded = true
        loadedScope = curScope
        _myAppearance.value = state
        val prefsName = com.anongram.app.core.db.AnonGramEncryptedDb.scopedPrefsName(PREFS, curScope)
        context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit()
            .putString(KEY_COLOR, state.colorPresetId)
            .putString(KEY_EMOJI, state.backgroundEmoji)
            .putString(KEY_NAME_COLOR, state.nameColorPresetId)
            .apply()
        com.anongram.app.features.transfer.MultiDeviceChatSyncManager.publishOwnAppearanceUpdate(context)
    }

    fun restoreMyAppearanceFromServerIfEmpty(context: Context, rawJson: String) {
        if (rawJson.isBlank()) return
        ensureLoaded(context)
        val cur = _myAppearance.value
        if (cur.colorPresetId != null || cur.backgroundEmoji != null || cur.nameColorPresetId != null) return
        val parsed = decodeAppearanceJson(rawJson) ?: return
        _myAppearance.value = parsed
        val prefsName = com.anongram.app.core.db.AnonGramEncryptedDb.scopedPrefsName(PREFS)
        context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit()
            .putString(KEY_COLOR, parsed.colorPresetId)
            .putString(KEY_EMOJI, parsed.backgroundEmoji)
            .putString(KEY_NAME_COLOR, parsed.nameColorPresetId)
            .apply()
    }

    /**
     * Применяет актуальное оформление собственного профиля из live WebSocket-события или HTTP-пулла.
     */
    fun applyRemoteSelfAppearance(context: Context, rawJson: String) {
        val appCtx = context.applicationContext
        ensureLoaded(appCtx)
        val parsed = decodeAppearanceJson(rawJson) ?: ProfileAppearanceState()
        if (_myAppearance.value == parsed) return
        val curScope = com.anongram.app.core.db.AnonGramEncryptedDb.activeAccountScope
        loaded = true
        loadedScope = curScope
        _myAppearance.value = parsed
        val prefsName = com.anongram.app.core.db.AnonGramEncryptedDb.scopedPrefsName(PREFS, curScope)
        appCtx.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit()
            .putString(KEY_COLOR, parsed.colorPresetId)
            .putString(KEY_EMOJI, parsed.backgroundEmoji)
            .putString(KEY_NAME_COLOR, parsed.nameColorPresetId)
            .apply()
    }

    fun encodeAppearanceJson(state: ProfileAppearanceState): String {
        return org.json.JSONObject().apply {
            if (!state.colorPresetId.isNullOrBlank()) put("colorPresetId", state.colorPresetId)
            if (!state.backgroundEmoji.isNullOrBlank()) put("backgroundEmoji", state.backgroundEmoji)
            if (!state.nameColorPresetId.isNullOrBlank()) put("nameColorPresetId", state.nameColorPresetId)
        }.toString()
    }

    fun decodeAppearanceJson(raw: String): ProfileAppearanceState? {
        if (raw.isBlank()) return null
        return runCatching {
            val o = org.json.JSONObject(raw)
            ProfileAppearanceState(
                colorPresetId = o.optString("colorPresetId", "").takeIf { it.isNotBlank() && !it.equals("null", true) },
                backgroundEmoji = o.optString("backgroundEmoji", "").takeIf { it.isNotBlank() && !it.equals("null", true) },
                nameColorPresetId = o.optString("nameColorPresetId", "").takeIf { it.isNotBlank() && !it.equals("null", true) }
            )
        }.getOrNull()
    }

    fun applyRemotePeerAppearance(publicId: String, rawJson: String) {
        val parsed = decodeAppearanceJson(rawJson) ?: ProfileAppearanceState()
        applyRemotePeerAppearanceState(publicId, parsed)
    }

    fun applyRemotePeerAppearanceState(publicId: String, state: ProfileAppearanceState) {
        val cleanPid = publicId.trim().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x").lowercase()
        if (cleanPid.isBlank()) return
        _peerAppearances.value = _peerAppearances.value +
            (cleanPid to state) +
            ("dm_$cleanPid" to state)
    }

    fun clearPeerAppearance(publicId: String, masterVkHex: String = "") {
        val cleanPid = publicId.trim().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x").lowercase()
        val cleanVk = masterVkHex.trim().removePrefix("dm_").removePrefix("p2p_").removePrefix("0x").lowercase()
        val keys = listOfNotNull(
            cleanPid.takeIf { it.isNotBlank() },
            cleanPid.takeIf { it.isNotBlank() }?.let { "dm_$it" },
            cleanVk.takeIf { it.isNotBlank() },
            cleanVk.takeIf { it.isNotBlank() }?.let { "dm_$it" }
        )
        if (keys.isEmpty()) return
        _peerAppearances.value = _peerAppearances.value - keys.toSet()
    }

    fun resetMyAppearance(context: Context) {
        updateMyAppearance(context, ProfileAppearanceState())
    }

    /**
     * Возвращает оформление для профиля собеседника в чате.
     */
    fun appearanceForPeer(peerId: String): ProfileAppearanceState {
        val clean = peerId.trim().lowercase()
        val rawPid = clean.removePrefix("dm_").removePrefix("0x")
        return _peerAppearances.value[peerId]
            ?: _peerAppearances.value[clean]
            ?: _peerAppearances.value[rawPid]
            ?: _peerAppearances.value["dm_$rawPid"]
            ?: ProfileAppearanceState()
    }

    fun setPeerAppearance(peerId: String, state: ProfileAppearanceState) {
        _peerAppearances.value = _peerAppearances.value + (peerId to state)
    }
}
