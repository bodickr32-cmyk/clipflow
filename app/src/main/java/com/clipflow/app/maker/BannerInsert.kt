package com.clipflow.app.maker

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Video banner, ZcaMaker-style: at a chosen moment the clip freezes and blurs, the banner video plays
 * in the middle with its own sound, then the clip goes on.
 * The banner is cleaned first: a solid background (green screen, black, white…) is keyed out and
 * empty borders are cropped away, so only the content is stretched over the clip.
 */
object BannerInsert {

    /** What we learnt about the banner once per run. */
    data class Prepared(
        val file: File,
        val durationSec: Double,
        val hasAudio: Boolean,
        /** crop rectangle in the banner's pixels */
        val crop: android.graphics.Rect?,
        /** background colour to key out, or null to keep the frame as is */
        val key: Int?,
        /** how far from [key] a colour may be and still go transparent (ffmpeg colorkey similarity) */
        val keySimilarity: Float = 0.28f,
    )

    /** Copies the banner next to the clips (ffmpeg needs a file path) and analyses it. */
    suspend fun prepare(ctx: Context, uri: String): Prepared = withContext(Dispatchers.IO) {
        val src = Uri.parse(uri)
        val file = File(ctx.cacheDir, "banner_${uri.hashCode().toUInt()}.mp4")
        if (!file.exists() || file.length() == 0L) {
            ctx.contentResolver.openInputStream(src)?.use { inp -> file.outputStream().use { inp.copyTo(it) } }
                ?: throw IllegalStateException("Не удалось открыть видео-баннер")
        }
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(file.path)
            val durMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            if (durMs <= 0) throw IllegalStateException("Видео-баннер не читается")
            val frames = listOf(0.15, 0.4, 0.65, 0.9).mapNotNull { f ->
                r.getFrameAtTime((durMs * f * 1000).toLong(), MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?.copy(Bitmap.Config.ARGB_8888, false)
            }
            // Only a solid colour that all four corners of every sampled frame share counts as background.
            val bg = backgroundColor(frames)
            // Green/blue screen: keyed generously. Any other plain background (black, white…): keyed tightly,
            // so only the background itself goes and darker/lighter parts of characters stay.
            val crop = if (bg == null) null else borderCrop(frames, bg)
            val similarity = if (bg != null && isChromaScreen(bg)) 0.28f else 0.09f
            Prepared(file, min(durMs / 1000.0, MAX_SEC), hasAudio(file), crop, bg, similarity)
        } finally {
            r.release()
        }
    }

    private fun cornerColors(b: Bitmap): List<Int> {
        val s = max(4, min(b.width, b.height) / 40)
        return listOf(0 to 0, b.width - s to 0, 0 to b.height - s, b.width - s to b.height - s).map { (x, y) ->
            var rr = 0L; var gg = 0L; var bb = 0L; var n = 0
            var flat = true
            val ref = b.getPixel(x, y)
            for (yy in y until y + s) for (xx in x until x + s) {
                val c = b.getPixel(xx, yy); rr += Color.red(c); gg += Color.green(c); bb += Color.blue(c); n++
                if (dist(c, ref) > 40) flat = false
            }
            if (!flat) return emptyList() // a corner with detail: not a plain background
            Color.rgb((rr / n).toInt(), (gg / n).toInt(), (bb / n).toInt())
        }
    }

    /** The background colour if every corner of every frame is the same flat colour, else null. */
    private fun backgroundColor(frames: List<Bitmap>): Int? {
        val all = frames.map { cornerColors(it) }
        if (all.any { it.size != 4 }) return null
        val first = all[0][0]
        return if (all.flatten().all { dist(it, first) < 36 }) first else null
    }

    private fun isChromaScreen(c: Int): Boolean {
        val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
        return (g > 120 && g > r + 70 && g > b + 70) || (b > 120 && b > r + 70 && b > g + 50)
    }

