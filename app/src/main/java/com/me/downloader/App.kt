package com.me.downloader

import android.app.Application
import android.util.Log
import com.yausername.aria2c.Aria2c
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        try {
            YoutubeDL.getInstance().init(this)
            FFmpeg.getInstance().init(this)
        } catch (e: Exception) {
            Log.e("App", "init failed", e)
        }
        try {
            Aria2c.getInstance().init(this)
        } catch (e: Throwable) {
            Log.e("App", "aria2c init failed", e)
        }
    }
}
