package com.clipflow.app.ui

import kotlinx.coroutines.launch
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.clipflow.app.ClipflowApp
import com.clipflow.app.data.AppState
import com.clipflow.app.data.BannerPos
import com.clipflow.app.data.ClipLayout
import com.clipflow.app.data.ClipQuality
import com.clipflow.app.data.MakerSettings
import com.clipflow.app.data.Source
import com.clipflow.app.maker.Maker
import com.clipflow.app.share.PostActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Clip maker tab: sources → "Make N" → grid of finished clips → posting queue. */
@Composable
fun MakerScreen(state: AppState, onQueue: (List<String>) -> Unit) {
    val ctx = LocalContext.current
    val outputs = remember(Maker.outputsVersion) { Maker.outputs(ctx) }

    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 20.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(span = { GridItemSpan(3) }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Нарезка", style = MaterialTheme.typography.headlineMedium)
                SearchCard(state)
                AutopilotCard(state)
                SourcesCard(state)
                SettingsCard(state.maker)
                MakeCard(state)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Готово", style = MaterialTheme.typography.titleMedium)
                    Text("  ${outputs.size}", color = C.Muted)
                    Spacer(Modifier.weight(1f))
                    if (outputs.isNotEmpty()) {
                        TextButton(onClick = { onQueue(outputs.map { Maker.uriFor(ctx, it).toString() }) }) {
                            Text("Все в очередь", color = C.Lime)
                        }
                    }
                }
                if (outputs.isEmpty()) {
                    Text("Здесь появятся клипы 9:16 — нажмите «Сделать».", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        items(outputs, key = { it.path + it.lastModified() }) { f -> OutputTile(f, onQueue) }
    }
}

/** YouTube search → pick videos (or autopilot: take the top ones and cut right away). */
@Composable
private fun SearchCard(state: AppState) {
    val ctx = LocalContext.current
    val store = ClipflowApp.instance.store
    val m = state.maker
    fun set(change: (MakerSettings) -> MakerSettings) = store.update { it.copy(maker = change(it.maker)) }
    var query by rememberSaveable { mutableStateOf(m.searchQuery) }
    var picked by remember { mutableStateOf(setOf<String>()) }
    val found = Maker.found

    Card {
        Text("Поиск на YouTube", fontWeight = FontWeight.SemiBold)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Field(query, { query = it }, "Что искать, напр. fortnite gameplay", Modifier.weight(1f))
            IconButton(
                onClick = { set { it.copy(searchQuery = query.trim()) }; picked = emptySet(); Maker.search(ctx) },
                enabled = query.isNotBlank() && !Maker.busy && !Maker.searching,
            ) {
                if (Maker.searching) CircularProgressIndicator(Modifier.size(20.dp), color = C.Lime, strokeWidth = 2.dp)
                else Icon(Icons.Rounded.Search, contentDescription = "Найти", tint = C.Lime)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Только Creative Commons", style = MaterialTheme.typography.bodyMedium)
                Text("авторы разрешили переиспользовать — меньше риск страйков", style = MaterialTheme.typography.bodySmall)
            }
            Switch(
                checked = m.ccOnly, onCheckedChange = { v -> set { it.copy(ccOnly = v) } },
                colors = SwitchDefaults.colors(checkedTrackColor = C.Lime, checkedThumbColor = C.Bg),
            )
        }
        Text("Видео не короче", style = MaterialTheme.typography.bodySmall)
        Chips(listOf(0, 5, 10, 20, 40), m.minMinutes, { if (it == 0) "любые" else "$it мин" }) { v -> set { it.copy(minMinutes = v) } }

        found.take(15).forEach { f ->
            val on = f.id in picked
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .background(if (on) C.LimeSoft else C.Bg)
                    .clickable { picked = if (on) picked - f.id else picked + f.id }
                    .padding(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NetThumb(f.thumb, Modifier.width(96.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(f.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        listOfNotNull(
                            f.channel.ifBlank { null },
                            if (f.durationSec > 0) duration(f.durationSec * 1000) else null,
                            if (f.views > 0) views(f.views) else null,
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, maxLines = 1,
                    )
                }
            }
        }
        if (Maker.busy) {
            // Busy with another job (download / cutting): say so here, not only in the card further down.
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(C.Bg).padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(Maker.stage.ifBlank { "Работаю…" }, style = MaterialTheme.typography.bodySmall)
                LinearProgressIndicator(progress = { Maker.progress }, modifier = Modifier.fillMaxWidth(), color = C.Lime, trackColor = C.Surface2)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Кнопки ниже заработают, когда это закончится.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = { Maker.cancel() }) { Text("Остановить", color = C.Red) }
                }
            }
        }
        Maker.error?.let { Text(it, color = C.Red, style = MaterialTheme.typography.bodySmall) }
        if (found.isNotEmpty()) {
            OutlinedButton(
                onClick = { Maker.downloadFound(ctx, found.filter { it.id in picked }); picked = emptySet() },
                enabled = picked.isNotEmpty() && !Maker.busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (picked.isEmpty()) "Отметьте видео, чтобы скачать" else "Скачать в исходники (${picked.size})") }
        }

        Text("Автопилот: найти, скачать самые просматриваемые и нарезать", style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Брать видео:", style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.width(8.dp))
            Chips(listOf(1, 2, 3, 5), m.autoTake, { "$it" }) { v -> set { it.copy(autoTake = v) } }
        }
        Button(
            onClick = {
                set { it.copy(searchQuery = query.trim()) }
                Maker.autopilot(ctx, m.count)
            },
            enabled = query.isNotBlank() && !Maker.busy && !Maker.searching,
            modifier = Modifier.fillMaxWidth().height(48.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = C.Violet, contentColor = C.Bg, disabledContainerColor = C.Surface2),
        ) { Text("Найти и нарезать ${m.count}", fontWeight = FontWeight.Bold) }
    }
}

