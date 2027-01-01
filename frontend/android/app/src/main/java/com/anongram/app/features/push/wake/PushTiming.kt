package com.anongram.app.features.push.wake

import android.os.SystemClock
import android.util.Log
import com.anongram.app.features.settings.dev.data.DevModeStore

internal object PushTiming {
    fun mark(event: String) {
        if (DevModeStore.isEnabled()) Log.d("AnonGramPushTiming", "$event ${SystemClock.elapsedRealtime()}")
    }
}
