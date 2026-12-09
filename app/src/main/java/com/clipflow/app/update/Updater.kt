package com.clipflow.app.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.clipflow.app.BuildConfig
import com.clipflow.app.ClipflowApp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Request
import java.io.File
import java.io.IOException

/** A newer build published as a GitHub Release with an .apk asset. */
data class Release(
    val version: String,
    val notes: String,
    val apkUrl: String,
    val apkSize: Long,
)

/**
 * Self-update through GitHub Releases: reads the latest release of [BuildConfig.UPDATE_REPO],
 * downloads its APK and hands it to the Android installer. Android only accepts the update
 * if it is signed with the same key as the installed app.
 */
object Updater {
    val repo: String get() = BuildConfig.UPDATE_REPO
    val isConfigured: Boolean get() = repo.contains('/')

    fun currentVersion(ctx: Context): String =
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "0"

    /** The latest release if it is newer than this build, else null. */
    fun check(ctx: Context): Release? {
        if (!isConfigured) return null
        val req = Request.Builder()
            .url("https://api.github.com/repos/$repo/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .build()
        val json = ClipflowApp.instance.http.client.newCall(req).execute().use { r ->
            if (r.code == 404) return null // no releases yet
            if (!r.isSuccessful) throw IOException("GitHub: HTTP ${r.code}")
            Json.parseToJsonElement(r.body.string()).jsonObject
        }
        val version = json.str("tag_name").removePrefix("v").removePrefix("V")
        if (compare(version, currentVersion(ctx)) <= 0) return null
        val apk = json["assets"]?.jsonArray?.map { it.jsonObject }
            ?.firstOrNull { it.str("name").endsWith(".apk", ignoreCase = true) }
            ?: return null
        return Release(
            version = version,
            notes = json.str("body").trim(),
            apkUrl = apk.str("browser_download_url"),
            apkSize = apk["size"]?.jsonPrimitive?.longOrNull ?: 0L,
        )
    }

    /** Downloads the APK into the app cache, reporting progress 0..1. */
    fun download(ctx: Context, release: Release, onProgress: (Float) -> Unit): File {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val out = File(dir, "clipflow-${release.version}.apk")
        val req = Request.Builder().url(release.apkUrl).build()
        ClipflowApp.instance.http.client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Загрузка: HTTP ${r.code}")
            val total = r.body.contentLength().takeIf { it > 0 } ?: release.apkSize
            r.body.byteStream().use { input ->
                out.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        done += n
                        if (total > 0) onProgress((done.toFloat() / total).coerceIn(0f, 1f))
                    }
                }
            }
        }
        return out
    }

    /** True when Android lets this app install APKs (the user grants it once in system settings). */
    fun canInstall(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()

    fun openInstallPermission(ctx: Context) {
        ctx.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    fun install(ctx: Context, apk: File) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", apk)
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    /** Compares dotted versions like 0.10.2 vs 0.9.0; non-numeric parts count as 0. */
    fun compare(a: String, b: String): Int {
        val x = a.split('.', '-').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.', '-').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d
        }
        return 0
    }

    private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull ?: ""
}
