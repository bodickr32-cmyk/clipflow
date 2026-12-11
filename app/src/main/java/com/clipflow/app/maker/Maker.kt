package com.clipflow.app.maker

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import com.clipflow.app.ClipflowApp
import com.clipflow.app.data.Source
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/**
 * Clip maker, ZcaMaker-style, on the phone: sources (YouTube links or local videos) → find the best
 * moments → render vertical clips into the app's "clips" folder → send them to the posting queue.
 * Runs while the app is open; state is observable from Compose.
 */
object Maker {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val app get() = ClipflowApp.instance
    private val store get() = app.store

    var busy by mutableStateOf(false); private set
    var stage by mutableStateOf(""); private set
    var progress by mutableStateOf(0f); private set
    var error by mutableStateOf<String?>(null); private set
    /** bumps whenever the clip folder changes, so the grid reloads */
    var outputsVersion by mutableIntStateOf(0); private set

    /** last YouTube search */
    var found by mutableStateOf(emptyList<YtDownload.Found>()); private set
    var searching by mutableStateOf(false); private set

    private var job: Job? = null
    private var dlProcess: String? = null
    /** loudness per source id (decoding a 40-min track takes a while; keep it for repeat runs) */
    private val loudCache = HashMap<String, FloatArray>()

    fun clipsDir(ctx: Context) = File(ctx.getExternalFilesDir(null), "clips").apply { mkdirs() }
    private fun sourcesDir(ctx: Context) = File(ctx.getExternalFilesDir(null), "sources").apply { mkdirs() }

    fun outputs(ctx: Context): List<File> = clipsDir(ctx).listFiles()
        ?.filter { it.isFile && it.name.endsWith(".mp4") && !it.name.endsWith(ClipRenderer.PART) }
        ?.sortedByDescending { it.lastModified() } ?: emptyList()

