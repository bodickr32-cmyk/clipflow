package com.clipflow.app.work

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.clipflow.app.ClipflowApp
import com.clipflow.app.R
import com.clipflow.app.data.Clip
import com.clipflow.app.data.ClipStatus
import com.clipflow.app.maker.Maker
import com.clipflow.app.net.Telegram
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Keeps the user's Telegram bot answering: long-polls the Bot API from the phone, no server.
 * Only the chat that sent "/start <code>" (the code shown in Settings) may use it.
 */
class TelegramService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = NotificationCompat.Builder(this, ClipflowApp.CHANNEL_WORK)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Telegram-бот Clipflow")
            .setContentText("Принимает команды")
            .setOngoing(true)
            .build()
        runCatching {
            when {
                Build.VERSION.SDK_INT >= 34 -> startForeground(NOTE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
                Build.VERSION.SDK_INT >= 29 -> startForeground(NOTE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                else -> startForeground(NOTE, n)
            }
        }.onFailure { stopSelf(); return START_NOT_STICKY }
        if (job?.isActive != true) job = scope.launch { loop() }
        return START_STICKY
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    private suspend fun loop() {
        val prefs = getSharedPreferences("tg", MODE_PRIVATE)
        var lastError = ""
        while (scope.isActive) {
            val s = ClipflowApp.instance.store.current.telegram
            if (!s.enabled || s.token.isBlank()) { stopSelf(); return }
            // Per bot: a new token must not skip the new bot's first messages.
            val key = "offset_" + s.token.substringBefore(':')
            var offset = prefs.getLong(key, 0)
            try {
                val ups = Telegram.updates(s.token, offset)
                for (u in ups) {
                    val o = u.jsonObject
                    offset = o["update_id"]!!.jsonPrimitive.long + 1
                    prefs.edit().putLong(key, offset).apply()
                    runCatching { Bot.handle(this, o) }
                        .onFailure { e -> Bot.chatOf(o)?.let { runCatching { Telegram.send("Ошибка: ${e.message}", chatId = it) } } }
                }
                lastError = ""
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = e.message ?: e.javaClass.simpleName
                if (msg != lastError) ClipflowApp.instance.store.update { it.copy(telegram = it.telegram.copy(lastError = msg)) }
                lastError = msg
                delay(15_000)
            }
        }
    }

    companion object {
        private const val NOTE = 7305

        /** Starts or stops the bot to match the settings. */
        fun apply(ctx: Context) {
            val s = ClipflowApp.instance.store.current.telegram
            val i = Intent(ctx, TelegramService::class.java)
            if (s.enabled && s.token.isNotBlank()) runCatching { ContextCompat.startForegroundService(ctx, i) }
            else ctx.stopService(i)
        }
    }
}

/** After a reboot: start the bot again and re-arm the post alarms (a reboot clears alarms). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        // ClipflowApp.onCreate already re-arms alarms for queued clips.
        TelegramService.apply(ctx)
    }
}

/** What the bot understands. */
private object Bot {
    private val store get() = ClipflowApp.instance.store
    private val time = SimpleDateFormat("dd.MM HH:mm", Locale("ru"))

    /** A video sent to the bot, waiting for the account and time buttons. */
    private class Incoming(val file: File, val caption: String, var accounts: List<String> = emptyList())
    private val incoming = HashMap<String, Incoming>()

    fun chatOf(u: JsonObject): Long? =
        (u["message"] ?: u["callback_query"]?.jsonObject?.get("message"))?.jsonObject?.get("chat")?.jsonObject?.get("id")?.jsonPrimitive?.long

    fun handle(ctx: Context, u: JsonObject) {
        val s = store.current.telegram
        val chat = chatOf(u) ?: return
        val msg = u["message"]?.jsonObject
        val text = msg?.get("text")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

        // Pairing: the first chat that sends the code from Settings becomes the owner.
        if (s.chatId == 0L) {
            val code = text.removePrefix("/start").trim()
            if (s.pairCode.isNotBlank() && code == s.pairCode) {
                store.update { it.copy(telegram = it.telegram.copy(chatId = chat, pairCode = "")) }
                Telegram.send("Готово, бот привязан к Clipflow.\n\n$HELP", chatId = chat)
            } else {
                Telegram.send("Отправьте /start и код из Clipflow (Настройки → Telegram-бот).", chatId = chat)
            }
            return
        }
        if (chat != s.chatId) { Telegram.send("Это личный бот, доступа нет.", chatId = chat); return }

        u["callback_query"]?.jsonObject?.let { cb ->
            runCatching { Telegram.call(s.token, "answerCallbackQuery", buildJsonObject { put("callback_query_id", cb["id"]!!.jsonPrimitive.content) }) }
            return callback(ctx, cb["data"]?.jsonPrimitive?.contentOrNull.orEmpty())
        }
        if (msg == null) return

        val video = msg["video"]?.jsonObject
            ?: msg["document"]?.jsonObject?.takeIf { it["mime_type"]?.jsonPrimitive?.contentOrNull?.startsWith("video/") == true }
        if (video != null) return receiveVideo(ctx, s.token, video, msg["caption"]?.jsonPrimitive?.contentOrNull)

        val cmd = text.substringBefore(' ').substringBefore('@').lowercase()
        val arg = text.substringAfter(' ', "").trim()
        when (cmd) {
            "/start", "/help" -> Telegram.send(HELP)
            "/status" -> Telegram.send(status())
            "/fails" -> fails()
            "/retry" -> Telegram.send(retry(ctx))
            "/accounts" -> Telegram.send(
                store.current.accounts.joinToString("\n") { "• ${it.displayName} — выложено ${it.uploads}" }.ifEmpty { "Аккаунтов нет" },
            )
            "/caption" -> if (arg.isBlank()) Telegram.send("Текущее описание:\n${store.current.lastCaption.ifBlank { "(пусто)" }}\n\nИзменить: /caption новый текст")
                else { store.update { it.copy(lastCaption = arg) }; Telegram.send("Описание сохранено.") }
            "/auto" -> autopilotMenu()
            "/make" -> { runAutopilot(ctx); Telegram.send("Запустил автопилот: ищу, качаю и нарезаю. Напишу, когда ролики встанут в очередь.") }
            else -> Telegram.send("Не понял.\n\n$HELP")
        }
    }

    private fun status(): String {
        val clips = store.current.clips
        val now = System.currentTimeMillis()
        val dayAgo = now - 24 * 3600_000L
        val queued = clips.filter { it.status == ClipStatus.QUEUED || it.status == ClipStatus.READY || it.status == ClipStatus.UPLOADING }
            .sortedBy { it.scheduledAt }
        val done = clips.count { it.status == ClipStatus.PUBLISHED && it.updatedAt > dayAgo }
        val failed = clips.count { it.status == ClipStatus.FAILED }
        val auto = store.current.maker
        val head = "В очереди: ${queued.size} · выложено за сутки: $done · ошибок: $failed\n" +
            "Автопилот: " + (if (auto.autoEnabled) "вкл, каждые ${auto.autoEveryHours} ч по ${auto.autoClips}" else "выкл")
        val next = queued.take(8).joinToString("\n") { "• ${time.format(Date(it.scheduledAt))} → ${accName(it.accountOpenId)}" + if (it.status == ClipStatus.UPLOADING) " (публикуется)" else "" }
        return if (next.isEmpty()) head else "$head\n\nБлижайшие:\n$next"
    }

    private fun fails() {
        val f = store.current.clips.filter { it.status == ClipStatus.FAILED }.sortedByDescending { it.scheduledAt }
        if (f.isEmpty()) return Telegram.send("Ошибок нет.")
        val text = f.take(10).joinToString("\n\n") { "• ${time.format(Date(it.scheduledAt))} → ${accName(it.accountOpenId)}\n${it.error?.lineSequence()?.firstOrNull().orEmpty()}" }
        Telegram.send("Ошибки (${f.size}):\n\n$text", Telegram.keyboard(listOf(listOf("Повторить все" to "retry"))))
    }

    private fun retry(ctx: Context): String {
        val f = store.current.clips.filter { it.status == ClipStatus.FAILED }
        if (f.isEmpty()) return "Повторять нечего."
        val now = System.currentTimeMillis()
        f.forEachIndexed { k, c ->
            store.updateClip(c.id) { it.copy(status = ClipStatus.QUEUED, error = null, scheduledAt = now + 60_000L + k * 3 * 60_000L) }
            store.clip(c.id)?.let { UploadWorker.schedule(ctx, it) }
        }
        return "Поставил заново: ${f.size}, первый через минуту, дальше каждые 3 минуты."
    }

    private fun autopilotMenu() {
        val m = store.current.maker
        Telegram.send(
            "Автопилот: " + (if (m.autoEnabled) "включён" else "выключен") +
                "\nЗапрос: ${m.searchQuery.ifBlank { "(не задан)" }}\nКаждые ${m.autoEveryHours} ч, по ${m.autoClips} клипа, шаг ${m.autoGapMin} мин",
            Telegram.keyboard(listOf(
                listOf((if (m.autoEnabled) "Выключить" else "Включить") to "auto:toggle"),
                listOf("Нарезать сейчас" to "auto:now"),
            )),
        )
    }

    private fun runAutopilot(ctx: Context) {
        WorkManager.getInstance(ctx).enqueue(
            OneTimeWorkRequestBuilder<AutopilotWorker>().setInputData(workDataOf(AutopilotWorker.KEY_FORCE to true)).build(),
        )
    }

    private fun receiveVideo(ctx: Context, token: String, v: JsonObject, caption: String?) {
        val size = v["file_size"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0
        if (size > 20L * 1024 * 1024) return Telegram.send("Видео больше 20 МБ: Telegram не даёт ботам скачивать такие. Сожмите его или добавьте на телефоне.")
        Telegram.send("Скачиваю видео…")
        val dir = File(ctx.getExternalFilesDir(null), "clips")
        val f = File(dir, "tg_${System.currentTimeMillis()}.mp4")
        Telegram.download(token, v["file_id"]!!.jsonPrimitive.content, f)
        val key = UUID.randomUUID().toString().take(8)
        incoming[key] = Incoming(f, caption?.trim().orEmpty().ifBlank { store.current.lastCaption })
        val accs = store.current.accounts
        if (accs.isEmpty()) return Telegram.send("Видео сохранено, но аккаунтов нет. Добавьте аккаунт в Clipflow.")
        val rows = accs.mapIndexed { i, a -> listOf(a.displayName to "a:$key:$i") }.toMutableList()
        if (accs.size > 1) rows += listOf("Во все аккаунты" to "a:$key:*")
        Telegram.send("Куда выложить?", Telegram.keyboard(rows))
    }

    private fun callback(ctx: Context, data: String) {
        val parts = data.split(':')
        when (parts[0]) {
            "retry" -> Telegram.send(retry(ctx))
            "auto" -> when (parts.getOrNull(1)) {
                "toggle" -> {
                    store.update { it.copy(maker = it.maker.copy(autoEnabled = !it.maker.autoEnabled)) }
                    AutopilotWorker.apply(ctx)
                    Telegram.send("Автопилот " + if (store.current.maker.autoEnabled) "включён." else "выключен.")
                }
                "now" -> { runAutopilot(ctx); Telegram.send("Запустил автопилот. Напишу, когда ролики встанут в очередь.") }
            }
            "a" -> {
                val inc = incoming[parts[1]] ?: return Telegram.send("Это видео уже обработано или бот перезапускался. Пришлите его ещё раз.")
                val accs = store.current.accounts
                inc.accounts = if (parts[2] == "*") accs.map { it.openId } else listOfNotNull(accs.getOrNull(parts[2].toInt())?.openId)
                Telegram.send(
                    "Когда?",
                    Telegram.keyboard(listOf(
                        listOf("Сейчас" to "t:${parts[1]}:2", "Через 1 ч" to "t:${parts[1]}:60"),
                        listOf("Через 3 ч" to "t:${parts[1]}:180", "Сегодня в 19:00" to "t:${parts[1]}:eve"),
                    )),
                )
            }
            "t" -> {
                val inc = incoming.remove(parts[1]) ?: return Telegram.send("Это видео уже обработано. Пришлите его ещё раз.")
                val at = if (parts[2] == "eve") evening() else System.currentTimeMillis() + parts[2].toLong() * 60_000L
                val uri = Maker.uriFor(ctx, inc.file).toString()
                // Several accounts: a few minutes apart, so the auto-poster does them one after another.
                val clips = inc.accounts.mapIndexed { k, acc ->
                    Clip(UUID.randomUUID().toString(), uri, inc.file.name, inc.caption, acc, at + k * 5 * 60_000L)
                }
                store.addClips(clips)
                clips.forEach { UploadWorker.schedule(ctx, it) }
                Telegram.send("В очереди: ${clips.size} шт., первый ${time.format(Date(at))} → " + clips.joinToString { accName(it.accountOpenId) })
            }
        }
    }

    private fun evening(): Long {
        val c = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 19); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0) }
        if (c.timeInMillis < System.currentTimeMillis()) c.add(Calendar.DAY_OF_MONTH, 1)
        return c.timeInMillis
    }

    private fun accName(openId: String) = store.account(openId)?.displayName ?: "?"

    private const val HELP = "Что умею:\n" +
        "/status: очередь и ближайшие посты\n" +
        "/fails: ошибки, /retry: повторить их\n" +
        "/auto: автопилот (вкл/выкл, нарезать сейчас)\n" +
        "/make: нарезать ролики прямо сейчас\n" +
        "/caption текст: описание по умолчанию\n" +
        "/accounts: аккаунты\n\n" +
        "Пришлите видео (до 20 МБ), и я поставлю его в очередь. Подпись к видео станет описанием."
}