/** Scheduled autopilot: search → cut → queue across accounts, by itself every few hours. */
@Composable
private fun AutopilotCard(state: AppState) {
    val ctx = LocalContext.current
    val store = ClipflowApp.instance.store
    val m = state.maker
    fun set(change: (MakerSettings) -> MakerSettings) {
        store.update { it.copy(maker = change(it.maker)) }
        com.clipflow.app.work.AutopilotWorker.apply(ctx)
    }
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Автопилот по расписанию", fontWeight = FontWeight.SemiBold)
                Text(
                    if (m.searchQuery.isBlank()) "Сначала задайте запрос в поиске выше"
                    else "Запрос: «${m.searchQuery}»",
                    style = MaterialTheme.typography.bodySmall, color = C.Muted,
                )
            }
            Switch(
                checked = m.autoEnabled,
                onCheckedChange = { on -> set { it.copy(autoEnabled = on) } },
                enabled = m.searchQuery.isNotBlank() || m.autoEnabled,
                colors = SwitchDefaults.colors(checkedTrackColor = C.Lime, checkedThumbColor = C.Bg),
            )
        }
        if (!m.autoEnabled) return@Card
        Text("Как часто", style = MaterialTheme.typography.bodySmall)
        Chips(listOf(6, 12, 24, 48), m.autoEveryHours, { if (it < 24) "каждые $it ч" else if (it == 24) "раз в день" else "раз в 2 дня" }) { v ->
            set { it.copy(autoEveryHours = v) }
        }
        Text("Клипов за раз", style = MaterialTheme.typography.bodySmall)
        Chips(listOf(1, 2, 3, 5, 8), m.autoClips, { "$it" }) { v -> set { it.copy(autoClips = v) } }
        Text("Между публикациями", style = MaterialTheme.typography.bodySmall)
        Chips(listOf(30, 60, 120, 240), m.autoGapMin, { if (it < 60) "$it мин" else "${it / 60} ч" }) { v -> set { it.copy(autoGapMin = v) } }
        if (state.accounts.isNotEmpty()) {
            Text("Аккаунты (каждому свой клип по очереди)", style = MaterialTheme.typography.bodySmall)
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                state.accounts.forEach { a ->
                    val on = m.autoAccounts.isEmpty() || a.openId in m.autoAccounts
                    FilterChip(
                        selected = on,
                        onClick = {
                            set { st ->
                                val cur = if (st.autoAccounts.isEmpty()) state.accounts.map { it.openId } else st.autoAccounts
                                val next = if (on) cur - a.openId else cur + a.openId
                                // all selected = stored as "all", so new accounts join automatically
                                st.copy(autoAccounts = if (next.toSet() == state.accounts.map { it.openId }.toSet()) emptyList() else next)
                            }
                        },
                        label = { Text("@" + a.displayName) },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = C.Lime, selectedLabelColor = C.Bg),
                    )
                }
            }
        }
        Text(
            "Первый запуск — в ближайшие минуты, дальше по расписанию (при интернете и заряде). " +
                "Нарезка идёт с текущими настройками и баннером, описание — последнее использованное. " +
                "Публикует автопостер, если телефон разблокирован; иначе придёт уведомление.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/** Small network image (YouTube thumbnails), through the app's HTTP client and proxy. */
@Composable
private fun NetThumb(url: String, modifier: Modifier) {
    val bmp by produceState<Bitmap?>(null, url) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                ClipflowApp.instance.http.client.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { r ->
                    if (r.isSuccessful) android.graphics.BitmapFactory.decodeStream(r.body.byteStream()) else null
                }
            }.getOrNull()
        }
    }
    Box(modifier.background(C.Surface2), contentAlignment = Alignment.Center) {
        bmp?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
    }
}

