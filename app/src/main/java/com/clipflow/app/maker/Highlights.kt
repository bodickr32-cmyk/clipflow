package com.clipflow.app.maker

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Finds the liveliest moments of a long video by its sound: gameplay highlights (fights, kills,
 * shouting) are louder and busier than walking around. Decodes the audio track once and scores
 * every window of the clip length.
 */
object Highlights {
    const val BUCKET_MS = 500

    /** Loudness (dB) per [BUCKET_MS]; empty if the video has no audio. [onProgress] gets 0..1. */
    fun loudness(ctx: Context, uri: Uri, durationMs: Long, onProgress: (Float) -> Unit): FloatArray {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(ctx, uri, null)
            val track = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return FloatArray(0)
            ex.selectTrack(track)
            val format = ex.getTrackFormat(track)
            val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()

            val buckets = (durationMs / BUCKET_MS + 1).toInt().coerceAtLeast(1)
            val energy = DoubleArray(buckets)
            val counts = IntArray(buckets)
            val info = MediaCodec.BufferInfo()
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var inputDone = false
            var outputDone = false
            var lastReport = 0L
            try {
                while (!outputDone) {
                    if (!inputDone) {
                        val i = codec.dequeueInputBuffer(10_000)
                        if (i >= 0) {
                            val buf = codec.getInputBuffer(i)!!
                            val n = ex.readSampleData(buf, 0)
                            if (n < 0) {
                                codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                                ex.advance()
                            }
                        }
                    }
                    val o = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED ->
                            channels = codec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        o >= 0 -> {
                            if (info.size > 0) {
                                val b = codec.getOutputBuffer(o)!!.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                                val bucket = ((info.presentationTimeUs / 1000) / BUCKET_MS).toInt().coerceIn(0, buckets - 1)
                                var sum = 0.0
                                var k = 0
                                var n = 0
                                val step = channels.coerceAtLeast(1) * 4 // every 4th frame, first channel: plenty for loudness
                                while (k < b.limit()) {
                                    val v = b.get(k) / 32768.0
                                    sum += v * v; n++; k += step
                                }
                                energy[bucket] += sum; counts[bucket] += n
                                val ms = info.presentationTimeUs / 1000
                                if (ms - lastReport > 5000) { lastReport = ms; onProgress((ms.toFloat() / durationMs).coerceIn(0f, 1f)) }
                            }
                            codec.releaseOutputBuffer(o, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        }
                    }
                }
            } finally {
                codec.stop(); codec.release()
            }
            return FloatArray(buckets) { i ->
                val rms = if (counts[i] == 0) 0.0 else sqrt(energy[i] / counts[i])
                (20 * log10(max(rms, 1e-5))).toFloat() // -100..0 dB
            }
        } finally {
            ex.release()
        }
    }

    /**
     * Picks up to [count] non-overlapping windows of [lenMs] with the best score
     * (average loudness + how much it jumps, i.e. action), skipping intro/outro and moments in [usedStarts].
     * Returns start times in ms, in video order.
     */
    fun pick(db: FloatArray, durationMs: Long, lenMs: Long, count: Int, usedStarts: List<Long>): List<Long> {
        if (durationMs <= lenMs) return listOf(0L).filter { it !in usedStarts }
        val w = (lenMs / BUCKET_MS).toInt().coerceAtLeast(1)
        val n = db.size
        val margin = (n * 0.03).toInt()
        val usedBuckets = usedStarts.map { (it / BUCKET_MS).toInt() }
        fun overlapsUsed(i: Int, taken: List<Int>) = (usedBuckets + taken).any { kotlin.math.abs(it - i) < w }

        if (n < w + 2) return evenly(durationMs, lenMs, count, usedStarts)
        val prefix = DoubleArray(n + 1).also { for (i in 0 until n) it[i + 1] = it[i] + db[i] }
        // "Busyness": average jump between neighbouring buckets (shots, hits, voice).
        val jump = FloatArray(n) { i -> if (i == 0) 0f else kotlin.math.abs(db[i] - db[i - 1]) }
        val jPrefix = DoubleArray(n + 1).also { for (i in 0 until n) it[i + 1] = it[i] + jump[i] }

        val scores = (margin..(n - w - margin).coerceAtLeast(margin)).map { i ->
            val mean = (prefix[i + w] - prefix[i]) / w
            val busy = (jPrefix[i + w] - jPrefix[i]) / w
            i to (mean + 1.5 * busy)
        }.sortedByDescending { it.second }

        val taken = mutableListOf<Int>()
        for ((i, _) in scores) {
            if (taken.size >= count) break
            if (!overlapsUsed(i, taken)) taken += i
        }
        return taken.map { it.toLong() * BUCKET_MS }.sorted()
    }

    /** No audio: spread the clips evenly. */
    fun evenly(durationMs: Long, lenMs: Long, count: Int, usedStarts: List<Long>): List<Long> {
        val span = (durationMs - lenMs).coerceAtLeast(0)
        return (1..count * 3).map { span * it / (count * 3 + 1) }
            .filter { s -> usedStarts.none { kotlin.math.abs(it - s) < lenMs } }
            .let { c -> c.filterIndexed { i, _ -> i % 3 == 1 }.ifEmpty { c } }
            .take(count)
    }
}
