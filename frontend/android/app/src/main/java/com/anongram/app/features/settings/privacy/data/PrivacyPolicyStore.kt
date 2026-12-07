package com.anongram.app.features.settings.privacy.data

import android.content.Context
import com.anongram.app.core.db.schema.privacy.PrivacyDbDao
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

enum class PrivacyAudience {
    EVERYBODY,
    CONTACTS,
    NOBODY
}

enum class PrivacyRuleKey(val dbKey: String) {
    LAST_SEEN("last_seen"),
    TYPING("typing_status"),
    PROFILE_PHOTOS("profile_photos"),
    CALLS("calls"),
    VOICE_MESSAGES("voice_messages"),
    VIDEO_MESSAGES("video_messages"),
    BIRTHDAY("birthday"),
    BIO("bio"),
    INVITES("invites")
}

data class PrivacyRuleConfig(
    val audience: PrivacyAudience,
    val alwaysAllow: Set<String> = emptySet(),
    val alwaysDeny: Set<String> = emptySet()
)

data class PrivacyPolicyState(
    val rules: Map<PrivacyRuleKey, PrivacyRuleConfig> = defaultRules(),
    val hideReadTime: Boolean = false,
    val readReceiptsEnabled: Boolean = true,
    val callsP2pAudience: PrivacyAudience = PrivacyAudience.CONTACTS,
    val inactivityMonths: Int = 12
) {
    fun ruleOf(key: PrivacyRuleKey): PrivacyRuleConfig =
        rules[key] ?: PrivacyRuleConfig(PrivacyAudience.NOBODY)

    companion object {
        fun defaultRules(): Map<PrivacyRuleKey, PrivacyRuleConfig> = mapOf(
            PrivacyRuleKey.LAST_SEEN to PrivacyRuleConfig(PrivacyAudience.EVERYBODY),
            PrivacyRuleKey.TYPING to PrivacyRuleConfig(PrivacyAudience.EVERYBODY),
            PrivacyRuleKey.PROFILE_PHOTOS to PrivacyRuleConfig(PrivacyAudience.EVERYBODY),
            PrivacyRuleKey.CALLS to PrivacyRuleConfig(PrivacyAudience.EVERYBODY),
            PrivacyRuleKey.VOICE_MESSAGES to PrivacyRuleConfig(PrivacyAudience.EVERYBODY),
            PrivacyRuleKey.VIDEO_MESSAGES to PrivacyRuleConfig(PrivacyAudience.EVERYBODY),
            PrivacyRuleKey.BIRTHDAY to PrivacyRuleConfig(PrivacyAudience.EVERYBODY),
            PrivacyRuleKey.BIO to PrivacyRuleConfig(PrivacyAudience.EVERYBODY),
            PrivacyRuleKey.INVITES to PrivacyRuleConfig(PrivacyAudience.EVERYBODY)
        )
    }
}

/**
 * Zero-Knowledge хранилище и клиентский движок проверки правил конфиденциальности.
 * - Все правила и списки исключений хранятся только локально в SQLCipher (`core/db/schema/privacy/`).
 * - Сервер никогда не получает список контактов или списки исключений.
 * - При выборе `NOBODY` для публичных полей профиля (bio, birthday, avatar) клиент очищает их на сервере.
 * - Для звонков, ГС и видеосообщений клиент локально принимает решение об автоматическом отказе.
 */
object PrivacyPolicyStore {

    private const val PREFS_NAME = "anongram_privacy_policy"
    private const val KEY_HIDE_READ_TIME = "hide_read_time"
    private const val KEY_READ_RECEIPTS = "read_receipts_enabled"
    private const val KEY_CALLS_P2P = "calls_p2p"
    private const val KEY_INACTIVITY_MONTHS = "inactivity_months"

    private val _state = MutableStateFlow(PrivacyPolicyState())
    val state: StateFlow<PrivacyPolicyState> = _state.asStateFlow()

    @Volatile
    private var loaded = false

