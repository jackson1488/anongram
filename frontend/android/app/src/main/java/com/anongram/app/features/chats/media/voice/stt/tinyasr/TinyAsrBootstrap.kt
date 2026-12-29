package com.anongram.app.features.chats.media.voice.stt.tinyasr

import android.content.Context
import com.anongram.app.features.settings.modules.data.TinyAsrSettingsStore
import com.anongram.app.features.settings.modules.data.ModulesSettingsStore
import com.anongram.app.features.settings.modules.data.VoiceSttEngine
import kotlinx.coroutines.*

/** Device-scoped, nonblocking initial preparation. Do not recreate files
 * deliberately removed by the user: recognition will fetch them on demand. */
object TinyAsrBootstrap {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private var job:Job?=null
    private const val PREFS="tinyasr_bootstrap_v1"
    private const val DONE="base_prepared_or_managed"

    @Synchronized
    fun start(context:Context) {
        val app=context.applicationContext
        val prefs=app.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
        if(prefs.getBoolean(DONE,false) || job?.isActive==true || !TinyAsrModuleManager.available)return
        TinyAsrSettingsStore.ensureInitialized(app)
        ModulesSettingsStore.ensureInitialized(app)
        if(!TinyAsrSettingsStore.state.value.liveEnabled && ModulesSettingsStore.state.value.voiceEngine!=VoiceSttEngine.TINY_ASR)return
        job=scope.launch {
            // Allow the sign-in/initial chat UI to finish rendering first.
            delay(2500)
            if(prefs.getBoolean(DONE,false))return@launch
            val engine=TinyAsrModuleManager.ensureNative(app,true)
            if(engine!=null && TinyAsrAssets.ensureBase(app)) {
                prefs.edit().putBoolean(DONE,true).apply()
            }
        }
    }

    @Synchronized
    fun markManuallyManaged(context:Context) {
        context.applicationContext.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
            .edit().putBoolean(DONE,true).apply()
        job?.cancel()
        job=null
    }
}
