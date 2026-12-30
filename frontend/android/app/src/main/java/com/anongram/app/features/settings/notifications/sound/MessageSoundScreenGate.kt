package com.anongram.app.features.settings.notifications.sound

/** Screen ownership is independent of read receipts and message transport.
 * An event may play only in the same visible conversation and visit. */
internal class MessageSoundScreenGate {
    private val visible=mutableMapOf<Any,String>()
    private var generation=0L

    @Synchronized
    fun update(owner:Any,chatId:String?):Boolean {
        val previous=visible[owner]
        if(previous==chatId)return false
        if(chatId==null)visible.remove(owner) else visible[owner]=chatId
        generation++
        return true
    }

    @Synchronized
    fun capture(chatId:String):Long? =
        generation.takeIf { chatId in visible.values }

    @Synchronized
    fun stillVisible(chatId:String,generationAtEnqueue:Long):Boolean =
        generation==generationAtEnqueue && chatId in visible.values
}
