package com.anongram.app.features.chats.common

import com.anongram.app.features.chats.messages.domain.MessageAttachment

/**
 * Стратегия чат-сессии (Паттерн «Стратегия»).
 *
 * Direct / Group / OTP-Burn — независимые классы-стратегии. Карточка, панели
 * управления и экран чата рендерятся чисто полиморфно по свойствам интерфейса —
 * без ветвлений по типу сессии. Новые типы чатов добавляются как новый класс,
 * не затрагивая существующий UI.
 */
interface IChatSession {
    val id: String
    val title: String
    val fingerprint: String
    val lastMessagePreview: String
    val lastMessageEpochMs: Long
    val unreadCount: Int
    val isPinned: Boolean
    val isOnline: Boolean
    val isArchived: Boolean

    /** Вложение последнего сообщения (если было) для рендеринга миниатюр в списке чатов. */
    val lastMessageAttachment: MessageAttachment? get() = null

    /** Уровень криптозащиты сессии. */
    val tier: ChatSecurityTier

    /** Короткая строка о шифровании для подписи карточки и шапки чата. */
    val securityLabel: String get() = tier.label

    /** Семантический глиф аватара стратегии; UI маппит его в иконку/монограмму. */
    val avatarGlyph: SessionGlyph

    /** Монограмма для глифа MONOGRAM; null для иконных глифов. */
    val avatarMonogram: String? get() = null

    /** Реальное фото аватара (локальный ресурс), если установлено у собеседника. */
    val avatarResId: Int? get() = null

    /** Спецификация или URI аватара собеседника (`img|<b64>`, `emoji|...`, `vault://`). */
    val avatarUri: String? get() = null

    /** Альбом аватаров собеседника (для перелистывания в профиле и полноэкранном просмотре). */
    val avatarResIds: List<Int> get() = listOfNotNull(avatarResId)

    /** true — удаление необратимо (физический OTP-пад). */
    val burnsWithEmbers: Boolean get() = false

    /** Подпись разрушительного действия в диалоге подтверждения. */
    val deleteActionLabel: String get() = "Удалить чат"

    /** Остаток страниц OTP-пада; актуально только для OTP-стратегии. */
    val padPagesLeft: Int? get() = null

    /**
     * Момент окончания мьюта: null — уведомления включены,
     * 0L — навсегда, иначе epoch millis.
     */
    val mutedUntil: Long?

    val isMuted: Boolean get() = mutedUntil?.let { it == 0L || it > System.currentTimeMillis() } == true

    fun withPinned(pinned: Boolean): IChatSession
    fun withArchived(archived: Boolean): IChatSession
    fun withMutedUntil(untilEpochMs: Long?): IChatSession

    /** Локальная очистка истории: превью и счётчик непрочитанных сбрасываются. */
    fun withHistoryCleared(): IChatSession

    /** Обновление последнего сообщения (текст, дата, вложение). */
    fun withLastMessage(
        preview: String,
        epochMs: Long,
        attachment: MessageAttachment? = null
    ): IChatSession
}
