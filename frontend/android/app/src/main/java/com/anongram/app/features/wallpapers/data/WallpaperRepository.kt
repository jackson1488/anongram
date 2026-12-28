package com.anongram.app.features.wallpapers.data

import com.anongram.app.features.wallpapers.api.WallpaperProvider
import com.anongram.app.features.wallpapers.model.ResolvedWallpaper
import com.anongram.app.features.wallpapers.model.Wallpaper
import com.anongram.app.features.wallpapers.model.WallpaperSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Интерфейс репозитория обоев, реализующий публичный контракт [WallpaperProvider].
 */
interface WallpaperRepository : WallpaperProvider {
    /**
     * Получить сырую запись обоев по chatId (null = общие).
     */
    suspend fun getWallpaper(chatId: String?): Wallpaper?

    /**
     * Сохранить персональные обои для чата или общие обои.
     */
    suspend fun saveWallpaper(wallpaper: Wallpaper)

    /**
     * Получить разрешённые обои однократно (с учётом приоритетов).
     */
    suspend fun getResolved(chatId: String): ResolvedWallpaper

    /**
     * Установить временные обои для мгновенного живого превью за окном выбора (не сохраняя в БД).
     * Передача null сбрасывает живое превью к сохранённым обоям.
     */
    fun setPreview(chatId: String, preview: ResolvedWallpaper?)
}

/**
 * Локальная реализация репозитория обоев.
 * Обеспечивает строгие приоритеты:
 * 1. Обои конкретного чата.
 *    - Если выбрано «None» (Без темы) -> явно пустой фон, общие обои НЕ применяются.
 * 2. Общие обои приложения (chatId == null).
 * 3. Дефолтные обои (ResolvedWallpaper.Default).
 */
class LocalWallpaperRepository(
    private val storage: WallpaperStorage,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) : WallpaperRepository {

    private val mutex = Mutex()
    private val state = MutableStateFlow(WallpaperSnapshot())

    init {
        scope.launch { loadInitial() }
    }

    private suspend fun loadInitial() = mutex.withLock {
        val list = try {
            storage.getAll()
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: Exception) {
            emptyList()
        }
        val loaded = list.associateBy { it.chatId ?: WallpaperSnapshot.COMMON }
        state.update { it.copy(wallpapers = loaded, loaded = true) }
    }

    override fun setPreview(chatId: String, preview: ResolvedWallpaper?) {
        state.update { current ->
            current.copy(previews = if (preview == null) current.previews - chatId
                else current.previews + (chatId to preview))
        }
    }

    override fun currentResolved(chatId: String): ResolvedWallpaper? = state.value.resolve(chatId)

    override fun observe(chatId: String): Flow<ResolvedWallpaper> =
        state.map { it.resolve(chatId) }.filterNotNull().distinctUntilChanged()

    override suspend fun getResolved(chatId: String): ResolvedWallpaper =
        currentResolved(chatId) ?: observe(chatId).first()

    override suspend fun getWallpaper(chatId: String?): Wallpaper? {
        val key = chatId ?: WallpaperSnapshot.COMMON
        return state.value.wallpapers[key] ?: storage.getWallpaper(chatId)
    }

    override suspend fun saveWallpaper(wallpaper: Wallpaper) {
        mutex.withLock {
            storage.saveWallpaper(wallpaper)
            val key = wallpaper.chatId ?: WallpaperSnapshot.COMMON
            state.update { it.copy(wallpapers = it.wallpapers + (key to wallpaper)) }
        }
    }

    override suspend fun reset(chatId: String) {
        mutex.withLock {
            storage.deleteForChat(chatId)
            state.update { it.copy(wallpapers = it.wallpapers - chatId) }
        }
    }

}

/** Persisted and preview state must be observed together, never as two independent flows. */
internal data class WallpaperSnapshot(
    val wallpapers: Map<String, Wallpaper> = emptyMap(),
    val previews: Map<String, ResolvedWallpaper> = emptyMap(),
    val loaded: Boolean = false
) {
    fun resolve(chatId: String): ResolvedWallpaper? {
        previews[chatId]?.let { return it }
        if (!loaded) return null
        val wallpaper = wallpapers[chatId] ?: wallpapers[COMMON] ?: return ResolvedWallpaper.Default
        return if (wallpaper.source is WallpaperSource.None) ResolvedWallpaper.Empty else wallpaper.toResolved()
    }

    companion object { const val COMMON = WallpaperProvider.COMMON_CHAT_ID }
}
