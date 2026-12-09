package com.clipflow.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.clipflow.app.ClipflowApp
import com.clipflow.app.data.Account
import com.clipflow.app.data.AccountKind
import java.util.UUID
import com.clipflow.app.data.AppState

@Composable
fun AccountsScreen(state: AppState, onAddAccount: () -> Unit, loggingIn: Boolean) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Аккаунты", style = MaterialTheme.typography.headlineMedium)
        state.accounts.forEach { AccountRow(it) }
        var adding by remember { mutableStateOf(false) }
        TextButton(
            onClick = { adding = true },
            modifier = Modifier.fillMaxWidth().height(52.dp)
                .border(1.dp, C.Line, RoundedCornerShape(16.dp)),
        ) { Text("+ Добавить аккаунт", color = C.Text) }
        Text(
            "Войдите во все аккаунты в приложении TikTok (Профиль → имя сверху → «Добавить аккаунт»). " +
                "С автопубликацией Clipflow сам определит, какой аккаунт открыт, переключится на нужный и опубликует ролик.",
            style = MaterialTheme.typography.bodySmall,
        )
        TextButton(onClick = onAddAccount, enabled = !loggingIn) {
            if (loggingIn) CircularProgressIndicator(Modifier.size(18.dp), color = C.Lime, strokeWidth = 2.dp)
            else Text("Или войти через TikTok API (нужны ключи разработчика)", color = C.Muted,
                style = MaterialTheme.typography.bodySmall)
        }
        if (adding) AddAccountDialog(onDismiss = { adding = false })
        Spacer(Modifier.height(8.dp))
        ProxyCard(state)
    }
}

@Composable
private fun AddAccountDialog(onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    val clean = name.trim().removePrefix("@").trim()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Аккаунт TikTok") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "@ник точно как в профиле TikTok. Перед публикацией Clipflow проверит, какой аккаунт открыт " +
                        "в TikTok, и сам переключится на этот. В аккаунт нужно один раз войти в приложении TikTok.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Field(name, { name = it }, "@ник", Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(enabled = clean.isNotEmpty(), onClick = {
                ClipflowApp.instance.store.upsertAccount(
                    Account(openId = "app:" + UUID.randomUUID(), displayName = clean, kind = AccountKind.APP)
                )
                onDismiss()
            }) { Text("Добавить", color = C.Lime) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
private fun AccountRow(a: Account) {
    val store = ClipflowApp.instance.store
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(C.Surface).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(a.initials, a.openId)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("@${a.displayName}", fontWeight = FontWeight.SemiBold)
            Text(
                when {
                    a.kind == AccountKind.APP -> "Через приложение TikTok · публикаций: ${a.uploads}"
                    a.needsRelogin -> "Нужно войти заново"
                    else -> "API · вход действует · загрузок: ${a.uploads}"
                },
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Box(Modifier.size(10.dp).clip(CircleShape).background(if (a.needsRelogin) C.Red else C.Lime))
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, contentDescription = "Действия с аккаунтом", tint = C.Muted) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Удалить аккаунт", color = C.Red) }, onClick = {
                    menu = false; store.removeAccount(a.openId)
                })
            }
        }
    }
}
