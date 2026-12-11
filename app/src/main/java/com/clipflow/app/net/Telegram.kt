package com.clipflow.app.net

import com.clipflow.app.ClipflowApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException

/**
 * Telegram Bot API, called straight from the phone (through the app's proxy when it is on).
 * The bot is the user's own: they create it with @BotFather and paste its token in Settings.
 */
object Telegram {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val settings get() = ClipflowApp.instance.store.current.telegram

    /** One Bot API call; returns its "result" or throws with Telegram's description. */
    fun call(token: String, method: String, params: JsonObject = JsonObject(emptyMap())): JsonElement {
        val req = Request.Builder()
            .url("https://api.telegram.org/bot$token/$method")
            .post(params.toString().toRequestBody("application/json".toMediaType()))
            .build()
        ClipflowApp.instance.http.client.newCall(req).execute().use { r ->
            val text = r.body.string()
            val j = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
                ?: throw IOException("Telegram: HTTP ${r.code}")
            if (j["ok"]?.jsonPrimitive?.boolean != true) {
                throw IOException("Telegram: " + (j["description"]?.jsonPrimitive?.content ?: "HTTP ${r.code}"))
            }
            return j["result"] ?: JsonObject(emptyMap())
        }
    }

    /** Inline keyboard: rows of (label, callback data). */
    fun keyboard(rows: List<List<Pair<String, String>>>): JsonObject = buildJsonObject {
        putJsonArray("inline_keyboard") {
            rows.forEach { row ->
                add(buildJsonArray { row.forEach { (label, data) -> add(buildJsonObject { put("text", label); put("callback_data", data) }) } })
            }
        }
    }

    fun send(text: String, keyboard: JsonObject? = null, chatId: Long = settings.chatId, token: String = settings.token) {
        call(token, "sendMessage", buildJsonObject {
            put("chat_id", chatId)
            put("text", text.take(4000))
            put("disable_web_page_preview", true)
            if (keyboard != null) put("reply_markup", keyboard)
        })
    }

    /** Fire-and-forget event for the owner (published, failed, autopilot…), if notifications are on. */
    fun event(text: String) {
        val s = settings
        if (!s.enabled || !s.notify || s.token.isBlank() || s.chatId == 0L) return
        scope.launch { runCatching { send(text) } }
    }

    /** Downloads a file the user sent to the bot (Bot API limit: 20 MB). */
    fun download(token: String, fileId: String, dest: File) {
        val info = call(token, "getFile", buildJsonObject { put("file_id", fileId) }).jsonObject
        val path = info["file_path"]?.jsonPrimitive?.content ?: throw IOException("Telegram не отдал файл")
        val req = Request.Builder().url("https://api.telegram.org/file/bot$token/$path").build()
        ClipflowApp.instance.http.client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Не удалось скачать файл: HTTP ${r.code}")
            dest.parentFile?.mkdirs()
            dest.outputStream().use { out -> r.body.byteStream().copyTo(out) }
        }
    }

    fun updates(token: String, offset: Long): JsonArray = call(token, "getUpdates", buildJsonObject {
        put("offset", offset)
        put("timeout", 50)
        putJsonArray("allowed_updates") { add(kotlinx.serialization.json.JsonPrimitive("message")); add(kotlinx.serialization.json.JsonPrimitive("callback_query")) }
    }) as JsonArray
}
