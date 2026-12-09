package com.clipflow.app.update

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.clipflow.app.ui.C
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Shared update state: filled by the start-up check or the "Проверить обновления" button. */
object UpdateState {
    var release by mutableStateOf<Release?>(null)
    var checking by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
    var progress by mutableStateOf<Float?>(null)
    var downloaded by mutableStateOf<File?>(null)
    private var checkedOnStart = false

    /** [quiet]: start-up check, says nothing when there is no update or no network. */
    fun check(ctx: Context, scope: CoroutineScope, quiet: Boolean) {
        if (checking || !Updater.isConfigured) {
            if (!quiet && !Updater.isConfigured) message = "Источник обновлений не настроен в этой сборке"
            return
        }
        if (quiet) { if (checkedOnStart) return; checkedOnStart = true }
        checking = true
        message = null
        scope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { Updater.check(ctx.applicationContext) } }
            checking = false
            result.onSuccess { r ->
                release = r
                if (r == null && !quiet) message = "У вас последняя версия"
            }.onFailure { if (!quiet) message = "Не удалось проверить: ${it.message}" }
        }
    }
}

@Composable
fun UpdateDialog() {
    val r = UpdateState.release ?: return
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var error by androidx.compose.runtime.remember { mutableStateOf<String?>(null) }
    val progress = UpdateState.progress
    val file = UpdateState.downloaded?.takeIf { it.name.contains(r.version) }

    fun install(f: File) {
        if (!Updater.canInstall(ctx)) {
            error = "Разрешите Clipflow устанавливать приложения, затем нажмите «Установить» ещё раз."
            Updater.openInstallPermission(ctx)
        } else {
            Updater.install(ctx, f)
        }
    }

    AlertDialog(
        onDismissRequest = { if (progress == null) UpdateState.release = null },
        containerColor = C.Surface,
        title = { Text("Доступна версия ${r.version}", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Сейчас установлена ${Updater.currentVersion(ctx)}" +
                        if (r.apkSize > 0) " · размер ${"%.1f".format(r.apkSize / 1_048_576f)} МБ" else "",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (r.notes.isNotBlank()) {
                    Text(
                        r.notes,
                        modifier = Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()),
                    )
                }
                if (progress != null) {
                    LinearProgressIndicator(
                        progress = { progress }, modifier = Modifier.fillMaxWidth(),
                        color = C.Lime, trackColor = C.Surface2,
                    )
                }
                error?.let { Text(it, color = C.Red, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            Button(
                enabled = progress == null,
                onClick = {
                    error = null
                    if (file != null) { install(file); return@Button }
                    UpdateState.progress = 0f
                    scope.launch {
                        runCatching {
                            withContext(Dispatchers.IO) {
                                Updater.download(ctx.applicationContext, r) { p ->
                                    scope.launch { UpdateState.progress = p }
                                }
                            }
                        }.onSuccess { f ->
                            UpdateState.downloaded = f
                            install(f)
                        }.onFailure { error = "Ошибка загрузки: ${it.message}" }
                        UpdateState.progress = null
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = C.Lime, contentColor = C.Bg),
            ) { Text(if (file != null) "Установить" else "Скачать и установить", fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            if (progress == null) TextButton(onClick = { UpdateState.release = null }) { Text("Позже", color = C.Muted) }
        },
    )
}