    /**
     * Trims only empty borders: whole rows/columns from each edge inward that are the background colour
     * in every sampled frame. Stops at the first row/column with anything else in it.
     */
    private fun borderCrop(frames: List<Bitmap>, bg: Int): android.graphics.Rect? {
        val w = frames[0].width; val h = frames[0].height
        if (frames.any { it.width != w || it.height != h }) return null
        val step = max(1, min(w, h) / 360)
        fun emptyRow(y: Int) = frames.all { f -> (0 until w step step).all { x -> dist(f.getPixel(x, y), bg) < 45 } }
        fun emptyCol(x: Int) = frames.all { f -> (0 until h step step).all { y -> dist(f.getPixel(x, y), bg) < 45 } }
        var t = 0; while (t < h / 2 && emptyRow(t)) t++
        var btm = h - 1; while (btm > h / 2 && emptyRow(btm)) btm--
        var l = 0; while (l < w / 2 && emptyCol(l)) l++
        var r = w - 1; while (r > w / 2 && emptyCol(r)) r--
        val pad = 4
        val rect = android.graphics.Rect(max(0, l - pad), max(0, t - pad), min(w, r + pad + 1), min(h, btm + pad + 1))
        rect.right = rect.left + (rect.width() / 2) * 2
        rect.bottom = rect.top + (rect.height() / 2) * 2
        return if (rect.width() < 32 || rect.height() < 32 || (rect.width() > w * 0.97 && rect.height() > h * 0.97)) null else rect
    }

    private fun dist(a: Int, b: Int) =
        abs(Color.red(a) - Color.red(b)) + abs(Color.green(a) - Color.green(b)) + abs(Color.blue(a) - Color.blue(b))

