package com.clipflow.app.auth

import android.app.Activity
import android.content.Intent
import com.tiktok.open.sdk.auth.AuthApi
import com.tiktok.open.sdk.auth.AuthRequest
import com.tiktok.open.sdk.auth.utils.PKCEUtils

/**
 * Starts TikTok Login Kit (through the TikTok app, or a browser tab if it isn't installed)
 * and reads the auth code when TikTok sends the user back.
 */
class TikTokLogin(private val activity: Activity) {
    private val api = AuthApi(activity = activity)
    private val prefs = activity.getSharedPreferences("auth", Activity.MODE_PRIVATE)

    fun start(clientKey: String, redirectUri: String) {
        val verifier = PKCEUtils.generateCodeVerifier()
        prefs.edit().putString("verifier", verifier).apply()
        val request = AuthRequest(
            clientKey = clientKey,
            scope = "user.info.basic,video.upload",
            redirectUri = redirectUri,
            codeVerifier = verifier,
        )
        val method = if (isTikTokInstalled()) AuthApi.AuthMethod.TikTokApp else AuthApi.AuthMethod.ChromeTab
        api.authorize(request, method)
    }

    /** Returns (authCode, codeVerifier) if this intent is TikTok's reply, else null. Throws on a login error. */
    fun handle(intent: Intent?, redirectUri: String): Pair<String, String>? {
        if (intent == null) return null
        val resp = api.getAuthResponseFromIntent(intent, redirectUrl = redirectUri) ?: return null
        val verifier = prefs.getString("verifier", null) ?: return null
        if (resp.authCode.isNotEmpty()) return resp.authCode to verifier
        throw IllegalStateException(explain(resp.errorMsg ?: resp.authErrorDescription))
    }

    /** Turns TikTok's error codes into a hint about what to fix in the developer portal. */
    private fun explain(code: String?): String = when {
        code == null -> "Вход отменён"
        code.contains("invalid_client") ->
            "TikTok не принял Client key (invalid_client). Пока приложение не прошло проверку, " +
                "берите ключи из Sandbox (Client key начинается с «sb»), добавьте свой аккаунт в Target users " +
                "и проверьте package com.clipflow.app и подпись MD5."
        code.contains("redirect") ->
            "TikTok не принял Redirect URI ($code). Укажите тот же адрес в Login Kit на портале и в Настройках."
        code.contains("scope") ->
            "Нет доступа к разрешениям ($code). Добавьте Login Kit и Content Posting API и включите user.info.basic и video.upload."
        code.contains("access_denied") || code.contains("cancel") -> "Вход отменён"
        else -> "Ошибка входа TikTok: $code"
    }

    private fun isTikTokInstalled(): Boolean = listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill").any {
        runCatching { activity.packageManager.getPackageInfo(it, 0) }.isSuccess
    }
}
