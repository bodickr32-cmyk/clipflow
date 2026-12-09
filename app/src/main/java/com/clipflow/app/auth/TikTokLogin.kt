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
        throw IllegalStateException(resp.errorMsg ?: resp.authErrorDescription ?: "Вход отменён")
    }

    private fun isTikTokInstalled(): Boolean = listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill").any {
        runCatching { activity.packageManager.getPackageInfo(it, 0) }.isSuccess
    }
}
