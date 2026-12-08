package com.anongram.app.features.chats.group.data

import com.anongram.app.features.chats.group.domain.IGroupRepository

/**
 * Совместимый алиас для [DbGroupRepository]. Все операции автоматически сохраняются в SQLCipher и синхронизируются.
 */
object InMemoryGroupRepository : IGroupRepository by DbGroupRepository
