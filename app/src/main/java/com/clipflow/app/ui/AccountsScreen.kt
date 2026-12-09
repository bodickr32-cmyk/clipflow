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
import com.clipflow.app.data.AppState

@Composable
fun AccountsScreen(state: AppState, onAddAccount: () -> Unit, loggingIn: Boolean) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Аккаунты", style = MaterialTheme.typography.headlineMedium)
        state.accounts.forEach { AccountRow(it) }
        TextButton(
            onClick = onAddAccount,
            enabled = !loggingIn,
            modifier = Modifier.fillMaxWidth().height(52.dp)
                .border(1.dp, C.Line, RoundedCornerShape(16.dp)),
        ) {
            if (loggingIn) CircularProgressIndicator(Modifier.size(20.dp), color = C.Lime, strokeWidth = 2.dp)
            else Text("+ Войти в аккаунт TikTok", color = C.Text)
        }
        if (!state.tiktok.isConfigured) {
            Text(
                "Чтобы входить в аккаунты, укажите ключи вашего TikTok-приложения в Настройках.",
                style = MaterialTheme.typography.bodySmall, color = C.Red,
            )
        }
        Spacer(Modifier.height(8.dp))
        ProxyCard(state)
    }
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
                if (a.needsRelogin) "Нужно войти заново" else "Вход действует · загрузок: ${a.uploads}",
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
