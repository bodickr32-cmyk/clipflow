package com.clipflow.app

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.lifecycleScope
import com.clipflow.app.auth.TikTokLogin
import com.clipflow.app.ui.AppRoot
import com.clipflow.app.ui.ClipflowTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private lateinit var login: TikTokLogin
    val loggingIn = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        login = TikTokLogin(this)
        if (Build.VERSION.SDK_INT >= 33) {
            registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
                .launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent { ClipflowTheme { AppRoot(onAddAccount = ::startLogin, loggingIn = loggingIn.value) } }
        handleAuth(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleAuth(intent)
    }

    private fun startLogin() {
        val app = ClipflowApp.instance.store.current.tiktok
        if (!app.isConfigured) {
            toast("Сначала укажите Client key и Client secret в Настройках")
            return
        }
        runCatching { login.start(app.clientKey, app.redirectUri) }
            .onFailure { toast("Не удалось открыть вход TikTok: ${it.message}") }
    }

    private fun handleAuth(intent: Intent?) {
        val app = ClipflowApp.instance
        val result = try {
            login.handle(intent, app.store.current.tiktok.redirectUri)
        } catch (e: Exception) {
            toast(e.message ?: "Ошибка входа"); null
        } ?: return
        val (code, verifier) = result
        loggingIn.value = true
        lifecycleScope.launch {
            try {
                val account = withContext(Dispatchers.IO) { app.api.exchangeCode(code, verifier) }
                app.store.upsertAccount(account)
                toast("Добавлен ${account.displayName}")
            } catch (e: Exception) {
                toast("Вход не удался: ${e.message}")
            } finally {
                loggingIn.value = false
            }
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
