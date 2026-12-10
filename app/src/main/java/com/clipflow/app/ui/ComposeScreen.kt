package com.clipflow.app.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.clipflow.app.ClipflowApp
import com.clipflow.app.data.AppState
import com.clipflow.app.data.Clip
import com.clipflow.app.work.UploadWorker
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ComposeScreen(state: AppState, preset: List<String> = emptyList(), onClose: () -> Unit) {
    val ctx = LocalContext.current
    val store = ClipflowApp.instance.store
    var videoUri by rememberSaveable { mutableStateOf<String?>(null) }
    var fileName by rememberSaveable { mutableStateOf("") }
    /** several finished clips from the clip maker, posted one after another */
    var batch by rememberSaveable { mutableStateOf(preset) }
    var intervalMin by rememberSaveable { mutableStateOf(60) }
    // Starts with the caption used last time, so it doesn't have to be found and typed again.
    var caption by rememberSaveable { mutableStateOf(state.lastCaption) }
    var selected by rememberSaveable { mutableStateOf(state.accounts.map { it.openId }.take(1)) }
    var whenMs by rememberSaveable { mutableLongStateOf(0L) } // 0 = right away

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) {
            runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            videoUri = uri.toString()
            batch = emptyList()
            fileName = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "video.mp4"
        }
    }

    val tags = remember(caption) { Regex("#[\\p{L}\\d_]+").findAll(caption).map { it.value }.distinct().toList() }
    val canSave = (videoUri != null || batch.isNotEmpty()) && selected.isNotEmpty()

    Column(Modifier.fillMaxSize().imePadding().navigationBarsPadding().padding(horizontal = 20.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Новый ролик", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, contentDescription = "Закрыть") }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(
                Modifier.fillMaxWidth().height(220.dp).clip(RoundedCornerShape(22.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFF2B2450), Color(0xFF151821))))
                    .border(1.dp, Color(0xFF3A3F4C), RoundedCornerShape(22.dp))
                    .clickable { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(Icons.Rounded.VideoLibrary, contentDescription = null, tint = C.Violet, modifier = Modifier.size(40.dp))
                Spacer(Modifier.height(10.dp))
                Text(
                    when {
                        batch.size > 1 -> "Клипов из нарезки: ${batch.size}"
                        batch.size == 1 -> Uri.parse(batch[0]).lastPathSegment ?: "клип"
                        videoUri == null -> "Выбрать видео"
                        else -> fileName
                    },
                    color = C.Text, fontWeight = FontWeight.SemiBold,
                )
                Text(
                    if (videoUri == null && batch.isEmpty()) "MP4 · вертикальное лучше всего" else "Нажмите, чтобы выбрать другое",
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            Field(caption, { caption = it }, "Подпись и #хэштеги", Modifier.fillMaxWidth(), minLines = 3)
            if (tags.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    tags.forEach {
                        Text(it, color = C.VioletText, modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(C.VioletSoft).padding(horizontal = 10.dp, vertical = 6.dp))
                    }
                }
            }

            Text("Аккаунты", style = MaterialTheme.typography.bodySmall)
            if (state.accounts.isEmpty()) {
                Text("Нет аккаунтов — добавьте их во вкладке «Аккаунты».", color = C.Red, style = MaterialTheme.typography.bodySmall)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                state.accounts.forEach { a ->
                    val on = a.openId in selected
                    FilterChip(
                        selected = on,
                        onClick = { selected = if (on) selected - a.openId else selected + a.openId },
                        label = { Text("@${a.displayName}") },
                        shape = RoundedCornerShape(12.dp),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = C.LimeSoft, selectedLabelColor = Color(0xFFE2FF7A),
                            containerColor = C.Bg, labelColor = C.Muted,
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true, selected = on, borderColor = C.Line, selectedBorderColor = C.Lime,
                        ),
                    )
                }
            }

            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(C.Surface)
                    .clickable { pickDateTime(ctx, whenMs) { whenMs = it } }.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Когда", modifier = Modifier.weight(1f))
                Text(
                    if (whenMs == 0L) "Сразу" else SimpleDateFormat("d MMM, HH:mm", Locale("ru")).format(Date(whenMs)),
                    color = C.Lime, fontWeight = FontWeight.SemiBold,
                )
            }
            if (batch.size > 1) {
                Text("Между клипами", style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0, 30, 60, 120, 240).forEach { m ->
                        FilterChip(
                            selected = intervalMin == m, onClick = { intervalMin = m },
                            label = { Text(if (m == 0) "сразу все" else if (m < 60) "$m мин" else "${m / 60} ч") },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = C.Lime, selectedLabelColor = C.Bg),
                        )
                    }
                }
            }
            Text(
                "В назначенное время придёт уведомление: нажмите его — ролик откроется в приложении TikTok, " +
                    "подпись будет в буфере обмена. Вставьте её и нажмите «Опубликовать». " +
                    "Для аккаунтов, подключённых через API, ролик сам загрузится в черновики.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Button(
            onClick = {
                val at = if (whenMs == 0L) System.currentTimeMillis() else whenMs
                val videos = if (batch.isNotEmpty()) batch.map { it to (Uri.parse(it).lastPathSegment ?: "clip.mp4") }
                else listOf(videoUri!! to fileName)
                val clips = videos.flatMapIndexed { k, (uri, name) ->
                    selected.map { openId ->
                        Clip(UUID.randomUUID().toString(), uri, name, caption.trim(), openId, at + k * intervalMin * 60_000L)
                    }
                }
                store.addClips(clips)
                store.update { it.copy(lastCaption = caption.trim()) }
                clips.forEach { UploadWorker.schedule(ctx, it) }
                onClose()
            },
            enabled = canSave,
            modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp).height(54.dp),
            shape = RoundedCornerShape(18.dp),
            colors = ButtonDefaults.buttonColors(containerColor = C.Lime, contentColor = C.Bg, disabledContainerColor = C.Surface2),
        ) {
            val n = selected.size * maxOf(1, batch.size)
            Text(if (n > 1) "Добавить в очередь ($n)" else "Добавить в очередь", fontWeight = FontWeight.Bold)
        }
    }
}

private fun pickDateTime(ctx: android.content.Context, current: Long, onPicked: (Long) -> Unit) {
    val cal = Calendar.getInstance().apply { if (current > 0) timeInMillis = current else add(Calendar.MINUTE, 30) }
    DatePickerDialog(ctx, { _, y, m, d ->
        TimePickerDialog(ctx, { _, h, min ->
            cal.set(y, m, d, h, min, 0)
            onPicked(cal.timeInMillis)
        }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true).show()
    }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
}
