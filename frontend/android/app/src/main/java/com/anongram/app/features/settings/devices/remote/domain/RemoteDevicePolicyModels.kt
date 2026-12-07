package com.anongram.app.features.settings.devices.remote.domain

import org.json.JSONObject

/**
 * Гранулярная политика удалённого управления для конкретного связанного устройства.
 *
 * Мастер-устройство всегда имеет [ALL_ALLOWED].
 * Новые связанные устройства по умолчанию получают [DEFAULT_LINKED]
 * (`canManageDevices = false`, остальные базовые и рабочие права = `true`).
 */
data class DeviceRemotePolicy(
    val canManageDevices: Boolean = false,
    val acceptCalls: Boolean = true,
    val canSend: Boolean = true,
    val canDeleteMessages: Boolean = true,
    val canClearHistory: Boolean = true,
    val canForwardMessages: Boolean = true,
    val canDeleteContacts: Boolean = true,
    val canEditContacts: Boolean = true,
    val canEditPrivacy: Boolean = true,
    val canEditProfile: Boolean = true,
    val canEditAvatars: Boolean = true,
    /** Разрешена ли E2EE-синхронизация черновиков по WebSocket для этого устройства (по умолчанию ВЫКЛ). */
    val canSyncDrafts: Boolean = false,
    /** Unix-время (сек), когда это устройство автоматически отключится и его БД очистится (`0L` = без таймера). */
    val sessionExpiresAtSec: Long = 0L,
    val policyVersion: Long = 0L
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("canManageDevices", canManageDevices)
        put("acceptCalls", acceptCalls)
        put("canSend", canSend)
        put("canDeleteMessages", canDeleteMessages)
        put("canClearHistory", canClearHistory)
        put("canForwardMessages", canForwardMessages)
        put("canDeleteContacts", canDeleteContacts)
        put("canEditContacts", canEditContacts)
        put("canEditPrivacy", canEditPrivacy)
        put("canEditProfile", canEditProfile)
        put("canEditAvatars", canEditAvatars)
        put("canSyncDrafts", canSyncDrafts)
        put("sessionExpiresAtSec", sessionExpiresAtSec)
        put("policyVersion", policyVersion)
    }

    fun toJsonString(): String = toJson().toString()

    companion object {
        const val MAX_TIMER_DAYS: Int = 60
        const val MAX_TIMER_SECONDS: Long = MAX_TIMER_DAYS.toLong() * 86_400L

        fun clampTimerDurationSec(days: Int, hours: Int, minutes: Int, seconds: Int): Long {
            val d = days.coerceIn(0, MAX_TIMER_DAYS).toLong()
            val h = hours.coerceIn(0, 23).toLong()
            val m = minutes.coerceIn(0, 59).toLong()
            val s = seconds.coerceIn(0, 59).toLong()
            val total = d * 86_400L + h * 3_600L + m * 60L + s
            return total.coerceIn(0L, MAX_TIMER_SECONDS)
        }

        val ALL_ALLOWED = DeviceRemotePolicy(
            canManageDevices = true,
            acceptCalls = true,
            canSend = true,
            canDeleteMessages = true,
            canClearHistory = true,
            canForwardMessages = true,
            canDeleteContacts = true,
            canEditContacts = true,
            canEditPrivacy = true,
            canEditProfile = true,
            canEditAvatars = true,
            canSyncDrafts = true,
            sessionExpiresAtSec = 0L,
            policyVersion = Long.MAX_VALUE
        )

        val DEFAULT_LINKED = DeviceRemotePolicy(
            canManageDevices = false,
            acceptCalls = true,
            canSend = true,
            canDeleteMessages = true,
            canClearHistory = true,
            canForwardMessages = true,
            canDeleteContacts = true,
            canEditContacts = true,
            canEditPrivacy = true,
            canEditProfile = true,
            canEditAvatars = true,
            canSyncDrafts = false,
            sessionExpiresAtSec = 0L,
            policyVersion = 0L
        )

        fun fromJson(
            obj: JSONObject?,
            fallbackCanManage: Boolean = false,
            fallbackAcceptCalls: Boolean = true,
            fallbackCanSend: Boolean = true,
            fallbackCanDeleteEveryone: Boolean = true
        ): DeviceRemotePolicy {
            if (obj == null) {
                return DeviceRemotePolicy(
                    canManageDevices = fallbackCanManage,
                    acceptCalls = fallbackAcceptCalls,
                    canSend = fallbackCanSend,
                    canDeleteMessages = fallbackCanDeleteEveryone
                )
            }
            return DeviceRemotePolicy(
                canManageDevices = obj.optBoolean("canManageDevices", fallbackCanManage),
                acceptCalls = obj.optBoolean("acceptCalls", fallbackAcceptCalls),
                canSend = obj.optBoolean("canSend", fallbackCanSend),
                canDeleteMessages = obj.optBoolean(
                    "canDeleteMessages",
                    obj.optBoolean("canDeleteEveryone", fallbackCanDeleteEveryone)
                ),
                canClearHistory = obj.optBoolean("canClearHistory", true),
                canForwardMessages = obj.optBoolean("canForwardMessages", true),
                canDeleteContacts = obj.optBoolean("canDeleteContacts", true),
                canEditContacts = obj.optBoolean("canEditContacts", true),
                canEditPrivacy = obj.optBoolean("canEditPrivacy", true),
                canEditProfile = obj.optBoolean("canEditProfile", true),
                canEditAvatars = obj.optBoolean("canEditAvatars", true),
                canSyncDrafts = obj.optBoolean("canSyncDrafts", false),
                sessionExpiresAtSec = obj.optLong("sessionExpiresAtSec", 0L).coerceAtLeast(0L),
                policyVersion = obj.optLong("policyVersion", 0L)
            )
        }

        fun fromJsonString(
            raw: String?,
            fallbackCanManage: Boolean = false,
            fallbackAcceptCalls: Boolean = true,
            fallbackCanSend: Boolean = true,
            fallbackCanDeleteEveryone: Boolean = true
        ): DeviceRemotePolicy {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty() || trimmed == "{}") {
                return DeviceRemotePolicy(
                    canManageDevices = fallbackCanManage,
                    acceptCalls = fallbackAcceptCalls,
                    canSend = fallbackCanSend,
                    canDeleteMessages = fallbackCanDeleteEveryone
                )
            }
            val parsed = runCatching { JSONObject(trimmed) }.getOrNull()
            return fromJson(
                obj = parsed,
                fallbackCanManage = fallbackCanManage,
                fallbackAcceptCalls = fallbackAcceptCalls,
                fallbackCanSend = fallbackCanSend,
                fallbackCanDeleteEveryone = fallbackCanDeleteEveryone
            )
        }
    }
}
