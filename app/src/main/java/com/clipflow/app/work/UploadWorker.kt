package com.clipflow.app.work

import android.Manifest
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
import com.clipflow.app.data.Clip
import com.clipflow.app.data.ClipStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Uploads one queued clip to its account's TikTok inbox at the scheduled time. */
class UploadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext as ClipflowApp
        val store = app.store
        val id = inputData.getString(KEY_CLIP) ?: return@withContext Result.failure()
        val clip = store.clip(id) ?: return@withContext Result.success()
        if (clip.status == ClipStatus.IN_DRAFTS) return@withContext Result.success()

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

    private fun notify(clip: Clip, text: String) {
        if (ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) return
        val n = NotificationCompat.Builder(applicationContext, ClipflowApp.CHANNEL_UPLOADS)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(clip.caption.ifBlank { clip.fileName }.take(60))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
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
        }

        fun cancel(context: Context, clipId: String) {
            WorkManager.getInstance(context).cancelUniqueWork("clip-$clipId")
        }
    }
}
