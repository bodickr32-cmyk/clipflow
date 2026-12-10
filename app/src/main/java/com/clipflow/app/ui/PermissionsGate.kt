package com.clipflow.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.clipflow.app.share.AutoPostService

/** One thing Clipflow needs from the system, with how to check it and where to grant it. */
private class Need(
    val key: String,
    val title: String,
    val why: String,
    /** null: Android can't tell us (Xiaomi settings); done once the user opened it. */
    val granted: ((Context) -> Boolean)?,
    val open: (Context) -> Unit,
)

object Permissions {
    /** Settings → "Проверить разрешения" sets it to show the list again. */
    val showAgain = mutableStateOf(false)
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("perms", Context.MODE_PRIVATE)
    internal fun opened(ctx: Context, key: String) = prefs(ctx).getBoolean(key, false)
    internal fun markOpened(ctx: Context, key: String) = prefs(ctx).edit().putBoolean(key, true).apply()
}

private val isXiaomi = Build.MANUFACTURER.lowercase().let { it.contains("xiaomi") || it.contains("redmi") || it.contains("poco") }

private fun appDetails(ctx: Context) =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))

private fun launch(ctx: Context, vararg intents: Intent) {
    for (i in intents) if (runCatching { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
}

@SuppressLint("BatteryLife")
private fun needs(requestNotifications: () -> Unit): List<Need> = buildList {
    if (Build.VERSION.SDK_INT >= 33) add(
        Need(
            "notif", "Уведомления", "Чтобы сообщать о публикациях, ошибках и работе автопилота.",
            { ContextCompat.checkSelfPermission(it, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED },
        ) { ctx ->
            if (!Permissions.opened(ctx, "notif")) { Permissions.markOpened(ctx, "notif"); requestNotifications() }
            else launch(ctx, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName), appDetails(ctx))
        },
    )
    add(
        Need(
            "a11y", "Автопубликация (Спец. возможности)",
            "Чтобы Clipflow сам открывал TikTok, переключал аккаунты и нажимал «Опубликовать». Найдите «Clipflow» в списке " +
                "(на Samsung: Установленные приложения) и включите. Если переключатель серый: Настройки → Приложения → Clipflow → ⋮ → " +
                "«Разрешить ограниченные настройки», затем снова сюда.",
            { AutoPostService.isEnabled(it) },
        ) { launch(it, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
    )
    add(
        Need(
            "battery", "Работа в фоне без ограничений",
            "Чтобы Android не усыплял Clipflow и посты по расписанию выходили вовремя.",
            { it.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(it.packageName) },
        ) { ctx ->
            launch(
                ctx,
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")),
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            )
        },
    )
    if (Build.VERSION.SDK_INT >= 34) add(
        Need(
            "fullscreen", "Включение экрана",
            "Чтобы Clipflow мог включить экран заблокированного телефона, когда пора публиковать.",
            { it.getSystemService(android.app.NotificationManager::class.java).canUseFullScreenIntent() },
        ) { launch(it, Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${it.packageName}")), appDetails(it)) },
    )
    if (Build.VERSION.SDK_INT in 31..32) add(
        Need(
            "alarm", "Точное время",
            "Чтобы посты выходили ровно по расписанию, даже когда телефон спит.",
            { it.getSystemService(android.app.AlarmManager::class.java).canScheduleExactAlarms() },
        ) { launch(it, Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${it.packageName}")), appDetails(it)) },
    )
    add(
        Need(
            "install", "Установка обновлений",
            "Чтобы обновлять Clipflow прямо из приложения.",
            { it.packageManager.canRequestPackageInstalls() },
        ) { launch(it, Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${it.packageName}"))) },
    )
    if (isXiaomi) {
        add(
            Need(
                "xiaomi_perms", "Xiaomi: экран блокировки и фон",
                "Включите «Показ на экране блокировки», «Отображать всплывающие окна, когда запущено в фоновом режиме» " +
                    "и «Запуск в фоне». Без них экран не включится для публикации.",
                null,
            ) { ctx ->
                launch(
                    ctx,
                    Intent("miui.intent.action.APP_PERM_EDITOR").putExtra("extra_pkgname", ctx.packageName),
                    Intent("miui.intent.action.APP_PERM_EDITOR").setClassName(
                        "com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity",
                    ).putExtra("extra_pkgname", ctx.packageName),
                    appDetails(ctx),
                )
            },
        )
        add(
            Need(
                "xiaomi_autostart", "Xiaomi: автозапуск",
                "Включите автозапуск для Clipflow, иначе MIUI не даст запускать посты по расписанию.",
                null,
            ) { ctx ->
                launch(
                    ctx,
                    Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")),
                    appDetails(ctx),
                )
            },
        )
    }
}

private fun Need.ok(ctx: Context) = granted?.invoke(ctx) ?: Permissions.opened(ctx, key)

/**
 * Shown over the app while something Clipflow needs is not granted: a list with a button for each.
 * Comes back on every start until everything is done; "Позже" hides it until the next start.
 */
@Composable
fun PermissionsGate() {
    val ctx = LocalContext.current
    var later by rememberSaveable { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val all = remember { needs { if (Build.VERSION.SDK_INT >= 33) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) } }

    // Re-check each time the user comes back from system settings.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }

    val again = Permissions.showAgain.value
    // Asked again from Settings: also list the Xiaomi screens, which Android can't check.
    val missing = remember(tick, again) { all.filter { !it.ok(ctx) || (again && it.granted == null) } }
    // The one Android can ask in a popup: ask right away on first start.
    LaunchedEffect(Unit) { all.firstOrNull { it.key == "notif" }?.takeIf { !it.ok(ctx) }?.open?.invoke(ctx); tick++ }

    if (missing.isEmpty() && again) {
        Permissions.showAgain.value = false
        android.widget.Toast.makeText(ctx, "Все разрешения уже выданы", android.widget.Toast.LENGTH_SHORT).show()
    }
    if (missing.isEmpty() || (later && !again)) return

    AlertDialog(
        onDismissRequest = { later = true; Permissions.showAgain.value = false },
        title = { Text("Нужны разрешения") },
        text = {
            Column(
                Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text("Чтобы Clipflow публиковал сам и по расписанию, разрешите:", style = MaterialTheme.typography.bodySmall)
                missing.forEach { n ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(n.title, fontWeight = FontWeight.SemiBold)
                            Text(n.why, style = MaterialTheme.typography.bodySmall, color = C.Muted)
                        }
                        Button(
                            onClick = {
                                if (n.granted == null) Permissions.markOpened(ctx, n.key)
                                n.open(ctx)
                                tick++
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = C.Lime, contentColor = C.Bg),
                        ) { Text(if (n.granted == null) "Открыть" else "Разрешить") }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = { later = true; Permissions.showAgain.value = false }) { Text("Позже") }
        },
    )
}
