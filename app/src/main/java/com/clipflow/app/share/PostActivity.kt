package com.clipflow.app.share

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import com.clipflow.app.ClipflowApp
import com.clipflow.app.data.ClipStatus

/**
 * Invisible step between the "time to post" notification and TikTok: copies the caption,
 * hands the video to the TikTok app (its editor opens with the clip) and marks the clip as sent.
 */
class PostActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra(EXTRA_CLIP)
        val store = ClipflowApp.instance.store
        val clip = id?.let(store::clip)
        if (clip == null) {
            Toast.makeText(this, "Ролик уже удалён из очереди", Toast.LENGTH_SHORT).show()
            finish(); return
        }
        NotificationManagerCompat.from(this).cancel(clip.id.hashCode())
        val account = store.account(clip.accountOpenId)
        try {
            val auto = AutoPostService.arm(clip.id, clip.caption)
            openInTikTok(this, Uri.parse(clip.uri), clip.caption)
            store.updateClip(clip.id) { it.copy(status = ClipStatus.SENT, error = null) }
            account?.let { store.upsertAccount(it.copy(uploads = it.uploads + 1)) }
            val who = account?.displayName?.let { " · аккаунт @$it" } ?: ""
            Toast.makeText(
                this,
                when {
                    auto -> "Публикую в TikTok$who — не трогайте экран"
                    clip.caption.isBlank() -> "Открываю TikTok$who"
                    else -> "Подпись скопирована — вставьте её в TikTok$who"
                },
                Toast.LENGTH_LONG,
            ).show()
        } catch (e: Exception) {
            store.updateClip(clip.id) { it.copy(status = ClipStatus.FAILED, error = "Не удалось открыть TikTok: ${e.message}") }
            Toast.makeText(this, "Не удалось открыть TikTok: ${e.message}", Toast.LENGTH_LONG).show()
        }
        finish()
    }

    companion object {
        const val EXTRA_CLIP = "clip"
        val TIKTOK_PACKAGES = listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill")

        fun intent(ctx: Context, clipId: String) = Intent(ctx, PostActivity::class.java)
            .putExtra(EXTRA_CLIP, clipId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)

        fun tiktokPackage(ctx: Context): String? = TIKTOK_PACKAGES.firstOrNull {
            runCatching { ctx.packageManager.getPackageInfo(it, 0) }.isSuccess
        }

        /** Copies the caption and opens the video in the TikTok app (or a chooser if TikTok isn't installed). */
        fun openInTikTok(ctx: Context, uri: Uri, caption: String) {
            if (caption.isNotBlank()) {
                ctx.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("Подпись TikTok", caption))
            }
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "video/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TEXT, caption)
                clipData = ClipData.newRawUri("video", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val pkg = tiktokPackage(ctx)
            if (pkg != null) send.setPackage(pkg)
            ctx.startActivity(
                if (pkg != null) send
                else Intent.createChooser(send, "Открыть в…").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
