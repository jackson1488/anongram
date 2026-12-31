package com.anongram.app.features.chats.links.browser

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import com.anongram.app.core.db.AnonGramEncryptedDb
import com.anongram.app.core.db.schema.core.SecureKvDao
import com.anongram.app.core.theme.ChatTextSettingsStore
import com.anongram.app.features.chats.links.preview.LinkPreviewData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder

enum class BrowserSearchEngine(val label: String, val searchUrl: String) {
    GOOGLE("Google", "https://www.google.com/search?q="),
    DUCKDUCKGO("DuckDuckGo", "https://duckduckgo.com/?q="),
    BING("Bing", "https://www.bing.com/search?q="),
    YAHOO("Yahoo", "https://search.yahoo.com/search?p="),
    BRAVE("Brave Search", "https://search.brave.com/search?q=")
}

data class BrowserPageEntry(
    val url: String,
    val title: String,
    val timestampMs: Long = System.currentTimeMillis()
)

data class InAppBrowserState(
    val activeUrl: String? = null,
    val pageTitle: String = "",
    val progress: Int = 0,
    val isLoading: Boolean = false,
    val isMinimized: Boolean = false,
    val isSettingsOpen: Boolean = false,
    val isHistoryOpen: Boolean = false,
    val isBookmarksOpen: Boolean = false,
    val history: List<BrowserPageEntry> = emptyList(),
    val bookmarks: List<BrowserPageEntry> = emptyList(),
    val excludedDomains: List<String> = emptyList(),
    val searchEngine: BrowserSearchEngine = BrowserSearchEngine.GOOGLE,
    val cookieSizeBytes: Long = 0L,
    val cacheSizeBytes: Long = 0L,
    val reloadNonce: Long = 0L,
    val inlineMediaPreview: LinkPreviewData? = null
)

object InAppBrowserStore {
    private const val PREFS_NAME = "anongram_in_app_browser"
    private const val KEY_HISTORY = "history_json"
    private const val KEY_BOOKMARKS = "bookmarks_json"
    private const val KEY_EXCLUDED = "excluded_domains_json"
    private const val KEY_SEARCH_ENGINE = "search_engine"

    private val ioScope = CoroutineScope(Dispatchers.IO)
    private val _state = MutableStateFlow(InAppBrowserState())
    val state: StateFlow<InAppBrowserState> = _state.asStateFlow()

    @Volatile
    private var initialized = false
    @Volatile
    private var appContext: Context? = null

    init {
        ioScope.launch {
            AnonGramEncryptedDb.unlockedFlow.collect { unlocked ->
                if (unlocked) {
                    appContext?.let { syncAndMigrateWithDb(it) }
                }
            }
        }
    }

    fun ensureInitialized(context: Context) {
        appContext = context.applicationContext
        if (initialized) return
        initialized = true
        val appCtx = context.applicationContext
        ChatTextSettingsStore.ensureInitialized(appCtx)
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val history = parseEntries(prefs.getString(KEY_HISTORY, null))
        val bookmarks = parseEntries(prefs.getString(KEY_BOOKMARKS, null))
        val excluded = parseStrings(prefs.getString(KEY_EXCLUDED, null))
        val engineName = prefs.getString(KEY_SEARCH_ENGINE, BrowserSearchEngine.GOOGLE.name)
        val engine = BrowserSearchEngine.entries.firstOrNull { it.name == engineName } ?: BrowserSearchEngine.GOOGLE

        _state.update {
            it.copy(
                history = history,
                bookmarks = bookmarks,
                excludedDomains = excluded,
                searchEngine = engine
            )
        }
        refreshStorageStats(appCtx)
    }

