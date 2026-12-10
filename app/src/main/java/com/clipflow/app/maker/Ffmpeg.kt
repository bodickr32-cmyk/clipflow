package com.clipflow.app.maker

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Runs the full ffmpeg build that ships with youtubedl-android (libx264, keying, blur, overlay…),
 * the same way that library runs it for yt-dlp: the binary is libffmpeg.so in the app's native libs,
 * its shared libraries are unpacked under noBackupFiles/youtubedl-android/packages.
 */
object Ffmpeg {
    fun binary(ctx: Context) = File(ctx.applicationInfo.nativeLibraryDir, "libffmpeg.so")

    private fun libPath(ctx: Context): String {
        val pkgs = File(ctx.noBackupFilesDir, "youtubedl-android/packages")
        return listOf("python", "ffmpeg").joinToString(":") { File(pkgs, "$it/usr/lib").absolutePath }
    }

    /** Runs ffmpeg with [args]; throws with the tail of its log on failure. Cancelling the coroutine kills it. */
    suspend fun run(ctx: Context, args: List<String>) = withContext(Dispatchers.IO) {
        YtDownload.init(ctx) // unpacks ffmpeg's libraries on first use
        val pb = ProcessBuilder(listOf(binary(ctx).absolutePath, "-hide_banner", "-nostdin", "-y") + args)
            .redirectErrorStream(true)
        pb.environment()["LD_LIBRARY_PATH"] = libPath(ctx)
        val proc = pb.start()
        val tail = ArrayDeque<String>()
        // Read the log on its own thread; this coroutine just waits, so "Stop" kills ffmpeg right away.
        val reader = Thread {
            runCatching {
                proc.inputStream.bufferedReader().forEachLine { l ->
                    synchronized(tail) { tail.addLast(l); if (tail.size > 12) tail.removeFirst() }
                }
            }
        }.apply { isDaemon = true; start() }
        try {
            while (proc.isAlive) delay(200)
            reader.join(1000)
            val code = proc.exitValue()
            if (code != 0) {
                val log = synchronized(tail) { tail.takeLast(4).joinToString(" | ") }
                throw IllegalStateException("ffmpeg ($code): " + log.take(400))
            }
        } finally {
            proc.destroy()
        }
    }
}