    @Volatile
    private var loadedScope: String = ""

    init {
        com.anongram.app.core.db.AnonGramEncryptedDb.addScopeResetListener { _, _ ->
            loaded = false
            loadedScope = ""
            _state.value = PrivacyPolicyState()
        }
    }

    fun load(context: Context) {
        val curScope = com.anongram.app.core.db.AnonGramEncryptedDb.activeAccountScope
        if (loaded && loadedScope == curScope) return
        synchronized(this) {
            if (loaded && loadedScope == curScope) return
            loadedScope = curScope
            val prefsName = com.anongram.app.core.db.AnonGramEncryptedDb.scopedPrefsName(PREFS_NAME, curScope)
            val prefs = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            val dbRules = PrivacyDbDao.loadAllRules()
            val dbExceptions = PrivacyDbDao.loadAllExceptions()
            val allowByKey = HashMap<String, MutableSet<String>>()
            val denyByKey = HashMap<String, MutableSet<String>>()
            dbExceptions.forEach { ex ->
                val map = if (ex.mode == "ALLOW") allowByKey else denyByKey
                map.getOrPut(ex.ruleKey) { LinkedHashSet() }.add(ex.peerId.trim().lowercase())
            }

            val defaults = PrivacyPolicyState.defaultRules()
            val merged = LinkedHashMap<PrivacyRuleKey, PrivacyRuleConfig>()
            var hideRead = prefs.getBoolean(KEY_HIDE_READ_TIME, false)
            val readReceipts = prefs.getBoolean(KEY_READ_RECEIPTS, true)
            var callsP2p = parseAudience(prefs.getString(KEY_CALLS_P2P, null), PrivacyAudience.CONTACTS)
            val inactivity = prefs.getInt(KEY_INACTIVITY_MONTHS, 12).coerceIn(1, 24)

            PrivacyRuleKey.entries.forEach { key ->
                val row = dbRules[key.dbKey]
                val aud = if (row != null) {
                    parseAudience(row.audience, defaults[key]!!.audience)
                } else {
                    parseAudience(prefs.getString("rule_${key.dbKey}", null), defaults[key]!!.audience)
                }
                if (row != null && row.extraJson.isNotBlank()) {
                    runCatching {
                        val extra = JSONObject(row.extraJson)
                        if (key == PrivacyRuleKey.LAST_SEEN && extra.has("hideReadTime")) {
                            hideRead = extra.optBoolean("hideReadTime", hideRead)
                        }
                        if (key == PrivacyRuleKey.CALLS && extra.has("callsP2p")) {
                            callsP2p = parseAudience(extra.optString("callsP2p"), callsP2p)
                        }
                    }
                }
                merged[key] = PrivacyRuleConfig(
                    audience = aud,
                    alwaysAllow = allowByKey[key.dbKey]?.toSet().orEmpty(),
                    alwaysDeny = denyByKey[key.dbKey]?.toSet().orEmpty()
                )
            }

            _state.value = PrivacyPolicyState(
                rules = merged,
                hideReadTime = hideRead,
                readReceiptsEnabled = readReceipts,
                callsP2pAudience = callsP2p,
                inactivityMonths = inactivity
            )
            loaded = true
        }
    }

