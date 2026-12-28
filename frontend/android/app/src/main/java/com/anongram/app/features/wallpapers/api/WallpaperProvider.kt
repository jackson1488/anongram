package com.anongram.app.features.wallpapers.api

import com.anongram.app.features.wallpapers.model.ResolvedWallpaper
import kotlinx.coroutines.flow.Flow

/**
 * Публичный контракт модуля обоев с экраном чата.
 * Чат подписывается на поток обоев по chatId и может сбросить их к дефолту.
 */
interface WallpaperProvider {
    companion object {
        const val COMMON_CHAT_ID = "__common__"
    }

    /**
     * Подписка на текущие разрешённые обои для указанного чата.
     * Применяет цепочку приоритетов: обои чата -> общие обои -> дефолт.
     * Если для чата выбрано «Без темы», общие обои НЕ подставляются.
     */
    fun observe(chatId: String): Flow<ResolvedWallpaper>

    /** Current cached resolution, or null while disk state is loading. */
    fun currentResolved(chatId: String): ResolvedWallpaper? = null

    /**
     * Сброс персональных обоев чата (возврат к общим или дефолтным).
     */
    suspend fun reset(chatId: String)
}
