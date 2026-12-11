package com.clipflow.app.work

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.clipflow.app.ClipflowApp
import com.clipflow.app.R
import com.clipflow.app.data.Clip
import com.clipflow.app.maker.Maker
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/**
 * Scheduled autopilot: YouTube search → download the most viewed → cut clips → put them in the posting
 * queue, one clip per account in turn, spaced by the chosen gap. Posting itself is the usual queue
 * (auto-poster on an unlocked phone, otherwise a notification).
 */
class AutopilotWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val app = ClipflowApp.instance
        val store = app.store
        val s = store.current.maker
        if (!s.autoEnabled && !inputData.getBoolean(KEY_FORCE, false)) return Result.success()
        if (s.searchQuery.isBlank()) { note("Автопилот: не задан поисковый запрос во вкладке «Нарезка»"); return Result.success() }
        val accounts = store.current.accounts
            .filter { s.autoAccounts.isEmpty() || it.openId in s.autoAccounts }
            .map { it.openId }
        if (accounts.isEmpty()) { note("Автопилот: нет аккаунтов для публикации"); return Result.success() }

        // Downloading and cutting can take longer than a plain background job may run: ask to run in the
        // foreground (with a notification). If Android refuses that from the background, go on anyway.
        runCatching { setForeground(foregroundInfo("Автопилот: ищу и нарезаю ролики")) }

        val files = try {
            Maker.autopilotNow(applicationContext, s.autoClips)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            note("Автопилот: ${e.message ?: "ошибка"}")
            return Result.success() // try again at the next run, not in a tight loop
        }

        val now = System.currentTimeMillis()
        val caption = store.current.lastCaption
        val clips = files.mapIndexed { k, f ->
            Clip(
                UUID.randomUUID().toString(), Maker.uriFor(applicationContext, f).toString(), f.name,
                caption, accounts[k % accounts.size], now + 2 * 60_000L + k * s.autoGapMin * 60_000L,
            )
        }
        store.addClips(clips)
        clips.forEach { UploadWorker.schedule(applicationContext, it) }
        note("Автопилот: нарезано ${clips.size}, поставлено в очередь на ${accounts.size} акк. с шагом ${s.autoGapMin} мин")
        return Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo("Автопилот: ищу и нарезаю ролики")

    private fun foregroundInfo(text: String): ForegroundInfo {
        val n = NotificationCompat.Builder(applicationContext, ClipflowApp.CHANNEL_WORK)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Clipflow")
            .setContentText(text)
            .setOngoing(true)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(NOTE_WORK, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(NOTE_WORK, n)
    }

    private fun note(text: String) {
        com.clipflow.app.net.Telegram.event(text)
        if (ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) return
        val n = NotificationCompat.Builder(applicationContext, ClipflowApp.CHANNEL_UPLOADS)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Автопилот")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(applicationContext).notify(NOTE_RESULT, n)
    }

    companion object {
        private const val NAME = "autopilot"
        /** one-off run asked for from the Telegram bot, even with the schedule off */
        const val KEY_FORCE = "force"
        private const val NOTE_WORK = 7301
        private const val NOTE_RESULT = 7302

        /** (Re)plans the periodic run from the current settings; call after any autopilot setting changes. */
        fun apply(ctx: Context) {
            val s = ClipflowApp.instance.store.current.maker
            val wm = WorkManager.getInstance(ctx)
            if (!s.autoEnabled) { wm.cancelUniqueWork(NAME); return }
            val req = PeriodicWorkRequestBuilder<AutopilotWorker>(s.autoEveryHours.toLong().coerceAtLeast(1), TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .setRequiresBatteryNotLow(true)
                        .setRequiresStorageNotLow(true)
                        .build()
                )
                .build()
            wm.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
        }
    }
}
