package com.clipflow.app.data

import kotlinx.serialization.Serializable

/**
 * APP: no login and no developer keys: at the scheduled time Clipflow hands the video to the TikTok app
 * on this phone, and you post it from the account that is active there.
 * API: official Login Kit + Content Posting API (needs an app on developers.tiktok.com).
 */
@Serializable
enum class AccountKind { API, APP }

@Serializable
data class Account(
    val openId: String,
    val displayName: String,
    val avatarUrl: String = "",
    val kind: AccountKind = AccountKind.API,
    val accessToken: String = "",
    val refreshToken: String = "",
    /** epoch millis */
    val accessExpiresAt: Long = 0,
    val refreshExpiresAt: Long = 0,
    val uploads: Int = 0,
) {
    val needsRelogin: Boolean
        get() = when (kind) {
            AccountKind.API -> refreshExpiresAt < System.currentTimeMillis()
            AccountKind.APP -> false
        }
    val initials: String
        get() = displayName.filter { it.isLetterOrDigit() }.take(2).uppercase().ifEmpty { "TT" }
}

@Serializable
enum class ClipStatus { QUEUED, UPLOADING, PROCESSING, IN_DRAFTS, READY, SENT, PUBLISHED, FAILED }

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

/** A long video the clip maker cuts from (downloaded from YouTube or picked from the phone). */
@Serializable
data class Source(
    val id: String,
    /** file:// path or content:// uri */
    val uri: String,
    val title: String,
    val durationMs: Long,
    /** display size (rotation applied) */
    val width: Int,
    val height: Int,
    /** start times (ms) of clips already cut from it, so the next run picks other moments */
    val used: List<Long> = emptyList(),
)

@Serializable
enum class ClipLayout { CROP, BLUR }

@Serializable
enum class BannerPos { TOP, BOTTOM }

/** Output quality: hardware encoder bitrate (Media3 / MediaCodec) and x264 CRF for the software fallback. */
@Serializable
enum class ClipQuality(val label: String, val bitrate: Int, val crf: Int) {
    NORMAL("Обычное", 8_000_000, 21),
    HIGH("Высокое", 14_000_000, 19),
    MAX("Максимум", 24_000_000, 17),
}

@Serializable
data class MakerSettings(
    val count: Int = 5,
    val lengthSec: Int = 20,
    val layout: ClipLayout = ClipLayout.BLUR,
    /** 30 or 60: at 60 the source frame rate is kept (up to 60), at 30 extra frames are dropped */
    val fps: Int = 30,
    val quality: ClipQuality = ClipQuality.HIGH,
    /** content:// uri of a PNG banner drawn over every clip, or "" for none */
    val bannerUri: String = "",
    val bannerPos: BannerPos = BannerPos.BOTTOM,
    /** banner width as a share of the clip width */
    val bannerWidth: Float = 0.8f,
    /**
     * Video banner (content:// uri, "" = none): the clip freezes and blurs at [bannerAt] (0..1 of its length),
     * the banner plays in the middle with its sound — background keyed out, empty borders cropped.
     */
    val bannerVideoUri: String = "",
    val bannerAt: Float = 0.5f,
    val bannerVideoWidth: Float = 0.9f,
    /** Scheduled autopilot: every [autoEveryHours] find → download → cut [autoClips] clips → queue them. */
    val autoEnabled: Boolean = false,
    val autoEveryHours: Int = 24,
    val autoClips: Int = 3,
    /** minutes between the queued clips' post times */
    val autoGapMin: Int = 60,
    /** accounts the clips go to, one clip each in turn (empty = all accounts) */
    val autoAccounts: List<String> = emptyList(),
    /** YouTube search: last query, only Creative Commons videos, shortest video worth cutting (minutes) */
    val searchQuery: String = "",
    val ccOnly: Boolean = true,
    val minMinutes: Int = 10,
    /** autopilot: how many found videos to download before cutting */
    val autoTake: Int = 2,
)

/** The user's own Telegram bot (made with @BotFather): notifications and remote control. */
@Serializable
data class TelegramSettings(
    val enabled: Boolean = false,
    val token: String = "",
    /** bot @username, from getMe */
    val botName: String = "",
    /** the owner's chat; 0 = not paired yet */
    val chatId: Long = 0,
    /** code the owner sends as "/start <code>" to pair */
    val pairCode: String = "",
    /** send published / failed / autopilot messages */
    val notify: Boolean = true,
    val lastError: String = "",
)

@Serializable
data class AppState(
    val accounts: List<Account> = emptyList(),
    val clips: List<Clip> = emptyList(),
    val proxy: ProxySettings = ProxySettings(),
    val tiktok: TikTokApp = TikTokApp(),
    val sources: List<Source> = emptyList(),
    val maker: MakerSettings = MakerSettings(),
    /** the caption used last time, offered again for the next post */
    val lastCaption: String = "",
    val telegram: TelegramSettings = TelegramSettings(),
)
