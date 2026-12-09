package com.clipflow.app.net

import android.content.ContentResolver
import android.net.Uri
import com.clipflow.app.data.Account
import com.clipflow.app.data.Store
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class TikTokException(message: String) : Exception(message)

/**
 * TikTok Open API v2: OAuth tokens, user info, and the Content Posting API "upload to inbox" flow
 * (the video lands in the creator's TikTok inbox / drafts; they publish it from the TikTok app).
 */
class TikTokApi(private val http: Http, private val store: Store) {
    private val json = Json { ignoreUnknownKeys = true }
    private val base = "https://open.tiktokapis.com"

    // ---------- OAuth ----------

    fun exchangeCode(code: String, codeVerifier: String): Account {
        val app = store.current.tiktok
        val body = FormBody.Builder()
            .add("client_key", app.clientKey)
            .add("client_secret", app.clientSecret)
            .add("code", code)
            .add("grant_type", "authorization_code")
            .add("redirect_uri", app.redirectUri)
            .add("code_verifier", codeVerifier)
            .build()
        val tokens = postForm("$base/v2/oauth/token/", body)
        val access = tokens.str("access_token")
        val (name, avatar) = userInfo(access)
        return tokens.toAccount(name, avatar)
    }

    /** Returns an account whose access token is valid for at least a minute (refreshing if needed). */
    fun freshAccount(openId: String): Account {
        val a = store.account(openId) ?: throw TikTokException("Аккаунт не найден")
        if (a.accessExpiresAt > System.currentTimeMillis() + 60_000) return a
        if (a.needsRelogin) throw TikTokException("Срок входа истёк — войдите в ${a.displayName} заново")
        val app = store.current.tiktok
        val body = FormBody.Builder()
            .add("client_key", app.clientKey)
            .add("client_secret", app.clientSecret)
            .add("grant_type", "refresh_token")
            .add("refresh_token", a.refreshToken)
            .build()
        val refreshed = postForm("$base/v2/oauth/token/", body).toAccount(a.displayName, a.avatarUrl)
            .copy(uploads = a.uploads)
        store.upsertAccount(refreshed)
        return refreshed
    }

    private fun userInfo(accessToken: String): Pair<String, String> {
        val req = Request.Builder()
            .url("$base/v2/user/info/?fields=open_id,display_name,avatar_url")
            .header("Authorization", "Bearer $accessToken")
            .build()
        val user = call(req)["data"]?.jsonObject?.get("user")?.jsonObject
        return (user?.str("display_name") ?: "TikTok") to (user?.str("avatar_url") ?: "")
    }

    private fun JsonObject.toAccount(name: String, avatar: String): Account {
        val now = System.currentTimeMillis()
        return Account(
            openId = str("open_id"),
            displayName = name,
            avatarUrl = avatar,
            accessToken = str("access_token"),
            refreshToken = str("refresh_token"),
            accessExpiresAt = now + this["expires_in"]!!.jsonPrimitive.long * 1000,
            refreshExpiresAt = now + this["refresh_expires_in"]!!.jsonPrimitive.long * 1000,
        )
    }

    // ---------- Upload to inbox (drafts) ----------

    data class Init(val publishId: String, val uploadUrl: String, val chunkSize: Long, val chunks: Int)

    fun initInboxUpload(accessToken: String, videoSize: Long): Init {
        // TikTok rules: one chunk if <= 64 MB; otherwise 10 MB chunks, the last one takes the remainder.
        val chunkSize = if (videoSize <= 64L * 1024 * 1024) videoSize else 10L * 1024 * 1024
        val chunks = if (videoSize <= 64L * 1024 * 1024) 1 else (videoSize / chunkSize).toInt()
        val payload = buildJsonObject {
            putJsonObject("source_info") {
                put("source", "FILE_UPLOAD")
                put("video_size", videoSize)
                put("chunk_size", chunkSize)
                put("total_chunk_count", chunks)
            }
        }
        val req = Request.Builder()
            .url("$base/v2/post/publish/inbox/video/init/")
            .header("Authorization", "Bearer $accessToken")
            .post(payload.toString().toRequestBody(JSON))
            .build()
        val data = call(req)["data"]!!.jsonObject
        return Init(data.str("publish_id"), data.str("upload_url"), chunkSize, chunks)
    }

    fun uploadChunks(resolver: ContentResolver, uri: Uri, size: Long, init: Init, onProgress: (Float) -> Unit) {
        resolver.openInputStream(uri)?.use { input ->
            var offset = 0L
            for (i in 0 until init.chunks) {
                val len = if (i == init.chunks - 1) size - offset else init.chunkSize
                val bytes = input.readNBytesCompat(len.toInt())
                val req = Request.Builder()
                    .url(init.uploadUrl)
                    .header("Content-Range", "bytes $offset-${offset + len - 1}/$size")
                    .put(bytes.toRequestBody(MP4))
                    .build()
                http.client.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) throw TikTokException("Загрузка части ${i + 1}/${init.chunks}: HTTP ${r.code}")
                }
                offset += len
                onProgress(offset.toFloat() / size)
            }
        } ?: throw TikTokException("Не удалось открыть видео")
    }

    /** PROCESSING_UPLOAD, PROCESSING_DOWNLOAD, SEND_TO_USER_INBOX, PUBLISH_COMPLETE or FAILED (+ reason). */
    fun status(accessToken: String, publishId: String): Pair<String, String?> {
        val req = Request.Builder()
            .url("$base/v2/post/publish/status/fetch/")
            .header("Authorization", "Bearer $accessToken")
            .post(buildJsonObject { put("publish_id", publishId) }.toString().toRequestBody(JSON))
            .build()
        val data = call(req)["data"]!!.jsonObject
        return data.str("status") to data["fail_reason"]?.jsonPrimitive?.content
    }

    // ---------- helpers ----------

    private fun postForm(url: String, body: FormBody): JsonObject {
        val obj = call(Request.Builder().url(url).post(body).build())
        obj["error"]?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() }?.let {
            throw TikTokException("Вход: ${obj["error_description"]?.jsonPrimitive?.content ?: it}")
        }
        return obj
    }

    private fun call(req: Request): JsonObject {
        http.client.newCall(req).execute().use { r ->
            val text = r.body.string()
            val obj = runCatching { json.parseToJsonElement(text).jsonObject }
                .getOrElse { throw TikTokException("HTTP ${r.code}: ${text.take(200)}") }
            val err = obj["error"]
            if (err is JsonObject) {
                val code = err.str("code")
                if (code != "ok" && code.isNotEmpty()) throw TikTokException("$code: ${err.str("message")}")
            }
            if (!r.isSuccessful && err !is JsonObject && obj["error"] == null) throw TikTokException("HTTP ${r.code}")
            return obj
        }
    }

    private fun JsonObject.str(key: String) = this[key]?.jsonPrimitive?.content ?: ""

    companion object {
        private val JSON = "application/json; charset=UTF-8".toMediaType()
        private val MP4 = "video/mp4".toMediaType()
    }
}

private fun java.io.InputStream.readNBytesCompat(n: Int): ByteArray {
    val buf = ByteArray(n)
    var read = 0
    while (read < n) {
        val r = read(buf, read, n - read)
        if (r < 0) break
        read += r
    }
    return if (read == n) buf else buf.copyOf(read)
}

@Suppress("unused")
private fun JsonObject.intOr(key: String, def: Int) = this[key]?.jsonPrimitive?.int ?: def
