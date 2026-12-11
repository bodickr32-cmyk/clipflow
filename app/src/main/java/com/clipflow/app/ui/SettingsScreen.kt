package com.clipflow.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import android.content.Intent
import android.provider.Settings
import com.clipflow.app.ClipflowApp
import com.clipflow.app.share.AutoPostService
import com.clipflow.app.share.ScreenUnlock
import com.clipflow.app.data.AppState
import com.clipflow.app.data.ProxySettings
import com.clipflow.app.data.ProxyType
import com.clipflow.app.data.TikTokApp
import com.clipflow.app.update.UpdateState
import com.clipflow.app.update.Updater
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(state: AppState) {
    val store = ClipflowApp.instance.store
    var key by remember { mutableStateOf(state.tiktok.clientKey) }
    var secret by remember { mutableStateOf(state.tiktok.clientSecret) }
    var redirect by remember { mutableStateOf(state.tiktok.redirectUri) }
    var saved by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Настройки", style = MaterialTheme.typography.headlineMedium)
        AutoPostCard()
        UnlockCard()
        TelegramCard(state)
        OutlinedButton(onClick = { Permissions.showAgain.value = true }, modifier = Modifier.fillMaxWidth()) {
            Text("Проверить разрешения")
        }
        Spacer(Modifier.height(8.dp))
        Text("TikTok API (необязательно)", style = MaterialTheme.typography.titleMedium)
        Text(
            "Не нужно, если публикуете через приложение TikTok. Только для автоматической загрузки в черновики: создайте приложение на developers.tiktok.com, добавьте продукты Login Kit и Content Posting API " +
                "(разрешения user.info.basic и video.upload), укажите Android package com.clipflow.app и Redirect URI ниже.",
            style = MaterialTheme.typography.bodySmall,
        )
        Field(key, { key = it; saved = false }, "Client key", Modifier.fillMaxWidth())
        Field(secret, { secret = it; saved = false }, "Client secret", Modifier.fillMaxWidth(), secret = true)
        Field(redirect, { redirect = it; saved = false }, "Redirect URI", Modifier.fillMaxWidth())
        Button(
            onClick = {
                store.update { it.copy(tiktok = TikTokApp(key.trim(), secret.trim(), redirect.trim())) }
                saved = true
            },
            modifier = Modifier.fillMaxWidth().height(50.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = C.Lime, contentColor = C.Bg),
        ) { Text(if (saved) "Сохранено" else "Сохранить", fontWeight = FontWeight.Bold) }
        Text(
            "Ключи и токены хранятся только на этом телефоне.",
            style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.height(8.dp))
        UpdatesCard()
    }
}

