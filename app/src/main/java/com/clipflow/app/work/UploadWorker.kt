package com.clipflow.app.work

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.clipflow.app.ClipflowApp
import com.clipflow.app.R
import com.clipflow.app.data.AccountKind
import com.clipflow.app.data.Clip
import com.clipflow.app.share.AutoPostService
import com.clipflow.app.share.PostActivity
import com.clipflow.app.data.ClipStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Uploads one queued clip to its account's TikTok inbox at the scheduled time. */
class UploadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    /** Needed for expedited work on Android 11 and older (started by [PostAlarmReceiver]). */
    override suspend fun getForegroundInfo(): androidx.work.ForegroundInfo {
        val n = NotificationCompat.Builder(applicationContext, ClipflowApp.CHANNEL_WORK)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Публикация ролика")
            .setOngoing(true)
            .build()
        return if (android.os.Build.VERSION.SDK_INT >= 29)
            androidx.work.ForegroundInfo(7304, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else androidx.work.ForegroundInfo(7304, n)
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext as ClipflowApp
        val store = app.store
        val id = inputData.getString(KEY_CLIP) ?: return@withContext Result.failure()
        val clip = store.clip(id) ?: return@withContext Result.success()
        if (clip.status == ClipStatus.IN_DRAFTS || clip.status == ClipStatus.SENT) return@withContext Result.success()

        val acc = store.account(clip.accountOpenId)
        if (acc == null || acc.kind == AccountKind.APP) {
            // No API: remind at the scheduled time; tapping the notification opens the clip in the TikTok app.
            store.updateClip(id) { it.copy(status = ClipStatus.READY, error = null) }
            val name = acc?.displayName?.let { "@$it" } ?: "нужный аккаунт"
            notify(
                clip,
                "Пора публиковать в $name. Нажмите — ролик откроется в TikTok, подпись уже будет скопирована.",
                PendingIntent.getActivity(
                    applicationContext, clip.id.hashCode(), PostActivity.intent(applicationContext, clip.id),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
                priority = true,
            )
            // With auto-posting on, the accessibility service lets Clipflow open TikTok by itself
            // (Android allows it for apps with an enabled accessibility service). On a locked phone it wakes the
            // screen and types the PIN the user saved (or just swipes past a lock screen without one).
            if (AutoPostService.isEnabled(applicationContext) && com.clipflow.app.share.ScreenUnlock.canGetIn(applicationContext)) {
                // Straight into the auto-poster's queue: several clips due at once (one video → two accounts)
                // are posted one after another. Starting the trampoline activity twice at the same moment
                // lost the second one.
                val handle = acc?.takeIf { it.kind == AccountKind.APP }?.displayName
                if (!AutoPostService.enqueue(clip.id, clip.caption, Uri.parse(clip.uri), handle)) {
                    runCatching { applicationContext.startActivity(PostActivity.intent(applicationContext, clip.id)) }
                }
            }
            return@withContext Result.success()
        }

        try {
            store.updateClip(id) { it.copy(status = ClipStatus.UPLOADING, error = null) }
            val account = app.api.freshAccount(clip.accountOpenId)
            val uri = Uri.parse(clip.uri)
            val size = videoSize(uri)

            val init = app.api.initInboxUpload(account.accessToken, size)
            store.updateClip(id) { it.copy(publishId = init.publishId) }
            app.api.uploadChunks(applicationContext.contentResolver, uri, size, init) { }

            store.updateClip(id) { it.copy(status = ClipStatus.PROCESSING) }
            repeat(30) {
                val (status, reason) = app.api.status(account.accessToken, init.publishId)
                when (status) {
                    "SEND_TO_USER_INBOX", "PUBLISH_COMPLETE" -> {
                        store.updateClip(id) { it.copy(status = ClipStatus.IN_DRAFTS) }
                        store.upsertAccount(account.copy(uploads = account.uploads + 1))
                        notify(clip, "В черновиках ${account.displayName}: откройте TikTok, чтобы опубликовать")
                        com.clipflow.app.net.Telegram.event("📥 В черновиках ${account.displayName}: откройте TikTok, чтобы опубликовать")
                        return@withContext Result.success()
                    }
                    "FAILED" -> throw IllegalStateException(reason ?: "TikTok отклонил видео")
                }
                delay(5_000)
            }
            throw IllegalStateException("TikTok долго обрабатывает видео — проверьте позже")
        } catch (e: Exception) {
            val msg = e.message ?: e.javaClass.simpleName
            store.updateClip(id) { it.copy(status = ClipStatus.FAILED, error = msg) }
            notify(clip, "Ошибка: $msg")
            com.clipflow.app.net.Telegram.event("❌ ${store.account(clip.accountOpenId)?.displayName ?: ""}: $msg")
            Result.failure()
        }
    }

    private fun videoSize(uri: Uri): Long {
        applicationContext.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) return c.getLong(0)
        }
        applicationContext.contentResolver.openAssetFileDescriptor(uri, "r")?.use { return it.length }
        throw IllegalStateException("Не удалось узнать размер видео")
    }

    private fun notify(clip: Clip, text: String, tap: PendingIntent? = null, priority: Boolean = false) {
        if (ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) return
        val n = NotificationCompat.Builder(applicationContext, ClipflowApp.CHANNEL_UPLOADS)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(clip.caption.ifBlank { clip.fileName }.take(60))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(tap)
            .setPriority(if (priority) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .apply { if (tap != null) addAction(0, "Открыть в TikTok", tap) }
            .build()
        NotificationManagerCompat.from(applicationContext).notify(clip.id.hashCode(), n)
    }

    companion object {
        private const val KEY_CLIP = "clip"

        fun schedule(context: Context, clip: Clip) {
            val delayMs = (clip.scheduledAt - System.currentTimeMillis()).coerceAtLeast(0)
            val req = OneTimeWorkRequestBuilder<UploadWorker>()
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInputData(workDataOf(KEY_CLIP to clip.id))
                .addTag("upload")
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("clip-${clip.id}", ExistingWorkPolicy.REPLACE, req)
            // WorkManager alone is held back for a long time when the phone sleeps; the alarm is on time.
            PostAlarm.set(context, clip)
        }

        fun cancel(context: Context, clipId: String) {
            WorkManager.getInstance(context).cancelUniqueWork("clip-$clipId")
            PostAlarm.cancel(context, clipId)
        }
    }
}
