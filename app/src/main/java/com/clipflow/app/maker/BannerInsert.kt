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
import kotlin.math.roundToInt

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
        /** banner frame size, as ffmpeg decodes it */
        val width: Int,
        val height: Int,
        /** crop rectangle in the banner's pixels: everything that is ever shown, empty borders cut away */
        val crop: android.graphics.Rect?,
        /** green/blue screen colour keyed out by ffmpeg frame by frame, or null */
        val key: Int?,
        /** how far from [key] a colour may be and still go transparent (ffmpeg colorkey similarity) */
        val keySimilarity: Float = 0.28f,
        /**
         * Plain (non green-screen) background: a mask for every frame, raw grey bytes [maskW]×[maskH] at
         * [MASK_FPS], 255 = keep, 0 = transparent. In each frame only the background reached from the edges
         * goes, so dark/light parts inside the banner stay, and whatever appears later (a button sliding in,
         * a bar at the bottom) is kept from the frame it appears in.
         */
        val mask: File? = null,
        val maskW: Int = 0,
        val maskH: Int = 0,
        /** seconds into the banner where the most of it is on screen (for the preview) */
        val fullAt: Double = 0.0,
    )

    private val cache = HashMap<String, Prepared>()

    /** Copies the banner next to the clips (ffmpeg needs a file path) and analyses it. */
    suspend fun prepare(ctx: Context, uri: String): Prepared {
        val file = File(ctx.cacheDir, "banner_${uri.hashCode().toUInt()}.mp4")
        withContext(Dispatchers.IO) {
            if (!file.exists() || file.length() == 0L) {
                ctx.contentResolver.openInputStream(Uri.parse(uri))?.use { inp -> file.outputStream().use { inp.copyTo(it) } }
                    ?: throw IllegalStateException("Не удалось открыть видео-баннер")
            }
        }
        val cacheKey = "$uri|${file.length()}"
        cache[cacheKey]?.takeIf { it.mask?.exists() != false }?.let { return it }

        var spread = 0
        val (durMs, bg, size) = withContext(Dispatchers.IO) {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(file.path)
                val durMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
                if (durMs <= 0) throw IllegalStateException("Видео-баннер не читается")
                // Only for the background colour: corners are background in any frame, key frames are enough.
                val frames = listOf(0.05, 0.3, 0.55, 0.8, 0.95).mapNotNull { f ->
                    r.getFrameAtTime((durMs * f * 1000).toLong(), MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }
                if (frames.isEmpty()) throw IllegalStateException("Видео-баннер не читается")
                val size = frames[0].width to frames[0].height
                val bg = backgroundColor(frames)
                // how much the background itself varies (compression noise) widens the colour match a little
                spread = if (bg == null) 0 else frames.flatMap { cornerColors(it) }.maxOfOrNull { dist(it, bg) } ?: 0
                frames.forEach { it.recycle() }
                Triple(durMs, bg, size)
            } finally {
                r.release()
            }
        }
        val dur = min(durMs / 1000.0, MAX_SEC)
        val (w, h) = size
        val audio = withContext(Dispatchers.IO) { hasAudio(file) }
        val p = if (bg == null) {
            Prepared(file, dur, audio, w, h, null, null, fullAt = dur * 0.7)
        } else {
            // Green/blue screen: ffmpeg keys it softly frame by frame. Any other plain background (black,
            // white…): a mask per frame, filled in from the edges.
            val chroma = isChromaScreen(bg)
            val similarity = (0.03f + spread / 600f).coerceAtMost(0.08f)
            val s = try {
                scan(ctx, file, bg, chroma, w, h, dur, similarity)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Scan(null, null, 0, 0, dur * 0.7) // could not analyse: insert it as it is rather than fail the clip
            }
            Prepared(file, dur, audio, w, h, s.crop, bg.takeIf { chroma }, 0.28f, s.mask, s.mw, s.mh, s.fullAt)
        }
        cache[cacheKey] = p
        return p
    }

    private class Scan(val crop: android.graphics.Rect?, val mask: File?, val mw: Int, val mh: Int, val fullAt: Double)

    /**
     * Goes through every frame of the banner (small, [MASK_FPS]) once: which pixels are the background colour.
     * Plain background: per frame, the background connected to the edges becomes transparent (written to a
     * mask file). In both cases the union of what is ever kept gives the crop.
     */
    private suspend fun scan(
        ctx: Context, file: File, bg: Int, chroma: Boolean, w: Int, h: Int, dur: Double, similarity: Float,
    ): Scan {
        val k = MASK_SIDE.toFloat() / max(w, h)
        val mw = max(2, (w * k).roundToInt() / 2 * 2)
        val mh = max(2, (h * k).roundToInt() / 2 * 2)
        val near = File(ctx.cacheDir, file.nameWithoutExtension + "_near.raw")
        val maskFile = File(ctx.cacheDir, file.nameWithoutExtension + "_mask.raw")
        try {
            // alpha 0 = the background colour (within [similarity]; green screens use their own wider key), 255 = anything else
            Ffmpeg.run(ctx, listOf(
                "-t", String.format(Locale.US, "%.3f", dur), "-i", file.path, "-an",
                "-vf", "fps=$MASK_FPS,scale=$mw:$mh:flags=area,format=rgba," +
                    String.format(Locale.US, "colorkey=0x%06X:%.3f:0,alphaextract", bg and 0xFFFFFF,
                        if (chroma) 0.28f else similarity),
                "-f", "rawvideo", "-pix_fmt", "gray", near.path,
            ))
            return withContext(Dispatchers.IO) {
                val n = mw * mh
                val px = ByteArray(n)
                val out = ByteArray(n)
                val stack = IntArray(n)
                val ever = BooleanArray(n)
                var frames = 0
                var gone = 0L
                var best = -1; var bestFrame = 0
                java.io.DataInputStream(near.inputStream().buffered(1 shl 20)).use { inp ->
                    maskFile.outputStream().buffered(1 shl 20).use { o ->
                        while (true) {
                            try { inp.readFully(px) } catch (e: java.io.EOFException) { break }
                            frames++
                            if (chroma) {
                                var kept = 0
                                for (i in 0 until n) if (px[i].toInt() and 0xFF >= 128) { ever[i] = true; kept++ }
                                if (kept > best) { best = kept; bestFrame = frames - 1 }
                                continue
                            }
                            java.util.Arrays.fill(out, (-1).toByte())
                            var sp = 0
                            fun seed(i: Int) {
                                if (out[i] != 0.toByte() && px[i].toInt() and 0xFF < 128) { out[i] = 0; stack[sp++] = i }
                            }
                            for (x in 0 until mw) { seed(x); seed((mh - 1) * mw + x) }
                            for (y in 0 until mh) { seed(y * mw); seed(y * mw + mw - 1) }
                            while (sp > 0) {
                                val i = stack[--sp]
                                val x = i % mw
                                if (x > 0) seed(i - 1)
                                if (x < mw - 1) seed(i + 1)
                                if (i >= mw) seed(i - mw)
                                if (i < n - mw) seed(i + mw)
                            }
                            var kept = 0
                            for (i in 0 until n) if (out[i] == 0.toByte()) gone++ else { ever[i] = true; kept++ }
                            if (kept > best) { best = kept; bestFrame = frames - 1 }
                            o.write(out)
                        }
                    }
                }
                // hardly any background: leave the banner as it is
                val useMask = !chroma && frames > 0 && gone >= n.toLong() * frames / 50
                if (!useMask) maskFile.delete()
                Scan(contentCrop(ever, mw, mh, w, h), if (useMask) maskFile else null, mw, mh,
                    min(bestFrame.toDouble() / MASK_FPS, max(0.0, dur - 0.1)))
            }
        } catch (e: Exception) {
            maskFile.delete()
            throw e
        } finally {
            near.delete()
        }
    }

    /** Bounding box of [ever] (mask pixels), in the banner's pixels, with a small margin; null if ~whole frame. */
    private fun contentCrop(ever: BooleanArray, mw: Int, mh: Int, w: Int, h: Int): android.graphics.Rect? {
        var l = mw; var t = mh; var r = -1; var b = -1
        for (y in 0 until mh) for (x in 0 until mw) if (ever[y * mw + x]) {
            if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y
        }
        if (r < 0) return null
        val sx = w.toFloat() / mw; val sy = h.toFloat() / mh
        val pad = 6
        val rect = android.graphics.Rect(
            max(0, (l * sx).toInt() - pad), max(0, (t * sy).toInt() - pad),
            min(w, ((r + 1) * sx).toInt() + pad), min(h, ((b + 1) * sy).toInt() + pad),
        )
        rect.right = rect.left + (rect.width() / 2) * 2
        rect.bottom = rect.top + (rect.height() / 2) * 2
        return if (rect.width() < 32 || rect.height() < 32 || (rect.width() > w * 0.97 && rect.height() > h * 0.97)) null else rect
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
        val bannerChain = bannerFilter(b, fps, bw, bh, "1", "2", "trim=duration=${n(dur)}")
        val maskInput = maskInput(b, null)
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

    /** ffmpeg input for the raw per-frame mask (nothing without one), optionally starting [ss] seconds in. */
    private fun maskInput(b: Prepared, ss: String?): List<String> = b.mask?.let { m ->
        listOf("-f", "rawvideo", "-pix_fmt", "gray", "-s", "${b.maskW}x${b.maskH}", "-r", "$MASK_FPS") +
            (if (ss != null) listOf("-ss", ss) else emptyList()) + listOf("-i", m.path)
    } ?: emptyList()

    /**
     * The banner's filter chain, ending in [bn]: background removed (mask or colour key), empty borders
     * cropped, fitted into [bw]×[bh]. Shared by the real insert and the preview so both look the same.
     */
    private fun bannerFilter(b: Prepared, fps: Int, bw: Int, bh: Int, bannerIn: String, maskIn: String, tail: String) =
        buildString {
            if (b.mask != null) {
                // the small per-frame mask is stretched over the banner at full size, edges softened
                append("[$bannerIn:v]fps=$fps,setpts=PTS-STARTPTS,scale=${b.width}:${b.height},format=yuv420p[bv];")
                append("[$maskIn:v]setpts=PTS-STARTPTS,fps=$fps,scale=${b.width}:${b.height}:flags=bilinear," +
                    "gblur=sigma=1.5,format=gray[al];")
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
        // the moment the most of the banner is on screen
        val at = String.format(Locale.US, "%.2f", b.fullAt)
        val out = File(ctx.cacheDir, "banner_preview.png")
        Ffmpeg.run(ctx, listOf("-i", bg.path, "-ss", at, "-i", b.file.path) + maskInput(b, at) + listOf(
            "-filter_complex", listOf(
                "[0:v]scale=$W:$H:force_original_aspect_ratio=increase,crop=$W:$H,scale=270:480,gblur=sigma=5," +
                    "eq=brightness=-0.07,scale=$W:$H:flags=bilinear,format=yuv420p[fz]",
                bannerFilter(b, 30, bw, bh, "1", "2", "null"),
                "[fz][bn]overlay=(W-w)/2:(H-h)/2,scale=540:960[v]",
            ).joinToString(";"),
            "-map", "[v]", "-frames:v", "1", out.path,
        ))
        return out
    }

    /** temporary pieces end with this (hidden from the clip list like unfinished renders) */
    private const val PIECE = ClipRenderer.PART

    private const val MAX_SEC = 10.0
    /** the mask's longer side and frame rate: small enough to scan quickly, fine enough for clean edges */
    private const val MASK_SIDE = 640
    private const val MASK_FPS = 30
}
