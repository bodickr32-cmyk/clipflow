package com.clipflow.app.ui

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.clickable
import com.clipflow.app.ClipflowApp
import com.clipflow.app.data.AppState
import com.clipflow.app.data.Clip
import com.clipflow.app.data.ClipStatus
import com.clipflow.app.work.UploadWorker
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class Filter(val label: String) { All("Все"), Today("Сегодня"), Errors("Ошибки") }

@Composable
fun QueueScreen(state: AppState, onOpenAccounts: () -> Unit) {
    var filter by rememberSaveable { mutableStateOf(Filter.All) }
    val today = remember { SimpleDateFormat("EEEE, d MMMM", Locale("ru")).format(Date()).replaceFirstChar { it.uppercase() } }
    val clips = state.clips.sortedByDescending { it.scheduledAt }.filter {
        when (filter) {
            Filter.All -> true
            Filter.Today -> isToday(it.scheduledAt)
            Filter.Errors -> it.status == ClipStatus.FAILED
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 12.dp, start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(today, style = MaterialTheme.typography.bodySmall)
                Text("Очередь", style = MaterialTheme.typography.headlineMedium)
            }
            state.accounts.firstOrNull()?.let { a ->
                Box(Modifier.clickable(onClick = onOpenAccounts)) { Avatar(a.initials, a.openId, 44.dp, ring = true) }
            }
        }
        Row(Modifier.padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Filter.entries.forEach { f ->
                val count = if (f == Filter.All) " · ${state.clips.size}" else ""
                FilterChip(
                    selected = filter == f, onClick = { filter = f }, label = { Text(f.label + count) },
                    shape = RoundedCornerShape(18.dp),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = C.Lime, selectedLabelColor = C.Bg,
                        containerColor = C.Bg, labelColor = C.Muted,
                    ),
                )
            }
        }
        if (clips.isEmpty()) {
            EmptyQueue(noAccounts = state.accounts.isEmpty(), onOpenAccounts)
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
                items(clips, key = { it.id }) { clip ->
                    ClipRow(clip, state.accounts.firstOrNull { it.openId == clip.accountOpenId }?.displayName ?: "?")
                }
            }
        }
    }
}

@Composable
private fun ClipRow(clip: Clip, accountName: String) {
    val ctx = LocalContext.current
    val store = ClipflowApp.instance.store
    var menu by remember { mutableStateOf(false) }
    val time = remember(clip.scheduledAt) { SimpleDateFormat("d MMM, HH:mm", Locale("ru")).format(Date(clip.scheduledAt)) }

    Box {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(C.Surface)
                .clickable { menu = true }.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(width = 54.dp, height = 72.dp).clip(RoundedCornerShape(12.dp)).background(C.VioletSoft),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.Movie, contentDescription = null, tint = C.Violet) }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(clip.caption.ifBlank { clip.fileName }, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("@$accountName · $time", style = MaterialTheme.typography.bodySmall, maxLines = 1)
                clip.error?.let { Text(it, color = C.Red, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
            Spacer(Modifier.width(8.dp))
            StatusBadge(clip.status)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            if (clip.status == ClipStatus.FAILED || clip.status == ClipStatus.QUEUED) {
                DropdownMenuItem(text = { Text("Загрузить сейчас") }, onClick = {
                    menu = false
                    store.updateClip(clip.id) { it.copy(status = ClipStatus.QUEUED, error = null, scheduledAt = System.currentTimeMillis()) }
                    UploadWorker.schedule(ctx, store.clip(clip.id)!!)
                })
            }
            DropdownMenuItem(text = { Text("Открыть в TikTok") }, onClick = {
                menu = false
                shareToTikTok(ctx, Uri.parse(clip.uri), clip.caption)
            })
            DropdownMenuItem(text = { Text("Удалить из очереди", color = C.Red) }, onClick = {
                menu = false
                UploadWorker.cancel(ctx, clip.id)
                store.removeClip(clip.id)
            })
        }
    }
}

@Composable
private fun EmptyQueue(noAccounts: Boolean, onOpenAccounts: () -> Unit) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Icon(Icons.Rounded.Movie, contentDescription = null, tint = C.Violet, modifier = Modifier.size(48.dp))
        Spacer(Modifier.height(12.dp))
        Text("Очередь пуста", style = MaterialTheme.typography.titleMedium)
        Text(
            if (noAccounts) "Сначала добавьте аккаунт TikTok" else "Нажмите + чтобы добавить ролик",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 4.dp).then(if (noAccounts) Modifier.clickable(onClick = onOpenAccounts) else Modifier),
        )
    }
}

private fun isToday(ms: Long): Boolean {
    val f = SimpleDateFormat("yyyyMMdd", Locale.US)
    return f.format(Date(ms)) == f.format(Date())
}

/** "Share to TikTok" fallback: hands the video to the TikTok app, the user posts it there. */
fun shareToTikTok(ctx: android.content.Context, uri: Uri, caption: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "video/*"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_TEXT, caption)
        clipData = ClipData.newRawUri("video", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val pkg = listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill").firstOrNull {
        runCatching { ctx.packageManager.getPackageInfo(it, 0) }.isSuccess
    }
    if (pkg != null) send.setPackage(pkg)
    ctx.startActivity(if (pkg != null) send else Intent.createChooser(send, "Открыть в…"))
}