    fun updateRule(
        context: Context,
        key: PrivacyRuleKey,
        audience: PrivacyAudience,
        alwaysAllow: Set<String>,
        alwaysDeny: Set<String>,
        hideReadTime: Boolean? = null,
        callsP2pAudience: PrivacyAudience? = null
    ) {
        val current = _state.value
        val cleanAllow = alwaysAllow.map { normalizePeerId(it) }.filter { it.isNotBlank() }.toSet()
        val cleanDeny = alwaysDeny.map { normalizePeerId(it) }.filter { it.isNotBlank() }.toSet()
        val newHideRead = hideReadTime ?: current.hideReadTime
        val newCallsP2p = callsP2pAudience ?: current.callsP2pAudience

        val updatedRules = current.rules.toMutableMap().apply {
            put(key, PrivacyRuleConfig(audience, cleanAllow, cleanDeny))
        }
        _state.value = current.copy(
            rules = updatedRules,
            hideReadTime = newHideRead,
            callsP2pAudience = newCallsP2p
        )

        val extraJson = JSONObject().apply {
            if (key == PrivacyRuleKey.LAST_SEEN) put("hideReadTime", newHideRead)
            if (key == PrivacyRuleKey.CALLS) put("callsP2p", newCallsP2p.name)
        }.toString()

        PrivacyDbDao.upsertRule(key.dbKey, audience.name, extraJson)
        PrivacyDbDao.replaceExceptionsForRule(key.dbKey, cleanAllow, cleanDeny)

        val prefsName = com.anongram.app.core.db.AnonGramEncryptedDb.scopedPrefsName(PREFS_NAME)
        context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().apply {
            putString("rule_${key.dbKey}", audience.name)
            putBoolean(KEY_HIDE_READ_TIME, newHideRead)
            putString(KEY_CALLS_P2P, newCallsP2p.name)
            apply()
        }
    }