    fun uriFor(ctx: Context, f: File): Uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)

    fun deleteOutput(f: File) { f.delete(); outputsVersion++ }

    fun clearError() { error = null }

    // ---------- sources ----------

    fun addYoutube(ctx: Context, url: String) = run("Скачиваю с YouTube") { downloadOne(ctx, url) }

    private suspend fun downloadOne(ctx: Context, url: String) {
        val id = UUID.randomUUID().toString().also { dlProcess = it }
        val file = withContext(Dispatchers.IO) {
            YtDownload.download(ctx, url, sourcesDir(ctx), store.current.proxy, id) { p -> scope.launch { progress = p } }
        }
        dlProcess = null
        addSource(ctx, Uri.fromFile(file), file.nameWithoutExtension.substringBeforeLast(" [").ifBlank { file.name })
    }

    // ---------- YouTube search / autopilot ----------

    private suspend fun searchNow(ctx: Context): List<YtDownload.Found> {
        val m = store.current.maker
        if (m.searchQuery.isBlank()) throw IllegalStateException("Введите, что искать на YouTube")
        // Already downloaded: compared by YouTube id (the file name keeps it; titles get characters replaced).
        val have = store.current.sources.mapNotNull { ytId(it.uri) }.toSet()
        return withContext(Dispatchers.IO) {
            YtDownload.search(ctx, m.searchQuery, m.ccOnly, m.minMinutes * 60L, store.current.proxy)
        }.filterNot { it.id in have }
            .also { found = it }
    }

    fun search(ctx: Context) {
        if (busy || searching) return
        searching = true; error = null
        scope.launch {
            try {
                if (searchNow(ctx).isEmpty()) error = "Ничего не нашлось — измените запрос" +
                    if (store.current.maker.ccOnly) " или выключите «Только Creative Commons»" else ""
            } catch (e: Exception) {
                error = e.message
            } finally { searching = false }
        }
    }

    /** Downloads the chosen search results into the sources, one by one. */
    fun downloadFound(ctx: Context, picks: List<YtDownload.Found>) = run("Скачиваю") {
        for ((i, f) in picks.withIndex()) {
            stage = "Скачиваю ${i + 1}/${picks.size}: ${f.title.take(40)}"
            downloadOne(ctx, f.url)
            found = found - f
        }
        stage = "Скачано: ${picks.size}"
    }

    /** Autopilot: search → download the most-watched [MakerSettings.autoTake] results → cut [count] clips. */
    fun autopilot(ctx: Context, count: Int) = run("Ищу на YouTube") { autopilotBody(ctx, count) }

    /**
     * Scheduled autopilot (from a background worker): the same search → download → cut, in the caller's
     * coroutine. Returns the new clip files. Throws [IllegalStateException] if the maker is already busy.
     */
    suspend fun autopilotNow(ctx: Context, count: Int): List<File> = withContext(Dispatchers.Main) {
        if (busy) throw IllegalStateException("Нарезчик занят — автопилот попробует в следующий раз")
        busy = true; error = null; stage = "Автопилот: ищу на YouTube"; progress = 0f
        job = coroutineContext[Job]
        try {
            autopilotBody(ctx, count)
        } catch (e: CancellationException) {
            stage = "Остановлено"; throw e
        } catch (e: Exception) {
            error = "Автопилот: " + (e.message ?: e.javaClass.simpleName); stage = ""; throw e
        } finally {
            busy = false; dlProcess = null; progress = 0f
        }
    }

    private suspend fun autopilotBody(ctx: Context, count: Int): List<File> {
        val take = searchNow(ctx).sortedByDescending { it.views }.take(store.current.maker.autoTake)
        if (take.isEmpty()) throw IllegalStateException("Ничего подходящего не нашлось — измените запрос")
        for ((i, f) in take.withIndex()) {
            stage = "Скачиваю ${i + 1}/${take.size}: ${f.title.take(40)}"
            progress = 0f
            downloadOne(ctx, f.url)
            found = found - f
        }
        return makeClips(ctx, count)
    }

    fun addFile(ctx: Context, uri: Uri) = run("Добавляю видео") {
        runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val name = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "video"
        addSource(ctx, uri, name.substringBeforeLast('.'))
    }

    /** YouTube id kept in our downloads' file names ("title [id].mp4"), or null. */
    private fun ytId(uri: String): String? =
        Regex("\\[([A-Za-z0-9_-]{11})]\\.[A-Za-z0-9]+$").find(Uri.decode(uri))?.groupValues?.get(1)

    /**
     * One entry per file: the same video added twice (a repeat download lands in the same file) would be cut
     * again at the same best moments. Merges duplicates, keeping all their used moments.
     */
    private fun dedupeSources() {
        val s = store.current.sources
        if (s.distinctBy { it.uri }.size == s.size) return
        store.update { st ->
            st.copy(sources = st.sources.groupBy { it.uri }.values.map { same ->
                same.first().copy(used = same.flatMap { it.used }.distinct())
            })
        }
        loudCache.keys.retainAll(store.current.sources.map { it.id }.toSet())
    }

    private suspend fun addSource(ctx: Context, uri: Uri, title: String) {
        dedupeSources()
        if (store.current.sources.any { it.uri == uri.toString() }) return // already there
        val s = withContext(Dispatchers.IO) {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(ctx, uri)
                val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
                var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
                if (dur <= 0 || w <= 0) throw IllegalStateException("Это не видео или файл повреждён")
                Source(UUID.randomUUID().toString(), uri.toString(), title, dur, w, h)
            } finally { r.release() }
        }
        store.update { it.copy(sources = it.sources + s) }
    }

    fun removeSource(ctx: Context, s: Source) {
        store.update { st -> st.copy(sources = st.sources.filterNot { it.id == s.id }) }
        loudCache.remove(s.id)
        // Delete our own downloaded copy; leave the user's own files alone.
        Uri.parse(s.uri).takeIf { it.scheme == "file" }?.path?.let { p ->
            if (p.startsWith(sourcesDir(ctx).path)) File(p).delete()
        }
    }

    fun clearSources(ctx: Context) = store.current.sources.forEach { removeSource(ctx, it) }

    // ---------- making clips ----------

    /** Cuts [count] clips spread over all sources (round-robin), each at the best moment not used before. */
    fun generate(ctx: Context, count: Int) = run("Ищу лучшие моменты") { makeClips(ctx, count) }

    private suspend fun makeClips(ctx: Context, count: Int): List<File> {
        dedupeSources()
        val settings = store.current.maker
        val sources = store.current.sources
        if (sources.isEmpty()) throw IllegalStateException("Добавьте видео: ссылку YouTube или файл")
        val lenMs = settings.lengthSec * 1000L

        // Which moments to cut: per source, its best not-yet-used windows, then interleave.
        val perSource = sources.associateWith { (count + sources.size - 1) / sources.size + 1 }
        val plan = mutableListOf<Pair<Source, Long>>()
        for ((i, s) in sources.withIndex()) {
            stage = "Ищу лучшие моменты · ${i + 1}/${sources.size}"
            val uri = Uri.parse(s.uri)
            val db = loudCache[s.id] ?: withContext(Dispatchers.IO) {
                Highlights.loudness(ctx, uri, s.durationMs) { p -> scope.launch { progress = p } }
            }.also { loudCache[s.id] = it }
            val starts = if (db.isEmpty()) Highlights.evenly(s.durationMs, lenMs, perSource.getValue(s), s.used)
            else Highlights.pick(db, s.durationMs, lenMs, perSource.getValue(s), s.used)
            starts.forEach { plan += s to it }
        }
        val ordered = plan.groupBy { it.first.id }.values.let { groups ->
            (0 until (groups.maxOfOrNull { it.size } ?: 0)).flatMap { k -> groups.mapNotNull { it.getOrNull(k) } }
        }.take(count)
        if (ordered.isEmpty()) throw IllegalStateException("Новых моментов не осталось — добавьте другое видео")

        val banner = withContext(Dispatchers.IO) { ClipRenderer.loadBanner(ctx, settings.bannerUri) }
        val videoBanner = if (settings.bannerVideoUri.isBlank()) null else {
            stage = "Готовлю видео-баннер"
            BannerInsert.prepare(ctx, settings.bannerVideoUri)
        }
        val dir = clipsDir(ctx)
        val made = mutableListOf<File>()
        for ((n, pair) in ordered.withIndex()) {
            val (s, start) = pair
            stage = "Клип ${n + 1} из ${ordered.size}"
            progress = 0f
            val end = (start + lenMs).coerceAtMost(s.durationMs)
            val out = File(dir, "clip_%04d.mp4".format(nextNumber(dir)))
            ClipRenderer.render(ctx, Uri.parse(s.uri), s.width, s.height, start, end, settings, banner, out) {
                progress = if (videoBanner == null) it else it * 0.5f
            }
            if (videoBanner != null) {
                stage = "Клип ${n + 1} из ${ordered.size} · вставляю баннер"
                progress = 0.6f
                try {
                    BannerInsert.apply(ctx, out, videoBanner, settings)
                } catch (e: CancellationException) {
                    out.delete(); throw e
                } catch (e: Exception) {
                    out.delete()
                    throw IllegalStateException("Видео-баннер: ${e.message}")
                }
            }
            store.update { st ->
                st.copy(sources = st.sources.map { if (it.id == s.id) it.copy(used = it.used + start) else it })
            }
            made += out
            outputsVersion++
        }
        stage = "Готово: ${ordered.size} клипов"
        return made
    }

    private fun nextNumber(dir: File): Int =
        (dir.listFiles()?.mapNotNull { Regex("clip_(\\d+)").find(it.name)?.groupValues?.get(1)?.toIntOrNull() }?.maxOrNull() ?: 0) + 1

    fun cancel() {
        dlProcess?.let { YtDownload.cancel(it) }
        job?.cancel()
    }

    private fun run(title: String, block: suspend () -> Unit) {
        if (busy) return
        busy = true; error = null; stage = title; progress = 0f
        job = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                stage = "Остановлено"
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
                stage = ""
            } finally {
                busy = false; dlProcess = null; progress = 0f
            }
        }
    }
}
