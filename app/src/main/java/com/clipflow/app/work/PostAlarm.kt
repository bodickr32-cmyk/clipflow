package com.clipflow.app.work

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.clipflow.app.data.Clip

/**
 * An exact alarm at the clip's time. With the screen off Android puts the phone into deep sleep (Doze) and
 * holds WorkManager back for a long time, so the post would never start on a locked phone. The alarm wakes
 * the phone right on time and starts the upload at once.
 */
object PostAlarm {
    private fun pending(ctx: Context, clipId: String, create: Boolean): PendingIntent? =
        PendingIntent.getBroadcast(
            ctx, clipId.hashCode(),
            Intent(ctx, PostAlarmReceiver::class.java).setAction("com.clipflow.app.POST").putExtra(PostAlarmReceiver.KEY_CLIP, clipId),
            PendingIntent.FLAG_IMMUTABLE or (if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE),
        )

    fun set(ctx: Context, clip: Clip) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = pending(ctx, clip.id, true) ?: return
        val at = clip.scheduledAt.coerceAtLeast(System.currentTimeMillis() + 1000)
        val exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        runCatching {
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    fun cancel(ctx: Context, clipId: String) {
        pending(ctx, clipId, false)?.let { ctx.getSystemService(AlarmManager::class.java).cancel(it) }
    }
}

class PostAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val id = intent.getStringExtra(KEY_CLIP) ?: return
        // Keep the CPU awake while WorkManager picks the job up.
        ctx.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "clipflow:post").acquire(60_000)
        val req = OneTimeWorkRequestBuilder<UploadWorker>()
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(workDataOf("clip" to id))
            .addTag("upload")
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("clip-$id", ExistingWorkPolicy.REPLACE, req)
    }

    companion object { const val KEY_CLIP = "clip" }
}
