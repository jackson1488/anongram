package com.anongram.app.features.push.wake

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
/** A wake hint only schedules the authenticated HTTP inbox worker. */
class AnonWakePushReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val appCtx = context.applicationContext
        when (action) {
            ACTION_UP_NEW_ENDPOINT -> {
                val endpoint = intent.getStringExtra("endpoint")?.trim().orEmpty()
                if (endpoint.isNotBlank()) {
                    AnonWakePushManager.saveEndpoint(appCtx, endpoint)
                }
            }
            ACTION_UP_UNREGISTERED -> {
                AnonWakePushManager.clearEndpoint(appCtx)
            }
            ACTION_UP_MESSAGE, ACTION_INTERNAL_WAKE -> {
                NotificationInboxSync.ensureStarted(appCtx)
                NotificationInboxSync.enqueue(appCtx)
            }
        }
    }

    companion object {
        const val ACTION_UP_NEW_ENDPOINT = "org.unifiedpush.android.connector.NEW_ENDPOINT"
        const val ACTION_UP_UNREGISTERED = "org.unifiedpush.android.connector.UNREGISTERED"
        const val ACTION_UP_MESSAGE = "org.unifiedpush.android.connector.MESSAGE"
        const val ACTION_INTERNAL_WAKE = "com.anongram.app.action.WAKE_PUSH_SYNC"

    }
}

object AnonWakePushManager {
    private const val PREFS_NAME = "anongram_wake_push"
    private const val KEY_ENDPOINT = "unified_push_endpoint"

    fun saveEndpoint(context: Context, endpoint: String) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ENDPOINT, endpoint)
            .apply()
    }

    fun getEndpoint(context: Context): String? =
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_ENDPOINT, null)
            ?.takeIf { it.isNotBlank() }

    fun clearEndpoint(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_ENDPOINT)
            .apply()
    }
}