private fun views(n: Long) = when {
    n >= 1_000_000 -> "%.1f млн просм.".format(n / 1_000_000.0)
    n >= 1_000 -> "${n / 1000} тыс. просм."
    else -> "$n просм."
}

@Composable
private fun SourcesCard(state: AppState) {
    val ctx = LocalContext.current
    var url by rememberSaveable { mutableStateOf("") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { uris ->
        uris.forEach { Maker.addFile(ctx, it) }
    }
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Исходники", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            val total = state.sources.sumOf { it.durationMs }
            Text("${state.sources.size} · ${duration(total)}", color = C.Muted, style = MaterialTheme.typography.bodySmall)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Field(url, { url = it }, "Ссылка на YouTube", Modifier.weight(1f))
            IconButton(
                onClick = { Maker.addYoutube(ctx, url); url = "" },
                enabled = url.isNotBlank() && !Maker.busy,
            ) { Icon(Icons.Rounded.Download, contentDescription = "Скачать", tint = C.Lime) }
        }
        state.sources.forEach { SourceRow(it) }
        Row {
            TextButton(onClick = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) }, enabled = !Maker.busy) { Text("+ файлы", color = C.Text) }
            Spacer(Modifier.weight(1f))
            if (state.sources.isNotEmpty()) {
                TextButton(onClick = { Maker.clearSources(ctx) }, enabled = !Maker.busy) { Text("очистить", color = C.Muted) }
            }
        }
    }
}

@Composable
private fun SourceRow(s: Source) {
    val ctx = LocalContext.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${duration(s.durationMs)} · ${s.width}×${s.height}" + if (s.used.isNotEmpty()) " · нарезано ${s.used.size}" else "",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        IconButton(onClick = { Maker.removeSource(ctx, s) }, enabled = !Maker.busy) {
            Icon(Icons.Rounded.Close, contentDescription = "Убрать", tint = C.Muted)
        }
    }
}

