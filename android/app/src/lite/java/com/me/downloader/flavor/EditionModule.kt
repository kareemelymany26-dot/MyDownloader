package com.me.downloader.flavor

import android.content.Context
import com.me.downloader.data.download.AndroidNativeMuxerBridge
import com.me.downloader.data.download.MediaMuxerBridge

object EditionModule {
    fun init(context: Context) {
        // Lite edition requires no FFmpeg binary initialization
    }

    fun createMuxerBridge(): MediaMuxerBridge = AndroidNativeMuxerBridge()
}
