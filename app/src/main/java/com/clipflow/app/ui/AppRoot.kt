package com.clipflow.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.clipflow.app.ClipflowApp
import com.clipflow.app.update.UpdateDialog
import com.clipflow.app.update.UpdateState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext

enum class Tab { Queue, Maker, Accounts, Settings }

@Composable
fun AppRoot(onAddAccount: () -> Unit, loggingIn: Boolean) {
    val store = ClipflowApp.instance.store
    val state by store.state.collectAsState()
    var tab by rememberSaveable { mutableStateOf(Tab.Queue) }
    var composing by rememberSaveable { mutableStateOf(false) }
    var preset by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { UpdateState.check(ctx, scope, quiet = true) }
    UpdateDialog()
    PermissionsGate()

    Box(Modifier.fillMaxSize().background(C.Bg).statusBarsPadding()) {
        if (composing) {
            ComposeScreen(state = state, preset = preset, onClose = { composing = false; preset = emptyList() })
        } else {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) {
                    when (tab) {
                        Tab.Queue -> QueueScreen(state, onOpenAccounts = { tab = Tab.Accounts })
                        Tab.Maker -> MakerScreen(state, onQueue = { preset = it; composing = true })
                        Tab.Accounts -> AccountsScreen(state, onAddAccount, loggingIn)
                        Tab.Settings -> SettingsScreen(state)
                    }
                }
                HorizontalDivider(color = C.Surface2)
                Row(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceAround,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NavItem("Очередь", Icons.Rounded.ViewAgenda, tab == Tab.Queue) { tab = Tab.Queue }
                    NavItem("Нарезка", Icons.Rounded.ContentCut, tab == Tab.Maker) { tab = Tab.Maker }
                    Box(
                        Modifier.size(56.dp).clip(CircleShape).background(C.Lime)
                            .semantics { contentDescription = "Добавить ролик" },
                        contentAlignment = Alignment.Center,
                    ) {
                        TextButton(onClick = { composing = true }, modifier = Modifier.size(56.dp)) {
                            Icon(Icons.Rounded.Add, contentDescription = null, tint = C.Bg, modifier = Modifier.size(28.dp))
                        }
                    }
                    NavItem("Аккаунты", Icons.Rounded.People, tab == Tab.Accounts) { tab = Tab.Accounts }
                    NavItem("Настройки", Icons.Rounded.Settings, tab == Tab.Settings) { tab = Tab.Settings }
                }
            }
        }
    }
}

@Composable
private fun NavItem(label: String, icon: ImageVector, selected: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.height(56.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = null, tint = if (selected) C.Lime else C.Faint)
            Text(label, fontSize = 12.sp, color = if (selected) C.Lime else C.Faint)
        }
    }
}