    fun openUrl(context: Context, rawUrl: String) {
        val inviteCode = extractGroupInviteCode(rawUrl)
        if (inviteCode != null) {
            com.anongram.app.features.chats.group.invites.GroupInvitePreviewBus.show(inviteCode)
            return
        }
        ensureInitialized(context)
        val url = normalizeUrl(rawUrl)
        val host = extractHost(url)
        val useInApp = ChatTextSettingsStore.inAppBrowserEnabled.value
        val isExcluded = _state.value.excludedDomains.any { dom ->
            host == dom || host.endsWith(".$dom")
        }
        if (!useInApp || isExcluded) {
            openInDefaultBrowser(context, url)
            return
        }
        _state.update {
            it.copy(
                activeUrl = url,
                pageTitle = host.ifBlank { url },
                progress = 10,
                isLoading = true,
                isMinimized = false,
                isHistoryOpen = false,
                isBookmarksOpen = false
            )
        }
        recordHistory(context, url, host.ifBlank { url })
    }

    fun openInDefaultBrowser(context: Context, rawUrl: String) {
        val url = normalizeUrl(rawUrl)
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    fun openInlineMedia(preview: LinkPreviewData) {
        _state.update { it.copy(inlineMediaPreview = preview) }
    }

    fun closeInlineMedia() {
        _state.update { it.copy(inlineMediaPreview = null) }
    }

    fun navigateFromBar(context: Context, rawInput: String) {
        val query = rawInput.trim()
        if (query.isBlank()) return
        val looksLikeUrl = query.startsWith("http://", ignoreCase = true) ||
            query.startsWith("https://", ignoreCase = true) ||
            (!query.contains(' ') && query.contains('.') && !query.startsWith(".") && !query.endsWith("."))
        val target = if (looksLikeUrl) {
            normalizeUrl(query)
        } else {
            _state.value.searchEngine.searchUrl + URLEncoder.encode(query, "UTF-8")
        }
        openUrl(context, target)
    }

    fun updatePageProgress(url: String?, title: String?, progress: Int) {
        _state.update { st ->
            if (st.activeUrl == null) st
            else {
                val cleanTitle = title?.takeIf { it.isNotBlank() } ?: st.pageTitle
                st.copy(
                    activeUrl = url?.takeIf { it.startsWith("http") } ?: st.activeUrl,
                    pageTitle = cleanTitle,
                    progress = progress.coerceIn(0, 100),
                    isLoading = progress in 1..99
                )
            }
        }
    }

    fun onPageFinished(context: Context, url: String?, title: String?) {
        val finalUrl = url?.takeIf { it.startsWith("http") } ?: _state.value.activeUrl ?: return
        val finalTitle = title?.takeIf { it.isNotBlank() } ?: extractHost(finalUrl).ifBlank { finalUrl }
        _state.update {
            it.copy(
                activeUrl = finalUrl,
                pageTitle = finalTitle,
                progress = 100,
                isLoading = false
            )
        }
        recordHistory(context, finalUrl, finalTitle)
        refreshStorageStats(context)
    }

    fun minimize() = _state.update { it.copy(isMinimized = true, isHistoryOpen = false, isBookmarksOpen = false, isSettingsOpen = false) }
    fun expand() = _state.update { it.copy(isMinimized = false) }
    fun close() = _state.update {
        it.copy(
            activeUrl = null,
            pageTitle = "",
            progress = 0,
            isLoading = false,
            isMinimized = false,
            isHistoryOpen = false,
            isBookmarksOpen = false
        )
    }

    fun triggerReload() = _state.update { it.copy(reloadNonce = it.reloadNonce + 1L) }

    fun openSettings(context: Context) {
        ensureInitialized(context)
        refreshStorageStats(context)
        _state.update { it.copy(isSettingsOpen = true, isHistoryOpen = false, isBookmarksOpen = false) }
    }

    fun closeSettings() = _state.update { it.copy(isSettingsOpen = false) }

    fun openHistory(context: Context) {
        ensureInitialized(context)
        _state.update { it.copy(isHistoryOpen = true, isBookmarksOpen = false) }
    }

    fun closeHistory() = _state.update { it.copy(isHistoryOpen = false) }

    fun openBookmarks(context: Context) {
        ensureInitialized(context)
        _state.update { it.copy(isBookmarksOpen = true, isHistoryOpen = false) }
    }

    fun closeBookmarks() = _state.update { it.copy(isBookmarksOpen = false) }

    fun toggleCurrentBookmark(context: Context) {
        val url = _state.value.activeUrl ?: return
        val title = _state.value.pageTitle.ifBlank { extractHost(url) }
        val current = _state.value.bookmarks
        val exists = current.any { it.url == url }
        val updated = if (exists) {
            current.filterNot { it.url == url }
        } else {
            listOf(BrowserPageEntry(url = url, title = title)) + current.take(199)
        }
        _state.update { it.copy(bookmarks = updated) }
        saveEntries(context, KEY_BOOKMARKS, updated)
    }

    fun removeBookmark(context: Context, url: String) {
        val updated = _state.value.bookmarks.filterNot { it.url == url }
        _state.update { it.copy(bookmarks = updated) }
        saveEntries(context, KEY_BOOKMARKS, updated)
    }

    fun clearHistory(context: Context) {
        _state.update { it.copy(history = emptyList()) }
        saveEntries(context, KEY_HISTORY, emptyList())
    }

    fun addExcludedDomain(context: Context, rawDomain: String) {
        val clean = extractHost(normalizeUrl(rawDomain))
        if (clean.isBlank()) return
        val updated = (_state.value.excludedDomains + clean).distinct()
        _state.update { it.copy(excludedDomains = updated) }
        saveStrings(context, KEY_EXCLUDED, updated)
    }

    fun removeExcludedDomain(context: Context, domain: String) {
        val updated = _state.value.excludedDomains.filterNot { it == domain }
        _state.update { it.copy(excludedDomains = updated) }
        saveStrings(context, KEY_EXCLUDED, updated)
    }

    fun setSearchEngine(context: Context, engine: BrowserSearchEngine) {
        _state.update { it.copy(searchEngine = engine) }
        if (AnonGramEncryptedDb.isUnlocked()) {
            ioScope.launch { SecureKvDao.put("browser.$KEY_SEARCH_ENGINE", engine.name) }
        } else {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_SEARCH_ENGINE, engine.name)
                .apply()
        }
    }

