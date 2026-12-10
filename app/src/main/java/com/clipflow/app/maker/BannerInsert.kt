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
        /**
         * Plain (non green-screen) background: a still mask, white = keep, black = transparent, made by
         * filling the background inward from the banner's edges. Dark/light parts inside the banner are
         * not reached by the fill, so they stay. When set, [key] is not used.
         */
        val mask: File? = null,
        /** the plain background colour, for the frame-by-frame removal in the mask's "sometimes empty" zone */
        val maskBg: Int? = null,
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
            val frames = listOf(0.05, 0.18, 0.31, 0.44, 0.57, 0.7, 0.83, 0.95).mapNotNull { f ->
                r.getFrameAtTime((durMs * f * 1000).toLong(), MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?.copy(Bitmap.Config.ARGB_8888, false)
            }
            // Only a solid colour that all four corners of every sampled frame share counts as background.
            val bg = backgroundColor(frames)
            // Green/blue screen: keyed generously. Any other plain background (black, white…): keyed tightly,
            // so only the background itself goes and darker/lighter parts of characters stay.
            val crop = if (bg == null) null else borderCrop(frames, bg)
            val chroma = bg != null && isChromaScreen(bg)
            val mask = if (bg != null && !chroma) edgeMask(ctx, frames, bg, file) else null
            Prepared(file, min(durMs / 1000.0, MAX_SEC), hasAudio(file), crop, bg.takeIf { chroma }, 0.28f, mask, bg.takeIf { mask != null })
        } finally {
            r.release()
        }
    }

    /**
     * Background = pixels of the background colour in every sampled frame that are connected to the edge
     * of the banner. Returns a PNG mask (same size as the frames) or null if nothing would go.
     */
    /**
     * Three-zone mask, grey PNG the size of the frames:
     *  - black (0): background in every sampled frame, reached from the banner's edge → always transparent;
     *  - grey (128): reached from the edge through pixels that are background in at least one frame
     *    (something animates in there, e.g. tiles sliding in) → removed frame by frame by colour;
     *  - white (255): everything else, i.e. the banner itself → always kept, dark parts included.
     * Returns null if there is hardly any background.
     */
    private fun edgeMask(ctx: Context, frames: List<Bitmap>, bg: Int, file: File): File? {
        val w = frames[0].width; val h = frames[0].height
        if (frames.any { it.width != w || it.height != h }) return null
        val allBg = BooleanArray(w * h) { true }
        val anyBg = BooleanArray(w * h)
        val px = IntArray(w * h)
        for (f in frames) {
            f.getPixels(px, 0, w, 0, 0, w, h)
            for (i in px.indices) {
                val b = dist(px[i], bg) < 45
                if (b) anyBg[i] = true else allBg[i] = false
            }
        }
        val zone = ByteArray(w * h) // 0 = keep, 1 = always transparent, 2 = sometimes empty
        val stack = IntArray(w * h)
        fun fill(passable: BooleanArray, mark: Byte): Int {
            var sp = 0
            fun seed(i: Int) { if (passable[i] && zone[i] == 0.toByte()) { zone[i] = mark; stack[sp++] = i } }
            // start from the edges and from what an earlier pass already opened up
            for (x in 0 until w) { seed(x); seed((h - 1) * w + x) }
            for (y in 0 until h) { seed(y * w); seed(y * w + w - 1) }
            if (mark == 2.toByte()) for (i in zone.indices) if (zone[i] == 1.toByte()) stack[sp++] = i
            var count = 0
            while (sp > 0) {
                val i = stack[--sp]; count++
                val x = i % w
                if (x > 0) seed(i - 1)
                if (x < w - 1) seed(i + 1)
                if (i >= w) seed(i - w)
                if (i < w * (h - 1)) seed(i + w)
            }
            return count
        }
        val always = fill(allBg, 1)
        if (always < w * h / 50) return null // hardly any background: leave the banner as it is
        fill(anyBg, 2)
        for (i in px.indices) px[i] = when (zone[i].toInt()) { 1 -> Color.BLACK; 2 -> Color.rgb(128, 128, 128); else -> Color.WHITE }
        val bmp = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        val m = File(ctx.cacheDir, file.nameWithoutExtension + "_mask.png")
        m.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        return m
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
        val mask = b.mask?.takeIf { maskSize(it) != null }
        val bannerChain = bannerFilter(b, mask, fps, bw, bh, "1", "2", "trim=duration=${n(dur)}")
        val maskInput = if (mask != null) listOf("-i", mask.path) else emptyList()
        val silenceIdx = 2 + (if (maskInput.isEmpty()) 0 else 1)
        val middle = listOf("-ss", n(at), "-t", "0.5", "-i", clip.path, "-i", b.file.path) + maskInput +
            (if (b.hasAudio) emptyList() else silence(dur)) + listOf(
            "-filter_complex", listOf(
                // blurred once, at quarter size (same look, a fraction of the work), then repeated
                "[0:v]trim=end_frame=1,scale=270:480,gblur=sigma=5,eq=brightness=-0.07," +
                    "scale=$W:$H:flags=bilinear,format=yuv420p,setsar=1,loop=loop=-1:size=1:start=0," +
                    "trim=end_frame=${(dur * fps).toInt()},setpts=N/$fps/TB[fz]",
                bannerChain,
                "[fz][bn]overlay=(W-w)/2:(H-h)/2:eof_action=pass:shortest=0,format=yuv420p,setsar=1[v]",
                if (b.hasAudio) "[1:a]$norm,asetpts=PTS-STARTPTS,apad,atrim=duration=${n(dur)}[a]" else "[$silenceIdx:a]$norm[a]",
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

    private fun maskSize(m: File): Pair<Int, Int>? =
        android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            .also { android.graphics.BitmapFactory.decodeFile(m.path, it) }
            .let { if (it.outWidth > 0) it.outWidth to it.outHeight else null }

    /**
     * The banner's filter chain, ending in [bn]: background removed (mask or colour key), empty borders
     * cropped, fitted into [bw]×[bh]. Shared by the real insert and the preview so both look the same.
     */
    private fun bannerFilter(b: Prepared, mask: File?, fps: Int, bw: Int, bh: Int, bannerIn: String, maskIn: String, tail: String) =
        buildString {
            val ms = mask?.let { maskSize(it) }
            if (ms != null) {
                val (mw, mh) = ms
                // the mask is cut out of the banner's own frames, so scale the video to exactly its size
                val key = "0x%06X".format((b.maskBg ?: 0) and 0xFFFFFF)
                append("[$bannerIn:v]fps=$fps,setpts=PTS-STARTPTS,scale=$mw:$mh,format=yuv420p,split[bv][bk];")
                // per-frame removal of the background colour, used only in the mask's grey zone
                append("[bk]format=rgb24,colorkey=$key:0.09:0.03,format=rgba,alphaextract,format=gray[ka];")
                append("[$maskIn:v]format=gray,scale=$mw:$mh:flags=neighbor[mk];")
                append("[mk][ka]blend=all_expr='if(lt(A,64),0,if(gt(A,192),255,B))',gblur=sigma=1.2[al];") // soft edge
                append("[bv][al]alphamerge")
            } else {
                append("[$bannerIn:v]fps=$fps,setpts=PTS-STARTPTS")
            }
            b.crop?.let { append(",crop=${it.width()}:${it.height()}:${it.left}:${it.top}") }
            b.key?.let { append(",colorkey=0x%06X:%.2f:0.03".format(Locale.US, it and 0xFFFFFF, b.keySimilarity)) }
            append(",scale=$bw:$bh:force_original_aspect_ratio=decrease:flags=bicubic,format=yuva420p,$tail[bn]")
        }

    /**
     * One still of what the insert will look like: a frame of the first source (filled and blurred like the
     * frozen frame), the banner over it as it will be cut and sized. Returns a PNG in the cache.
     */
    suspend fun preview(ctx: Context, settings: com.clipflow.app.data.MakerSettings, sourceUri: String?): File {
        val b = prepare(ctx, settings.bannerVideoUri)
        val W = ClipRenderer.W; val H = ClipRenderer.H
        val bg = File(ctx.cacheDir, "preview_bg.png")
        withContext(Dispatchers.IO) {
            val frame = sourceUri?.let { u ->
                runCatching {
                    MediaMetadataRetriever().run {
                        try {
                            setDataSource(ctx, Uri.parse(u))
                            val d = extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
                            getFrameAtTime(d * 500, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        } finally { release() }
                    }
                }.getOrNull()
            } ?: Bitmap.createBitmap(270, 480, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(60, 70, 90)) }
            bg.outputStream().use { frame.compress(Bitmap.CompressFormat.PNG, 90, it) }
        }
        val bw = ((W * settings.bannerVideoWidth.coerceIn(0.4f, 1f)).toInt() / 2) * 2
        val bh = ((H * 0.8f).toInt() / 2) * 2
        val mask = b.mask?.takeIf { maskSize(it) != null }
        val at = String.format(Locale.US, "%.2f", min(1.0, b.durationSec / 2))
        val out = File(ctx.cacheDir, "banner_preview.png")
        Ffmpeg.run(ctx, listOf("-i", bg.path, "-ss", at, "-i", b.file.path) +
            (if (mask != null) listOf("-i", mask.path) else emptyList()) + listOf(
            "-filter_complex", listOf(
                "[0:v]scale=$W:$H:force_original_aspect_ratio=increase,crop=$W:$H,scale=270:480,gblur=sigma=5," +
                    "eq=brightness=-0.07,scale=$W:$H:flags=bilinear,format=yuv420p[fz]",
                bannerFilter(b, mask, 30, bw, bh, "1", "2", "null"),
                "[fz][bn]overlay=(W-w)/2:(H-h)/2,scale=540:960[v]",
            ).joinToString(";"),
            "-map", "[v]", "-frames:v", "1", out.path,
        ))
        return out
    }

    /** temporary pieces end with this (hidden from the clip list like unfinished renders) */
    private const val PIECE = ClipRenderer.PART

    private const val MAX_SEC = 10.0
}