@Composable
private fun SettingsCard(m: MakerSettings) {
    val store = ClipflowApp.instance.store
    fun set(change: (MakerSettings) -> MakerSettings) = store.update { it.copy(maker = change(it.maker)) }
    val banner = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                ClipflowApp.instance.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            set { it.copy(bannerUri = uri.toString()) }
        }
    }
    Card {
        Text("Длина клипа", style = MaterialTheme.typography.bodySmall)
        Chips(listOf(15, 20, 30, 45, 60), m.lengthSec, { "$it с" }) { v -> set { it.copy(lengthSec = v) } }
        Text("Кадр", style = MaterialTheme.typography.bodySmall)
        Chips(ClipLayout.entries, m.layout, { if (it == ClipLayout.BLUR) "Весь кадр + размытый фон" else "Кроп по центру" }) { v ->
            set { it.copy(layout = v) }
        }
        Text("FPS", style = MaterialTheme.typography.bodySmall)
        Chips(listOf(30, 60), m.fps, { if (it == 60) "60 (если есть в исходнике)" else "30" }) { v -> set { it.copy(fps = v) } }
        Text("Качество", style = MaterialTheme.typography.bodySmall)
        Chips(ClipQuality.entries, m.quality, { "${it.label} · ${it.bitrate / 1_000_000} Мбит/с" }) { v -> set { it.copy(quality = v) } }
        VideoBannerRow(m) { change -> set(change) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Картинка поверх всего клипа (PNG)", style = MaterialTheme.typography.bodySmall)
                Text(if (m.bannerUri.isBlank()) "нет" else "картинка выбрана", color = if (m.bannerUri.isBlank()) C.Muted else C.Lime)
            }
            OutlinedButton(onClick = { banner.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Text(if (m.bannerUri.isBlank()) "Выбрать" else "Заменить") }
            if (m.bannerUri.isNotBlank()) {
                IconButton(onClick = { set { it.copy(bannerUri = "") } }) { Icon(Icons.Rounded.Close, contentDescription = "Убрать баннер", tint = C.Muted) }
            }
        }
        if (m.bannerUri.isNotBlank()) {
            Chips(BannerPos.entries, m.bannerPos, { if (it == BannerPos.TOP) "Сверху" else "Снизу" }) { v -> set { it.copy(bannerPos = v) } }
            Text("PNG с прозрачным фоном смотрится лучше всего.", style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** Video banner insert: pick a video, where in the clip it goes, how wide. */
@Composable
private fun VideoBannerRow(m: MakerSettings, set: ((MakerSettings) -> MakerSettings) -> Unit) {
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                ClipflowApp.instance.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            set { it.copy(bannerVideoUri = uri.toString()) }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Видео-баннер (вставка)", style = MaterialTheme.typography.bodySmall)
            Text(
                if (m.bannerVideoUri.isBlank()) "нет" else "видео выбрано",
                color = if (m.bannerVideoUri.isBlank()) C.Muted else C.Lime,
            )
        }
        OutlinedButton(onClick = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) }) {
            Text(if (m.bannerVideoUri.isBlank()) "Выбрать" else "Заменить")
        }
        if (m.bannerVideoUri.isNotBlank()) {
            IconButton(onClick = { set { it.copy(bannerVideoUri = "") } }) {
                Icon(Icons.Rounded.Close, contentDescription = "Убрать видео-баннер", tint = C.Muted)
            }
        }
    }
    if (m.bannerVideoUri.isNotBlank()) {
        BannerPreview(m)
        Text("Когда вставлять", style = MaterialTheme.typography.bodySmall)
        Chips(listOf(0.25f, 0.5f, 0.75f), m.bannerAt, {
            when (it) { 0.25f -> "в начале"; 0.5f -> "в середине"; else -> "ближе к концу" }
        }) { v -> set { it.copy(bannerAt = v) } }
        Text("Ширина", style = MaterialTheme.typography.bodySmall)
        Chips(listOf(0.7f, 0.9f, 1f), m.bannerVideoWidth, { "${(it * 100).toInt()}%" }) { v -> set { it.copy(bannerVideoWidth = v) } }
        Text(
            "Клип замрёт и размоется, по центру пойдёт баннер со своим звуком (до 10 с). " +
                "Однотонный фон (зелёнка, чёрный, белый) и пустые края уберутся сами.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/** "Превью": one still of the banner insert, made with the same filters as the real thing. */
@Composable
private fun BannerPreview(m: MakerSettings) {
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var making by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf<Bitmap?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    OutlinedButton(
        onClick = {
            making = true; err = null
            scope.launch {
                try {
                    val src = ClipflowApp.instance.store.current.sources.firstOrNull()?.uri
                    val f = com.clipflow.app.maker.BannerInsert.preview(ctx, m, src)
                    shown = withContext(Dispatchers.IO) { android.graphics.BitmapFactory.decodeFile(f.path) }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    err = "Превью не получилось: ${e.message}"
                } finally {
                    making = false
                }
            }
        },
        enabled = !making && !Maker.busy,
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (making) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = C.Lime)
            Spacer(Modifier.width(8.dp))
            Text("Готовлю превью…")
        } else Text("Превью баннера")
    }
    err?.let { Text(it, color = C.Red, style = MaterialTheme.typography.bodySmall) }
    shown?.let { bmp ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { shown = null },
            confirmButton = { TextButton(onClick = { shown = null }) { Text("Закрыть") } },
            text = {
                Image(
                    bmp.asImageBitmap(), contentDescription = "Превью баннера",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().aspectRatio(9f / 16f).clip(RoundedCornerShape(12.dp)),
                )
            },
        )
    }
}