    fun clearCookies(context: Context) {
        val appCtx = context.applicationContext
        runCatching {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            val defaultDir = File(appCtx.dataDir, "app_webview/Default")
            listOf("Cookies", "Cookies-journal").forEach { name ->
                val f = File(defaultDir, name)
                if (f.exists()) f.delete()
            }
        }
        refreshStorageStats(appCtx)
    }

    fun clearCache(context: Context) {
        val appCtx = context.applicationContext
        runCatching {
            WebStorage.getInstance().deleteAllData()
            WebView(appCtx).apply {
                clearCache(true)
                destroy()
            }
            val webCacheDir = File(appCtx.cacheDir, "WebView")
            if (webCacheDir.exists()) webCacheDir.deleteRecursively()
            val appWebViewCache = File(appCtx.dataDir, "app_webview/Default/Cache")
            if (appWebViewCache.exists()) appWebViewCache.deleteRecursively()
        }
        refreshStorageStats(appCtx)
    }

    fun refreshStorageStats(context: Context) {
        val appCtx = context.applicationContext
        val webViewDir = File(appCtx.dataDir, "app_webview")
        val cookiesFile = File(webViewDir, "Default/Cookies")
        val cookieBytes = if (cookiesFile.exists()) cookiesFile.length() else 0L
        val cacheDir = File(appCtx.cacheDir, "WebView")
        val cacheBytes = dirSize(cacheDir) + dirSize(File(webViewDir, "Default/Cache"))
        _state.update { it.copy(cookieSizeBytes = cookieBytes, cacheSizeBytes = cacheBytes) }
    }

    private fun recordHistory(context: Context, url: String, title: String) {
        val current = _state.value.history
        val deduped = current.filterNot { it.url == url }
        val updated = (listOf(BrowserPageEntry(url = url, title = title)) + deduped).take(200)
        _state.update { it.copy(history = updated) }
        saveEntries(context, KEY_HISTORY, updated)
    }

