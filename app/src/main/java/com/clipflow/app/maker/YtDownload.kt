package com.clipflow.app.maker

import android.content.Context
import com.clipflow.app.data.ProxySettings
import com.clipflow.app.data.ProxyType
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.net.URLEncoder

/** YouTube download with yt-dlp running on the phone (python + ffmpeg bundled by youtubedl-android). */
object YtDownload {
    @Volatile private var ready = false
    @Volatile private var updated = false

    @Synchronized
    fun init(ctx: Context) {
        if (ready) return
        YoutubeDL.getInstance().init(ctx)
        FFmpeg.getInstance().init(ctx)
        ready = true
    }

    /** YouTube breaks old yt-dlp versions often: update once per app run (best effort). */
    private fun updateOnce(ctx: Context) {
        if (updated) return
        updated = true
        // Never let a slow GitHub hold up a download: give the update 20 s, then go on with the bundled yt-dlp.
        val t = Thread { runCatching { YoutubeDL.getInstance().updateYoutubeDL(ctx, YoutubeDL.UpdateChannel.STABLE) } }
        t.isDaemon = true
        t.start()
        t.join(20_000)
    }

    fun cancel(processId: String) = runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }

    /** Downloads [url] (≤1080p, H.264 preferred: every phone decodes it) into [dir]; returns the file. */
    fun download(ctx: Context, url: String, dir: File, proxy: ProxySettings, processId: String, onProgress: (Float) -> Unit): File {
        init(ctx)
        updateOnce(ctx)
        dir.mkdirs()
        val req = YoutubeDLRequest(url.trim())
            .addOption("--no-playlist")
            .addOption("-f", "bv*[height<=1080][vcodec^=avc1]+ba[ext=m4a]/bv*[height<=1080]+ba/b[height<=1080]/b")
            .addOption("--merge-output-format", "mp4")
            .addOption("-o", File(dir, "%(title).60B [%(id)s].%(ext)s").path)
            .addOption("--print", "after_move:filepath")
            .addOption("--no-mtime")
        proxyUrl(proxy)?.let { req.addOption("--proxy", it) }
        val resp = try {
            YoutubeDL.getInstance().execute(req, processId) { pct, _, _ -> onProgress((pct / 100f).coerceIn(0f, 1f)) }
        } catch (e: YoutubeDL.CanceledException) {
            throw IllegalStateException("Отменено")
        } catch (e: Exception) {
            throw IllegalStateException(explain(e.message.orEmpty()))
        }
        val path = resp.out.lines().map { it.trim() }.lastOrNull { it.isNotEmpty() && File(it).isFile }
            ?: throw IllegalStateException("yt-dlp не сообщил, куда сохранил видео")
        return File(path)
    }

    data class Found(val id: String, val title: String, val durationSec: Long, val channel: String, val views: Long) {
        val url get() = "https://www.youtube.com/watch?v=$id"
        val thumb get() = "https://i.ytimg.com/vi/$id/mqdefault.jpg"
    }

    /**
     * YouTube search (no API key: yt-dlp reads the results page). [ccOnly] keeps only videos whose authors
     * allow reuse (Creative Commons); [minSec] drops short videos that are not worth cutting.
     */
    fun search(ctx: Context, query: String, ccOnly: Boolean, minSec: Long, proxy: ProxySettings, limit: Int = 30): List<Found> {
        init(ctx)
        updateOnce(ctx)
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        // sp=EgIwAQ%3D%3D is YouTube's own "Creative Commons" filter.
        val url = "https://www.youtube.com/results?search_query=$q" + if (ccOnly) "&sp=EgIwAQ%253D%253D" else ""
        val req = YoutubeDLRequest(url)
            .addOption("--flat-playlist")
            .addOption("--playlist-end", limit)
            .addOption("--print", "%(id)s\t%(title)s\t%(duration)s\t%(channel)s\t%(view_count)s")
        proxyUrl(proxy)?.let { req.addOption("--proxy", it) }
        val resp = try {
            YoutubeDL.getInstance().execute(req)
        } catch (e: Exception) {
            throw IllegalStateException(explain(e.message.orEmpty()))
        }
        return resp.out.lines().mapNotNull { line ->
            val f = line.split('\t')
            if (f.size < 5 || f[0].length != 11) return@mapNotNull null
            Found(
                id = f[0], title = f[1],
                durationSec = f[2].toDoubleOrNull()?.toLong() ?: 0,
                channel = f[3].takeIf { it != "NA" }.orEmpty(),
                views = f[4].toLongOrNull() ?: 0,
            )
        }.filter { it.durationSec == 0L || it.durationSec >= minSec } // live/unknown length: keep, the user decides
    }

    private fun proxyUrl(p: ProxySettings): String? {
        if (!p.enabled || p.host.isBlank()) return null
        val scheme = if (p.type == ProxyType.SOCKS) "socks5" else "http"
        val auth = if (p.username.isBlank()) "" else
            URLEncoder.encode(p.username, "UTF-8") + ":" + URLEncoder.encode(p.password, "UTF-8") + "@"
        return "$scheme://$auth${p.host.trim()}:${p.port}"
    }

    private fun explain(msg: String): String {
        val m = msg.lowercase()
        return when {
            "confirm you" in m || "not a bot" in m -> "YouTube просит подтвердить, что вы не бот — включите прокси/VPN или попробуйте позже"
            "private video" in m -> "Видео приватное"
            "video unavailable" in m -> "Видео недоступно"
            "unsupported url" in m || "is not a valid url" in m -> "Это не ссылка на видео YouTube"
            "failed to resolve" in m || "getaddrinfo" in m || "timed out" in m -> "Нет связи с YouTube — проверьте интернет или прокси"
            else -> msg.lines().lastOrNull { it.contains("ERROR") }?.substringAfter("ERROR:")?.trim()
                ?.ifEmpty { null } ?: msg.take(200)
        }
    }
}