/** Turns on the accessibility service that presses "Post" in the TikTok app. */
@Composable
private fun AutoPostCard() {
    val ctx = LocalContext.current
    var on by remember { mutableStateOf(AutoPostService.isEnabled(ctx)) }
    // Re-check when the user comes back from system settings.
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) on = AutoPostService.isEnabled(ctx)
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(C.Surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Автопубликация в TikTok", fontWeight = FontWeight.SemiBold)
                Text(if (on) "Включена" else "Выключена", style = MaterialTheme.typography.bodySmall,
                    color = if (on) C.Lime else C.Muted)
            }
            OutlinedButton(onClick = {
                ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }) { Text(if (on) "Настроить" else "Включить") }
        }
        Text(
            "В назначенное время Clipflow откроет TikTok, проверит, какой аккаунт открыт, при необходимости " +
                "переключится на нужный, откроет ролик, впишет подпись и нажмёт «Опубликовать». Несколько роликов " +
                "идут по очереди. Включите в Спец. возможностях → «Clipflow: автопубликация в TikTok». " +
                "На заблокированном телефоне Clipflow сам включит экран и введёт PIN, если он указан ниже.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/** The user's own Telegram bot: token, pairing, notifications. */
@Composable
private fun TelegramCard(state: AppState) {
    val ctx = LocalContext.current
    val store = ClipflowApp.instance.store
    val tg = state.telegram
    val scope = rememberCoroutineScope()
    var token by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String?>(null) }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(C.Surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Telegram-бот", fontWeight = FontWeight.SemiBold)
        when {
            !tg.enabled || tg.token.isBlank() -> {
                Text(
                    "Бот присылает уведомления о публикациях и ошибках и принимает команды: очередь, повтор ошибок, " +
                        "автопилот. Ещё ему можно прислать видео, и он поставит его в очередь. Работает прямо с телефона, сервер не нужен.\n\n" +
                        "1. В Telegram откройте @BotFather → /newbot, придумайте имя.\n2. Скопируйте токен, который он пришлёт, и вставьте сюда.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Field(token, { token = it.trim(); msg = null }, "Токен бота", Modifier.fillMaxWidth(), secret = true)
                Button(
                    enabled = !busy && token.contains(':'),
                    onClick = {
                        busy = true
                        scope.launch {
                            val r = withContext(Dispatchers.IO) {
                                runCatching { com.clipflow.app.net.Telegram.call(token, "getMe") }
                            }
                            busy = false
                            r.onSuccess { me ->
                                val name = (me as kotlinx.serialization.json.JsonObject)["username"]
                                    ?.let { (it as kotlinx.serialization.json.JsonPrimitive).content }.orEmpty()
                                val code = (100000..999999).random().toString()
                                store.update {
                                    it.copy(telegram = com.clipflow.app.data.TelegramSettings(
                                        enabled = true, token = token, botName = name, pairCode = code,
                                    ))
                                }
                                token = ""
                                com.clipflow.app.work.TelegramService.apply(ctx)
                            }.onFailure { msg = "Не подошёл токен: ${it.message}" }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = C.Lime, contentColor = C.Bg),
                ) { Text(if (busy) "Проверяю…" else "Подключить", fontWeight = FontWeight.Bold) }
            }
            tg.chatId == 0L -> {
                Text("Бот @${tg.botName} подключён. Осталось привязать его к вам: откройте бота и нажмите «Start» " +
                    "(или отправьте ему /start ${tg.pairCode}).", style = MaterialTheme.typography.bodySmall)
                Button(
                    onClick = {
                        runCatching {
                            ctx.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://t.me/${tg.botName}?start=${tg.pairCode}"))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = C.Lime, contentColor = C.Bg),
                ) { Text("Открыть бота", fontWeight = FontWeight.Bold) }
            }
            else -> {
                Text("Бот @${tg.botName} привязан", style = MaterialTheme.typography.bodySmall, color = C.Lime)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Уведомления о публикациях", Modifier.weight(1f))
                    Switch(
                        checked = tg.notify,
                        onCheckedChange = { v -> store.update { it.copy(telegram = it.telegram.copy(notify = v)) } },
                        colors = SwitchDefaults.colors(checkedTrackColor = C.Lime, checkedThumbColor = C.Bg),
                    )
                }
                OutlinedButton(onClick = {
                    scope.launch {
                        msg = withContext(Dispatchers.IO) {
                            runCatching { com.clipflow.app.net.Telegram.send("Clipflow на связи 👋 /help: что я умею") }
                                .fold({ "Отправил тестовое сообщение" }, { "Ошибка: ${it.message}" })
                        }
                    }
                }) { Text("Проверить") }
            }
        }
        if (tg.enabled && tg.token.isNotBlank()) {
            if (tg.lastError.isNotBlank()) Text("Последняя ошибка связи: ${tg.lastError}. Если Telegram заблокирован, включите прокси ниже.",
                style = MaterialTheme.typography.bodySmall, color = C.Muted)
            OutlinedButton(onClick = {
                store.update { it.copy(telegram = com.clipflow.app.data.TelegramSettings()) }
                com.clipflow.app.work.TelegramService.apply(ctx)
            }) { Text("Отключить бота") }
        }
        msg?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

/** The screen-lock PIN the auto-poster types to post on a locked phone. */
@Composable
private fun UnlockCard() {
    val ctx = LocalContext.current
    var has by remember { mutableStateOf(ScreenUnlock.has(ctx)) }
    var bad by remember { mutableStateOf(ScreenUnlock.isBad(ctx)) }
    var pin by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(C.Surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Разблокировка для автопубликации", fontWeight = FontWeight.SemiBold)
        Text(
            when {
                has && bad -> "PIN не подошёл в прошлый раз — автоввод выключен. Сохраните верный PIN."
                has -> "PIN сохранён"
                else -> "PIN не указан"
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (has && !bad) C.Lime else C.Muted,
        )
        androidx.compose.material3.OutlinedTextField(
            value = pin,
            onValueChange = { v -> pin = v.filter { it.isLetterOrDigit() }.take(32) },
            label = { Text(if (has) "Новый PIN или пароль" else "PIN или пароль экрана блокировки") },
            singleLine = true,
            visualTransformation = if (show) androidx.compose.ui.text.input.VisualTransformation.None
                else androidx.compose.ui.text.input.PasswordVisualTransformation(),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = if (pin.all { it.isDigit() }) androidx.compose.ui.text.input.KeyboardType.NumberPassword
                    else androidx.compose.ui.text.input.KeyboardType.Password,
            ),
            trailingIcon = {
                androidx.compose.material3.TextButton(onClick = { show = !show }) { Text(if (show) "Скрыть" else "Показать") }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { ScreenUnlock.save(ctx, pin); pin = ""; has = true; bad = false },
                enabled = pin.length >= 4,
                colors = ButtonDefaults.buttonColors(containerColor = C.Lime, contentColor = C.Bg),
            ) { Text("Сохранить", fontWeight = FontWeight.Bold) }
            if (has) OutlinedButton(onClick = { ScreenUnlock.clear(ctx); has = false; bad = false }) { Text("Удалить") }
        }
        Text(
            "Перед публикацией Clipflow включит экран, введёт этот PIN на экране блокировки, выложит ролик и снова " +
                "заблокирует телефон. PIN хранится только на этом телефоне, зашифрованный ключом Android, и не попадает " +
                "в резервные копии. Если PIN не подойдёт, Clipflow не будет пробовать снова, чтобы телефон не заблокировался " +
                "от неверных попыток. Графический ключ не поддерживается, только PIN или пароль.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun UpdatesCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(C.Surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Обновления", fontWeight = FontWeight.SemiBold)
                Text("Версия ${Updater.currentVersion(ctx)}", style = MaterialTheme.typography.bodySmall)
            }
            OutlinedButton(
                onClick = { UpdateState.check(ctx, scope, quiet = false) },
                enabled = !UpdateState.checking,
            ) { Text(if (UpdateState.checking) "Проверяю…" else "Проверить") }
        }
        UpdateState.message?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = if (it.startsWith("У вас")) C.Lime else C.Muted)
        }
        Text(
            "Новые версии приходят из GitHub Releases. Приложение проверяет их при запуске.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/** App-wide proxy: all TikTok traffic of this app goes through it. */
@Composable
fun ProxyCard(state: AppState) {
    val store = ClipflowApp.instance.store
    val http = ClipflowApp.instance.http
    val scope = rememberCoroutineScope()
    val p = state.proxy
    var host by remember { mutableStateOf(p.host) }
    var port by remember { mutableStateOf(p.port.toString()) }
    var user by remember { mutableStateOf(p.username) }
    var pass by remember { mutableStateOf(p.password) }
    var type by remember { mutableStateOf(p.type) }
    var result by remember { mutableStateOf<String?>(null) }

    fun draft(enabled: Boolean = p.enabled) =
        ProxySettings(enabled, type, host.trim(), port.toIntOrNull() ?: 0, user.trim(), pass)

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(C.Surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Прокси для приложения", fontWeight = FontWeight.SemiBold)
                Text("Весь трафик Clipflow к TikTok идёт через него", style = MaterialTheme.typography.bodySmall)
            }
            Switch(
                checked = p.enabled,
                onCheckedChange = { on -> store.update { it.copy(proxy = draft(on)) } },
                colors = SwitchDefaults.colors(checkedTrackColor = C.Lime, checkedThumbColor = C.Bg),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ProxyType.entries.forEach { t ->
                FilterChip(
                    selected = type == t, onClick = { type = t }, label = { Text(if (t == ProxyType.SOCKS) "SOCKS5" else "HTTP") },
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = C.Lime, selectedLabelColor = C.Bg),
                )
            }
        }
        Row {
            Field(host, { host = it }, "Адрес", Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Field(port, { port = it.filter(Char::isDigit) }, "Порт", Modifier.width(96.dp), number = true)
        }
        Row {
            Field(user, { user = it }, "Логин", Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Field(pass, { pass = it }, "Пароль", Modifier.weight(1f), secret = true)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                result = "Проверяю…"
                val d = draft(true)
                scope.launch {
                    result = runCatching { withContext(Dispatchers.IO) { http.test(d) } }
                        .fold({ "Работает · ${it} мс" }, { "Не работает: ${it.message}" })
                }
            }) { Text("Проверить") }
            Button(
                onClick = { store.update { it.copy(proxy = draft()) }; result = "Сохранено" },
                colors = ButtonDefaults.buttonColors(containerColor = C.Lime, contentColor = C.Bg),
            ) { Text("Сохранить") }
        }
        result?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = if (it.startsWith("Не")) C.Red else C.Lime) }
        Text(
            "Нужен VPN? Включите его в системе Android — Clipflow будет работать через него автоматически.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
