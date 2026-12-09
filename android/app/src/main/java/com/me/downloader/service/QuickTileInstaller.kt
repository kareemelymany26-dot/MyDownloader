package com.me.downloader.service

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat

/** Requests the system's explicit add-tile confirmation on Android 13+. */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
object QuickTileInstaller {
    fun requestAdd(context: Context, onResult: (Int) -> Unit) {
        val manager = context.getSystemService(StatusBarManager::class.java) ?: return
        manager.requestAddTileService(
            ComponentName(context, QuickDownloadTileService::class.java),
            context.getString(com.me.downloader.R.string.quick_tile_label),
            Icon.createWithResource(context, com.me.downloader.R.drawable.ic_app_logo),
            ContextCompat.getMainExecutor(context),
            onResult
        )
    }
}