@Composable
private fun MakeCard(state: AppState) {
    val ctx = LocalContext.current
    var count by remember { mutableIntStateOf(state.maker.count) }
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.clip(RoundedCornerShape(14.dp)).background(C.Bg),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { if (count > 1) count-- }, enabled = !Maker.busy) { Text("–", color = C.Text) }
                Text("$count", fontWeight = FontWeight.Bold)
                TextButton(onClick = { if (count < 30) count++ }, enabled = !Maker.busy) { Text("+", color = C.Text) }
            }
            Spacer(Modifier.width(10.dp))
            if (Maker.busy) {
                OutlinedButton(onClick = { Maker.cancel() }, modifier = Modifier.weight(1f).height(52.dp)) { Text("Остановить") }
            } else {
                Button(
                    onClick = {
                        ClipflowApp.instance.store.update { it.copy(maker = it.maker.copy(count = count)) }
                        Maker.generate(ctx, count)
                    },
                    enabled = state.sources.isNotEmpty(),
                    modifier = Modifier.weight(1f).height(52.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = C.Lime, contentColor = C.Bg, disabledContainerColor = C.Surface2),
                ) { Text("Сделать $count", fontWeight = FontWeight.Bold) }
            }
        }
        if (Maker.busy || Maker.stage.isNotBlank()) {
            Text(Maker.stage, style = MaterialTheme.typography.bodySmall)
        }
        if (Maker.busy) {
            LinearProgressIndicator(progress = { Maker.progress }, modifier = Modifier.fillMaxWidth(), color = C.Lime, trackColor = C.Surface2)
            Text("Не закрывайте приложение, пока идёт нарезка.", style = MaterialTheme.typography.bodySmall)
        }
        Maker.error?.let { Text(it, color = C.Red, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun OutputTile(f: File, onQueue: (List<String>) -> Unit) {
    val ctx = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    val thumb by produceState<Bitmap?>(null, f) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                MediaMetadataRetriever().run {
                    try { setDataSource(f.path); getScaledFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 270, 480) }
                    finally { release() }
                }
            }.getOrNull()
        }
    }
    Column {
        Box(
            Modifier.fillMaxWidth().aspectRatio(9f / 16f).clip(RoundedCornerShape(12.dp)).background(C.Surface)
                .clickable { menu = true },
            contentAlignment = Alignment.Center,
        ) {
            thumb?.let { Image(it.asImageBitmap(), contentDescription = f.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                ?: Icon(Icons.Rounded.Movie, contentDescription = null, tint = C.Violet)
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("В очередь") }, onClick = {
                    menu = false; onQueue(listOf(Maker.uriFor(ctx, f).toString()))
                })
                DropdownMenuItem(text = { Text("Открыть в TikTok") }, onClick = {
                    menu = false; PostActivity.openInTikTok(ctx, Maker.uriFor(ctx, f), "")
                })
                DropdownMenuItem(text = { Text("Удалить", color = C.Red) }, onClick = { menu = false; Maker.deleteOutput(f) })
            }
        }
        Text(f.nameWithoutExtension, style = MaterialTheme.typography.bodySmall, maxLines = 1, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(C.Surface).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

@Composable
private fun <T> Chips(values: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit) {
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        values.forEach { v ->
            FilterChip(
                selected = v == selected, onClick = { onPick(v) }, label = { Text(label(v)) },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = C.Lime, selectedLabelColor = C.Bg),
            )
        }
    }
}

private fun duration(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
