package com.anongram.app.features.chats.saved.data

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.Build
import com.anongram.app.MainActivity
import com.anongram.app.R

object SavedShortcut {
    const val ACTION = "com.anongram.app.OPEN_SAVED"
    fun request(context: Context, label: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return
        if (!manager.isRequestPinShortcutSupported) return
        val intent = Intent(context, MainActivity::class.java).setAction(ACTION).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val shortcut = ShortcutInfo.Builder(context,"anongram_saved").setShortLabel(label)
            .setIcon(Icon.createWithResource(context,R.drawable.ic_stat_anongram)).setIntent(intent).build()
        manager.requestPinShortcut(shortcut,null)
    }
}