    private fun frameRate(f: File): Int? = runCatching {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(f.path)
            (0 until ex.trackCount).map { ex.getTrackFormat(it) }
                .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                ?.takeIf { it.containsKey(MediaFormat.KEY_FRAME_RATE) }
                ?.let { fmt ->
                    runCatching { fmt.getInteger(MediaFormat.KEY_FRAME_RATE) }
                        .getOrElse { fmt.getFloat(MediaFormat.KEY_FRAME_RATE).toInt() }
                }?.takeIf { it in 10..120 }
        } finally { ex.release() }
    }.getOrNull()

    private fun hasAudio(f: File): Boolean = runCatching {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(f.path)
            (0 until ex.trackCount).any { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
        } finally { ex.release() }
    }.getOrDefault(false)

    /**
     * Rewrites [clip] in place: clip[0..at] + frozen blurred frame with the banner over it + clip[at..].
     * [atFraction] is where in the clip the banner goes (0.5 = middle).
     */
    suspend fun apply(ctx: Context, clip: File, b: Prepared, settings: com.clipflow.app.data.MakerSettings) {
        val atFraction = settings.bannerAt
        val bannerWidth = settings.bannerVideoWidth
        val clipDur = withContext(Dispatchers.IO) {
            MediaMetadataRetriever().run {
                try { setDataSource(clip.path); extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0 }
                finally { release() }
            }
        } / 1000.0
        if (clipDur < 1.0) return
        val clipAudio = withContext(Dispatchers.IO) { hasAudio(clip) }
        // Keep the clip's own frame rate (already capped by the setting): no point inventing frames.
        val fps = withContext(Dispatchers.IO) { frameRate(clip) }?.let { min(it, settings.fps) } ?: settings.fps
        val at = (clipDur * atFraction.coerceIn(0.1f, 0.9f)).coerceIn(0.5, clipDur - 0.5)
        val dur = b.durationSec
        val W = ClipRenderer.W; val H = ClipRenderer.H
        val bw = ((W * bannerWidth.coerceIn(0.4f, 1f)).toInt() / 2) * 2
        val bh = ((H * 0.8f).toInt() / 2) * 2
        fun n(x: Double) = String.format(Locale.US, "%.3f", x)

        val norm = "aresample=48000,aformat=sample_fmts=fltp:channel_layouts=stereo"
        val vNorm = "fps=$fps,scale=$W:$H,format=yuv420p,setpts=PTS-STARTPTS,setsar=1"

        // Three short ffmpeg runs (before / banner / after), then a lossless join. One run with all three
        // pieces makes ffmpeg hold the "after" frames in memory while the banner plays — too much for a phone.
        val dir = clip.parentFile!!
        val base = clip.nameWithoutExtension
        val partA = File(dir, "$base.a$PIECE")
        val partM = File(dir, "$base.m$PIECE")
        val partB = File(dir, "$base.b$PIECE")
        val list = File(dir, "$base.parts.txt")
        val out = File(dir, base + ClipRenderer.PART)

        fun silence(d: Double) = listOf("-f", "lavfi", "-t", n(d), "-i", "anullsrc=r=48000:cl=stereo")

        val before = listOf("-t", n(at), "-i", clip.path) + (if (clipAudio) emptyList() else silence(at)) + listOf(
            "-filter_complex",
            "[0:v]$vNorm[v];" + if (clipAudio) "[0:a]$norm,asetpts=PTS-STARTPTS,afade=t=out:st=${n(max(0.0, at - 0.14))}:d=0.14[a]"
            else "[1:a]$norm[a]",
            "-map", "[v]", "-map", "[a]",
        )
        val after = listOf("-ss", n(at), "-i", clip.path) + (if (clipAudio) emptyList() else silence(clipDur - at)) + listOf(
            "-filter_complex",
            "[0:v]$vNorm[v];" + if (clipAudio) "[0:a]$norm,asetpts=PTS-STARTPTS,afade=t=in:st=0:d=0.22[a]" else "[1:a]$norm[a]",
            "-map", "[v]", "-map", "[a]",
        )
        val bannerChain = buildString {
            append("[1:v]fps=$fps,setpts=PTS-STARTPTS")
            b.crop?.let { append(",crop=${it.width()}:${it.height()}:${it.left}:${it.top}") }
            b.key?.let { append(",colorkey=0x%06X:%.2f:0.03".format(Locale.US, it and 0xFFFFFF, b.keySimilarity)) }
            append(",scale=$bw:$bh:force_original_aspect_ratio=decrease:flags=bicubic,format=yuva420p,trim=duration=${n(dur)}[bn]")
        }
        val middle = listOf("-ss", n(at), "-t", "0.5", "-i", clip.path, "-i", b.file.path) +
            (if (b.hasAudio) emptyList() else silence(dur)) + listOf(
            "-filter_complex", listOf(
                // blurred once, at quarter size (same look, a fraction of the work), then repeated
                "[0:v]trim=end_frame=1,scale=270:480,gblur=sigma=5,eq=brightness=-0.07," +
                    "scale=$W:$H:flags=bilinear,format=yuv420p,setsar=1,loop=loop=-1:size=1:start=0," +
                    "trim=end_frame=${(dur * fps).toInt()},setpts=N/$fps/TB[fz]",
                bannerChain,
                "[fz][bn]overlay=(W-w)/2:(H-h)/2:eof_action=pass:shortest=0,format=yuv420p,setsar=1[v]",
                if (b.hasAudio) "[1:a]$norm,asetpts=PTS-STARTPTS,apad,atrim=duration=${n(dur)}[a]" else "[2:a]$norm[a]",
            ).joinToString(";"),
            "-map", "[v]", "-map", "[a]", "-t", n(dur),
        )

        val audio = listOf("-c:a", "aac", "-b:a", "160k", "-ar", "48000", "-ac", "2")
        // Hardware encoder first: the phone's video chip, cool and fast. Software x264 (limited to 2 threads
        // so the phone doesn't cook) only if this phone's MediaCodec refuses.
        val hw = listOf("-c:v", "h264_mediacodec", "-b:v", "${settings.quality.bitrate}", "-pix_fmt", "yuv420p",
            "-r", "$fps", "-aspect", "9:16")
        val sw = listOf("-c:v", "libx264", "-preset", "superfast", "-threads", "2", "-crf", "${settings.quality.crf}",
            "-maxrate", "${settings.quality.bitrate}", "-bufsize", "${settings.quality.bitrate * 2}",
            "-pix_fmt", "yuv420p", "-r", "$fps", "-profile:v", "high", "-aspect", "9:16")
        suspend fun pieces(enc: List<String>) {
            // The same settings for all three pieces so they can be joined without re-encoding.
            Ffmpeg.run(ctx, before + enc + audio + listOf(partA.path))
            Ffmpeg.run(ctx, middle + enc + audio + listOf(partM.path))
            Ffmpeg.run(ctx, after + enc + audio + listOf(partB.path))
        }
        try {
            try {
                pieces(hw)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                pieces(sw)
            }
            list.writeText(listOf(partA, partM, partB).joinToString("\n") { "file '${it.name}'" })
            Ffmpeg.run(ctx, listOf("-f", "concat", "-safe", "0", "-i", list.path, "-c", "copy",
                "-bsf:v", "h264_metadata=sample_aspect_ratio=1/1", "-movflags", "+faststart", out.path))
            if (!out.renameTo(clip)) {
                clip.delete()
                if (!out.renameTo(clip)) throw IllegalStateException("Не удалось сохранить клип с баннером")
            }
        } finally {
            listOf(partA, partM, partB, list, out).forEach { it.delete() }
        }
    }

    /** temporary pieces end with this (hidden from the clip list like unfinished renders) */
    private const val PIECE = ClipRenderer.PART

    private const val MAX_SEC = 10.0
}