    private fun dirSize(dir: File): Long {
        if (!dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        return dir.listFiles()?.sumOf { dirSize(it) } ?: 0L
    }

    private fun normalizeUrl(raw: String): String {
        val t = raw.trim()
        return if (t.startsWith("http://", true) || t.startsWith("https://", true)) t else "https://$t"
    }

    fun extractHost(url: String): String =
        runCatching { Uri.parse(url).host?.lowercase()?.removePrefix("www.") }.getOrNull().orEmpty()

    private fun saveEntries(context: Context, key: String, list: List<BrowserPageEntry>) {
        val arr = JSONArray()
        list.forEach { e ->
            arr.put(
                JSONObject().apply {
                    put("url", e.url)
                    put("title", e.title)
                    put("ts", e.timestampMs)
                }
            )
        }
        val json = arr.toString()
        if (AnonGramEncryptedDb.isUnlocked()) {
            ioScope.launch { SecureKvDao.put("browser.$key", json) }
        } else {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(key, json)
                .apply()
        }
    }

    private fun parseEntries(raw: String?): List<BrowserPageEntry> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val url = o.optString("url")
                if (url.isBlank()) null
                else BrowserPageEntry(url, o.optString("title", url), o.optLong("ts"))
            }
        }.getOrDefault(emptyList())
    }

    private fun saveStrings(context: Context, key: String, list: List<String>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        val json = arr.toString()
        if (AnonGramEncryptedDb.isUnlocked()) {
            ioScope.launch { SecureKvDao.put("browser.$key", json) }
        } else {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(key, json)
                .apply()
        }
    }

    private fun parseStrings(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it.isNotBlank() } }
        }.getOrDefault(emptyList())
    }

    private fun syncAndMigrateWithDb(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val keys = listOf(KEY_HISTORY, KEY_BOOKMARKS, KEY_EXCLUDED, KEY_SEARCH_ENGINE)
        var migrated = false
        keys.forEach { k ->
            val v = prefs.getString(k, null)
            if (!v.isNullOrEmpty() && SecureKvDao.get("browser.$k") == null) {
                SecureKvDao.put("browser.$k", v)
                migrated = true
            }
        }
        if (migrated) {
            prefs.edit().clear().apply()
        }
        val history = parseEntries(SecureKvDao.get("browser.$KEY_HISTORY"))
        val bookmarks = parseEntries(SecureKvDao.get("browser.$KEY_BOOKMARKS"))
        val excluded = parseStrings(SecureKvDao.get("browser.$KEY_EXCLUDED"))
        val engineName = SecureKvDao.get("browser.$KEY_SEARCH_ENGINE")
        val engine = BrowserSearchEngine.entries.firstOrNull { it.name == engineName } ?: _state.value.searchEngine

        _state.update { current ->
            current.copy(
                history = if (history.isNotEmpty()) history else current.history,
                bookmarks = if (bookmarks.isNotEmpty()) bookmarks else current.bookmarks,
                excludedDomains = if (excluded.isNotEmpty()) excluded else current.excludedDomains,
                searchEngine = engine
            )
        }
    }

    private fun extractGroupInviteCode(rawUrl: String): String? {
        if (com.anongram.app.features.chats.group.crypto.GroupTrustedInvite.isTrustedLink(rawUrl)) return rawUrl
        val uri = runCatching { Uri.parse(rawUrl.trim()) }.getOrNull() ?: return null
        val host = uri.host?.lowercase().orEmpty()
        if (host != "api.anongram.kairat.engineer" && host != "anongram.kairat.engineer" && host != "anongram.me") {
            return null
        }
        val path = uri.path.orEmpty().trim()
        if (path.startsWith("/+")) {
            return path.removePrefix("/+").trim().takeIf { it.isNotBlank() }
        }
        val singleSeg = path.removePrefix("/").trim()
        if (singleSeg.isNotBlank() &&
            !singleSeg.contains('/') &&
            singleSeg !in setOf("q", "api", "ws", "health", "assets", "static") &&
            singleSeg.length >= 5
        ) {
            return "@$singleSeg"
        }
        return null
    }
}
