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
        // Clips queued before the alarm existed (or after a reboot, which clears alarms): arm them.
        val now = System.currentTimeMillis()
        store.current.clips.filter { it.status == com.clipflow.app.data.ClipStatus.QUEUED && it.scheduledAt > now }
            .forEach { com.clipflow.app.work.PostAlarm.set(this, it) }
        com.clipflow.app.work.TelegramService.apply(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_UPLOADS, "Публикации", NotificationManager.IMPORTANCE_HIGH)
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_WAKE, "Включение экрана для публикации", NotificationManager.IMPORTANCE_HIGH)
                .apply { setSound(null, null); enableVibration(false) }
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_WORK, "Фоновая нарезка", NotificationManager.IMPORTANCE_LOW)
        )
    }

    companion object {
        const val CHANNEL_UPLOADS = "posts"
        const val CHANNEL_WORK = "work"
        const val CHANNEL_WAKE = "wake"
        lateinit var instance: ClipflowApp
            private set
    }
}
