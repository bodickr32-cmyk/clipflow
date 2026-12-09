package com.clipflow.app.ui

import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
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

@Composable
private fun SourcesCard(state: AppState) {
    val ctx = LocalContext.current
    var url by rememberSaveable { mutableStateOf("") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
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
            TextButton(onClick = { pick.launch(arrayOf("video/*")) }, enabled = !Maker.busy) { Text("+ файлы", color = C.Text) }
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
    val banner = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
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
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Баннер", style = MaterialTheme.typography.bodySmall)
                Text(if (m.bannerUri.isBlank()) "нет" else "картинка выбрана", color = if (m.bannerUri.isBlank()) C.Muted else C.Lime)
            }
            OutlinedButton(onClick = { banner.launch(arrayOf("image/*")) }) { Text(if (m.bannerUri.isBlank()) "Выбрать" else "Заменить") }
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
