package com.clipflow.app.maker

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.GaussianBlurWithFrameOverlaid
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.VideoEncoderSettings
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.clipflow.app.data.BannerPos
import com.clipflow.app.data.ClipLayout
import com.clipflow.app.data.MakerSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Cuts one vertical 1080×1920 clip with Media3 Transformer (GPU effects + the phone's hardware H.264 encoder):
 *  CROP — fills the frame, cutting the sides;
 *  BLUR — the whole frame in the middle over a blurred copy of itself;
 * plus an optional banner image on top.
 */
object ClipRenderer {
    const val W = 1080
    const val H = 1920
    /** unfinished renders end with this; the clip list hides them */
    const val PART = ".part.mp4"

    fun loadBanner(ctx: Context, uri: String): Bitmap? = if (uri.isBlank()) null else runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, Uri.parse(uri))) { d, _, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }.getOrNull()

    suspend fun render(
        ctx: Context,
        src: Uri,
        srcW: Int,
        srcH: Int,
        startMs: Long,
        endMs: Long,
        settings: MakerSettings,
        banner: Bitmap?,
        out: File,
        onProgress: (Float) -> Unit,
    ) = withContext(Dispatchers.Main) {
        val item = MediaItem.Builder()
            .setUri(src)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder().setStartPositionMs(startMs).setEndPositionMs(endMs).build()
            )
            .build()

        val effects = mutableListOf<Effect>()
        // Never above the chosen rate (drops frames evenly); a 30 fps source stays 30 at the 60 setting.
        effects += FrameDropEffect.createDefaultFrameDropEffect(settings.fps.toFloat())
        val landscape = srcW > 0 && srcH > 0 && srcW.toFloat() / srcH > W.toFloat() / H + 0.01f
        if (settings.layout == ClipLayout.BLUR && landscape) {
            // Stretch to 9:16, blur it as the background, and draw the frame on top at its real proportions.
            effects += Presentation.createForWidthAndHeight(W, H, Presentation.LAYOUT_STRETCH_TO_FIT)
            val sharpY = ((W.toFloat() * srcH / srcW) / H).coerceIn(0.05f, 1f)
            effects += GaussianBlurWithFrameOverlaid(30f, 1f, sharpY)
        } else {
            effects += Presentation.createForWidthAndHeight(W, H, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
        }
        if (banner != null) {
            val scale = (W * settings.bannerWidth) / banner.width
            val y = if (settings.bannerPos == BannerPos.TOP) 0.62f else -0.62f
            val overlay = BitmapOverlay.createStaticBitmapOverlay(
                banner,
                StaticOverlaySettings.Builder().setScale(scale, scale).setBackgroundFrameAnchor(0f, y).build(),
            )
            effects += OverlayEffect(listOf(overlay))
        }
        val edited = EditedMediaItem.Builder(item).setEffects(Effects(listOf(), effects)).build()

        out.parentFile?.mkdirs()
        val tmp = File(out.parentFile, out.nameWithoutExtension + PART)
        suspendCancellableCoroutine { cont ->
            val main = Handler(Looper.getMainLooper())
            val holder = ProgressHolder()
            lateinit var transformer: Transformer
            val poll = object : Runnable {
                override fun run() {
                    if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress / 100f)
                    main.postDelayed(this, 400)
                }
            }
            val encoders = DefaultEncoderFactory.Builder(ctx)
                .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(settings.quality.bitrate).build())
                .setEnableFallback(true)
                .build()
            transformer = Transformer.Builder(ctx)
                .setEncoderFactory(encoders)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        main.removeCallbacks(poll)
                        if (tmp.renameTo(out)) cont.resume(Unit)
                        else cont.resumeWithException(IllegalStateException("Не удалось сохранить клип"))
                    }

                    override fun onError(composition: Composition, exportResult: ExportResult, e: ExportException) {
                        main.removeCallbacks(poll)
                        tmp.delete()
                        cont.resumeWithException(IllegalStateException("Ошибка обработки видео: ${e.errorCodeName}", e))
                    }
                })
                .build()
            cont.invokeOnCancellation { main.removeCallbacks(poll); transformer.cancel(); tmp.delete() }
            transformer.start(edited, tmp.path)
            main.post(poll)
        }
    }
}
