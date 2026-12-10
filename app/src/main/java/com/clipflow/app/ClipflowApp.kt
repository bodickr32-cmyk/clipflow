package com.clipflow.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.clipflow.app.data.Store
import com.clipflow.app.net.Http
import com.clipflow.app.net.TikTokApi

class ClipflowApp : Application() {
    lateinit var store: Store
        private set
    val http: Http by lazy { Http(store) }
    val api: TikTokApi by lazy { TikTokApi(http, store) }

    override fun onCreate() {
        super.onCreate()
        instance = this
        store = Store(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_UPLOADS, "Публикации", NotificationManager.IMPORTANCE_HIGH)
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_WORK, "Фоновая нарезка", NotificationManager.IMPORTANCE_LOW)
        )
    }

    companion object {
        const val CHANNEL_UPLOADS = "posts"
        const val CHANNEL_WORK = "work"
        lateinit var instance: ClipflowApp
            private set
    }
}
