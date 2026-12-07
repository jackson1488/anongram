package com.anongram.app.features.transfer

/**
 * Явное состояние канала синхронизации без эвристических таймеров.
 */
enum class SyncChannelState {
    CONNECTING,
    AUTHED,
    DEGRADED,
    OFFLINE
}

/**
 * Дедупликатор и фильтр порядка конвертов по `serverSeq` и `clientMsgId`.
 * Игнорирует дубли и устаревшие пакеты, которые могли прийти по HTTP после WS или при реконнекте.
 */
class SyncEnvelopeDeduplicator(
    initialSeq: Long = 0L,
    private val maxRecentIds: Int = 2048
) {
    @Volatile
    var lastAppliedSeq: Long = initialSeq
        private set

    private val seenIds = LinkedHashSet<String>()
    private val seenSeqs = LinkedHashSet<Long>()

    @Synchronized
    fun restoreSeq(seq: Long) {
        if (seq > lastAppliedSeq) {
            lastAppliedSeq = seq
        }
    }

    /**
     * Проверяет, был ли этот конкретный конверт уже успешно применён.
     * НЕ отбрасывает непрочитанные конверты с меньшим `serverSeq`, чтобы out-of-order пакеты
     * никогда не терялись.
     */
    @Synchronized
    fun isDuplicate(serverSeq: Long, clientMsgId: String?): Boolean {
        val cleanId = clientMsgId?.trim()?.takeIf { it.isNotEmpty() }
        if (serverSeq > 0L && seenSeqs.contains(serverSeq)) return true
        if (cleanId != null && seenIds.contains(cleanId)) return true
        return false
    }

    /**
     * Помечает конверт применённым СТРОГО ПОСЛЕ успешной записи в локальную SQLCipher БД.
     */
    @Synchronized
    fun markApplied(serverSeq: Long, clientMsgId: String?) {
        val cleanId = clientMsgId?.trim()?.takeIf { it.isNotEmpty() }
        if (serverSeq > 0L) {
            seenSeqs.add(serverSeq)
            if (serverSeq > lastAppliedSeq) {
                lastAppliedSeq = serverSeq
            }
        }
        if (cleanId != null) {
            seenIds.add(cleanId)
        }
        trimSeenIfNeeded()
    }

    @Synchronized
    fun shouldApply(serverSeq: Long, clientMsgId: String?): Boolean {
        if (isDuplicate(serverSeq, clientMsgId)) return false
        markApplied(serverSeq, clientMsgId)
        return true
    }

    private fun trimSeenIfNeeded() {
        while (seenIds.size > maxRecentIds) {
            val it = seenIds.iterator()
            if (it.hasNext()) {
                it.next()
                it.remove()
            } else {
                break
            }
        }
        while (seenSeqs.size > maxRecentIds) {
            val it = seenSeqs.iterator()
            if (it.hasNext()) {
                it.next()
                it.remove()
            } else {
                break
            }
        }
    }
}
