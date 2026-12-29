package com.anongram.app.features.chats.media.voice.stt.tinyasr

import android.content.Context
import com.anongram.app.features.settings.data_storage.domain.InstalledModuleStorageItem
import java.io.File

/** Only files belonging to TinyASR; no chat/audio data is touched. */
object TinyAsrStorage {
    const val GROUP="tinyasr"
    private const val ENGINE="mod_tinyasr_engine"
    private const val PACK="mod_tinyasr_pack_"

    fun title(pack:TinyAsrPack,ru:Boolean):String=when(pack) {
        TinyAsrCatalog.vad -> if(ru)"Детектор речи" else "Voice activity detector"
        TinyAsrCatalog.lid -> if(ru)"Автоопределение языка" else "Language identification"
        TinyAsrCatalog.para -> if(ru)"Пунктуация и абзацы" else "Punctuation and paragraphs"
        else -> pack.languageCodes.map { TinyAsrAssets.languageLabel(it,ru) }.distinct().joinToString(", ")
    }

    private fun size(file:File):Long=
        if(file.isFile)file.length() else file.listFiles()?.sumOf(::size)?:0L

    fun items(context:Context,ru:Boolean):List<InstalledModuleStorageItem> = buildList {
        TinyAsrModuleManager.storageFile(context)?.takeIf{it.isFile}?.let { f ->
            add(InstalledModuleStorageItem(ENGINE,if(ru)"Нативный движок" else "Native engine",
                "TinyASR",f.absolutePath,size(f),GROUP))
        }
        for(pack in TinyAsrAssets.packs) {
            val folder=TinyAsrAssets.storageDirectory(context,pack)
            val bytes=size(folder)
            if(bytes>0L) add(InstalledModuleStorageItem(PACK+pack.filename,title(pack,ru),
                pack.filename,folder.absolutePath,bytes,GROUP))
        }
    }

    fun deleteItem(context:Context,id:String) {
        TinyAsrBootstrap.markManuallyManaged(context)
        if(id==ENGINE) TinyAsrModuleManager.deleteNative(context)
        else if(id.startsWith(PACK)) TinyAsrAssets.packs.firstOrNull{PACK+it.filename==id}
            ?.let{TinyAsrAssets.deletePack(context,it)}
    }

    suspend fun deleteAll(context:Context) {
        TinyAsrBootstrap.markManuallyManaged(context)
        TinyAsrAssets.deleteAll(context)
        TinyAsrModuleManager.cancelAndDelete(context)
    }
}