    fun updateReadReceiptsEnabled(context: Context, enabled: Boolean) {
        _state.value = _state.value.copy(readReceiptsEnabled = enabled)
        PrivacyDbDao.upsertRule("read_receipts_enabled", enabled.toString(), "{}")
        val prefsName = com.anongram.app.core.db.AnonGramEncryptedDb.scopedPrefsName(PREFS_NAME)
        context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_READ_RECEIPTS, enabled)
            .apply()
    }

    fun updateInactivityMonths(context: Context, months: Int) {
        val clean = months.coerceIn(1, 24)
        _state.value = _state.value.copy(inactivityMonths = clean)
        PrivacyDbDao.upsertRule("inactivity_months", clean.toString(), "{}")
        val prefsName = com.anongram.app.core.db.AnonGramEncryptedDb.scopedPrefsName(PREFS_NAME)
        context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_INACTIVITY_MONTHS, clean)
            .apply()
    }

    /**
     * Применяет флаги приватности собственного аккаунта из live WebSocket-события или HTTP-пулла,
     * сохраняя локальные списки исключений (`alwaysAllow` / `alwaysDeny`) и `CONTACTS`-аудиторию.
     */
    fun applyRemoteSelfPrivacy(
        context: Context,
        hideLastSeen: Boolean? = null,
        hideAvatar: Boolean? = null,
        hideBio: Boolean? = null,
        hideBirthday: Boolean? = null,
        allowVoice: Boolean? = null,
        allowVideo: Boolean? = null,
        allowCalls: Boolean? = null,
        allowTyping: Boolean? = null
    ) {
        val appCtx = context.applicationContext
        load(appCtx)
        val current = _state.value
        val updatedRules = current.rules.toMutableMap()
        val prefsName = com.anongram.app.core.db.AnonGramEncryptedDb.scopedPrefsName(PREFS_NAME)
        val prefsEditor = appCtx.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit()
        var changed = false

        fun applyFlag(key: PrivacyRuleKey, isHidden: Boolean) {
            val prev = updatedRules[key] ?: PrivacyRuleConfig(PrivacyAudience.EVERYBODY)
            val nextAud = if (isHidden) {
                PrivacyAudience.NOBODY
            } else if (prev.audience == PrivacyAudience.NOBODY) {
                PrivacyAudience.EVERYBODY
            } else {
                prev.audience
            }
            if (nextAud != prev.audience) {
                updatedRules[key] = prev.copy(audience = nextAud)
                PrivacyDbDao.upsertRule(key.dbKey, nextAud.name, "{}")
                prefsEditor.putString("rule_${key.dbKey}", nextAud.name)
                changed = true
            }
        }

        hideLastSeen?.let { applyFlag(PrivacyRuleKey.LAST_SEEN, it) }
        hideAvatar?.let { applyFlag(PrivacyRuleKey.PROFILE_PHOTOS, it) }
        hideBio?.let { applyFlag(PrivacyRuleKey.BIO, it) }
        hideBirthday?.let { applyFlag(PrivacyRuleKey.BIRTHDAY, it) }
        allowVoice?.let { applyFlag(PrivacyRuleKey.VOICE_MESSAGES, !it) }
        allowVideo?.let { applyFlag(PrivacyRuleKey.VIDEO_MESSAGES, !it) }
        allowCalls?.let { applyFlag(PrivacyRuleKey.CALLS, !it) }
        allowTyping?.let { applyFlag(PrivacyRuleKey.TYPING, !it) }

        if (changed) {
            prefsEditor.apply()
            _state.value = current.copy(rules = updatedRules)
        }
    }

    fun exportSyncJson(context: Context): String {
        val appCtx = context.applicationContext
        load(appCtx)
        val st = _state.value
        val rulesObj = org.json.JSONObject()
        PrivacyRuleKey.entries.forEach { key ->
            val cfg = st.ruleOf(key)
            val obj = org.json.JSONObject().apply {
                put("audience", cfg.audience.name)
                put("alwaysAllow", org.json.JSONArray(cfg.alwaysAllow.toList()))
                put("alwaysDeny", org.json.JSONArray(cfg.alwaysDeny.toList()))
            }
            rulesObj.put(key.dbKey, obj)
        }
        return org.json.JSONObject().apply {
            put("rules", rulesObj)
            put("readReceiptsEnabled", st.readReceiptsEnabled)
            put("inactivityMonths", st.inactivityMonths)
            put("hideReadTime", st.hideReadTime)
            put("callsP2pAudience", st.callsP2pAudience.name)
        }.toString()
    }

    fun applyRemoteFullPolicyJson(context: Context, rawJson: String) {
        val clean = rawJson.trim()
        if (clean.isEmpty()) return
        val obj = runCatching { org.json.JSONObject(clean) }.getOrNull() ?: return
        val appCtx = context.applicationContext
        load(appCtx)
        val current = _state.value
        val updatedRules = current.rules.toMutableMap()
        val prefsName = com.anongram.app.core.db.AnonGramEncryptedDb.scopedPrefsName(PREFS_NAME)
        val prefsEditor = appCtx.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit()
        val rulesObj = obj.optJSONObject("rules")
        if (rulesObj != null) {
            PrivacyRuleKey.entries.forEach { key ->
                val item = rulesObj.optJSONObject(key.dbKey) ?: return@forEach
                val aud = parseAudience(item.optString("audience"), PrivacyAudience.EVERYBODY)
                val p2p = parseAudience(item.optString("callsP2pAudience"), PrivacyAudience.CONTACTS)
                val hideRead = item.optBoolean("hideReadTime", false)
                val allowArr = item.optJSONArray("alwaysAllow")
                val denyArr = item.optJSONArray("alwaysDeny")
                val allowSet = buildSet {
                    if (allowArr != null) {
                        for (i in 0 until allowArr.length()) {
                            val v = allowArr.optString(i).trim().lowercase()
                            if (v.isNotBlank()) add(v)
                        }
                    }
                }
                val denySet = buildSet {
                    if (denyArr != null) {
                        for (i in 0 until denyArr.length()) {
                            val v = denyArr.optString(i).trim().lowercase()
                            if (v.isNotBlank()) add(v)
                        }
                    }
                }
                updatedRules[key] = PrivacyRuleConfig(
                    audience = aud,
                    alwaysAllow = allowSet,
                    alwaysDeny = denySet
                )
                val metaJson = org.json.JSONObject().apply {
                    put("alwaysAllow", org.json.JSONArray(allowSet.toList()))
                    put("alwaysDeny", org.json.JSONArray(denySet.toList()))
                }.toString()
                PrivacyDbDao.upsertRule(key.dbKey, aud.name, metaJson)
                prefsEditor.putString("rule_${key.dbKey}", aud.name)
                prefsEditor.putString("rule_meta_${key.dbKey}", metaJson)
            }
        }
        val readReceipts = if (obj.has("readReceiptsEnabled")) obj.optBoolean("readReceiptsEnabled", current.readReceiptsEnabled) else current.readReceiptsEnabled
        val inactivity = if (obj.has("inactivityMonths")) obj.optInt("inactivityMonths", current.inactivityMonths).coerceIn(1, 24) else current.inactivityMonths
        val hideReadTime = if (obj.has("hideReadTime")) obj.optBoolean("hideReadTime", current.hideReadTime) else current.hideReadTime
        val callsP2p = if (obj.has("callsP2pAudience")) parseAudience(obj.optString("callsP2pAudience"), current.callsP2pAudience) else current.callsP2pAudience
        PrivacyDbDao.upsertRule("read_receipts_enabled", readReceipts.toString(), "{}")
        PrivacyDbDao.upsertRule("inactivity_months", inactivity.toString(), "{}")
        prefsEditor.putBoolean(KEY_READ_RECEIPTS, readReceipts)
        prefsEditor.putInt(KEY_INACTIVITY_MONTHS, inactivity)
        prefsEditor.apply()
        _state.value = current.copy(
            rules = updatedRules,
            readReceiptsEnabled = readReceipts,
            inactivityMonths = inactivity,
            hideReadTime = hideReadTime,
            callsP2pAudience = callsP2p
        )
    }

    /**
     * Клиентская проверка разрешения для конкретного пира (Zero-Knowledge).
     * Приоритет: `alwaysDeny` -> `alwaysAllow` -> общее правило `EVERYBODY / CONTACTS / NOBODY`.
     */
    fun isAllowedForPeer(
        key: PrivacyRuleKey,
        peerPublicId: String,
        isPeerInContacts: Boolean
    ): Boolean {
        val cfg = _state.value.ruleOf(key)
        val pid = normalizePeerId(peerPublicId)
        if (pid.isNotBlank()) {
            if (pid in cfg.alwaysDeny) return false
            if (pid in cfg.alwaysAllow) return true
        }
        return when (cfg.audience) {
            PrivacyAudience.EVERYBODY -> true
            PrivacyAudience.CONTACTS -> isPeerInContacts
            PrivacyAudience.NOBODY -> false
        }
    }

    /** Должен ли клиент тихо отклонить входящий звонок локально. */
    fun shouldDeclineIncomingCall(peerPublicId: String, isPeerInContacts: Boolean): Boolean =
        !isAllowedForPeer(PrivacyRuleKey.CALLS, peerPublicId, isPeerInContacts)

    /** Должен ли клиент локально отклонить входящее голосовое сообщение (ГС). */
    fun shouldDeclineIncomingVoice(peerPublicId: String, isPeerInContacts: Boolean): Boolean =
        !isAllowedForPeer(PrivacyRuleKey.VOICE_MESSAGES, peerPublicId, isPeerInContacts)

    /** Должен ли клиент локально отклонить входящее видеосообщение (кружочек). */
    fun shouldDeclineIncomingVideo(peerPublicId: String, isPeerInContacts: Boolean): Boolean =
        !isAllowedForPeer(PrivacyRuleKey.VIDEO_MESSAGES, peerPublicId, isPeerInContacts)

    /** Нужно ли очистить/не публиковать поле профиля на сервере (при выборе `NOBODY`). */
    fun shouldStripFromServerPassport(key: PrivacyRuleKey): Boolean =
        _state.value.ruleOf(key).audience == PrivacyAudience.NOBODY

    private fun normalizePeerId(raw: String): String =
        raw.trim().lowercase().removePrefix("dm_").removePrefix("p2p_")

    private fun parseAudience(raw: String?, fallback: PrivacyAudience): PrivacyAudience =
        PrivacyAudience.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: fallback
}
