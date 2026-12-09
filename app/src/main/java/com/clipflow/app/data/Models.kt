package com.clipflow.app.data

import kotlinx.serialization.Serializable

@Serializable
data class Account(
    val openId: String,
    val displayName: String,
    val avatarUrl: String = "",
    val accessToken: String,
    val refreshToken: String,
    /** epoch millis */
    val accessExpiresAt: Long,
    val refreshExpiresAt: Long,
    val uploads: Int = 0,
) {
    val needsRelogin: Boolean get() = refreshExpiresAt < System.currentTimeMillis()
    val initials: String
        get() = displayName.filter { it.isLetterOrDigit() }.take(2).uppercase().ifEmpty { "TT" }
}

@Serializable
enum class ClipStatus { QUEUED, UPLOADING, PROCESSING, IN_DRAFTS, FAILED }

@Serializable
data class Clip(
    val id: String,
    /** content:// uri of the video (persisted read permission) */
    val uri: String,
    val fileName: String,
    val caption: String,
    val accountOpenId: String,
    /** epoch millis */
    val scheduledAt: Long,
    val status: ClipStatus = ClipStatus.QUEUED,
    val publishId: String? = null,
    val error: String? = null,
    val updatedAt: Long = System.currentTimeMillis(),
)

@Serializable
enum class ProxyType { HTTP, SOCKS }

@Serializable
data class ProxySettings(
    val enabled: Boolean = false,
    val type: ProxyType = ProxyType.SOCKS,
    val host: String = "",
    val port: Int = 1080,
    val username: String = "",
    val password: String = "",
)

@Serializable
data class TikTokApp(
    val clientKey: String = "",
    val clientSecret: String = "",
    val redirectUri: String = "clipflow://auth",
) {
    val isConfigured: Boolean get() = clientKey.isNotBlank() && clientSecret.isNotBlank()
}

@Serializable
data class AppState(
    val accounts: List<Account> = emptyList(),
    val clips: List<Clip> = emptyList(),
    val proxy: ProxySettings = ProxySettings(),
    val tiktok: TikTokApp = TikTokApp(),
)
