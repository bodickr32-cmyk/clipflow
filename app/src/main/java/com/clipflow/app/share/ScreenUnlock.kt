package com.clipflow.app.share

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.clipflow.app.ClipflowApp
import com.clipflow.app.R
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.view.WindowManager
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The screen-lock PIN the user chose to let the auto-poster type, so posts go out on a locked phone.
 * Kept only on this phone, encrypted with a key from the Android Keystore (it never leaves the device
 * and is not in backups). One wrong attempt turns typing off until the PIN is saved again, so the
 * phone never gets locked out by repeated tries.
 */
object ScreenUnlock {
    private const val PREFS = "unlock"
    private const val ALIAS = "clipflow_unlock"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun has(ctx: Context) = prefs(ctx).contains("pin")

    /** Last typing of the PIN did not unlock the phone: don't try again until it is saved anew. */
    fun isBad(ctx: Context) = prefs(ctx).getBoolean("bad", false)
    fun markBad(ctx: Context) = prefs(ctx).edit().putBoolean("bad", true).apply()

    fun save(ctx: Context, pin: String) {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val data = c.doFinal(pin.toByteArray())
        val enc = Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(data, Base64.NO_WRAP)
        prefs(ctx).edit().putString("pin", enc).putBoolean("bad", false).apply()
    }

    fun clear(ctx: Context) = prefs(ctx).edit().clear().apply()

    fun get(ctx: Context): String? = runCatching {
        val (iv, data) = prefs(ctx).getString("pin", null)!!.split(":").map { Base64.decode(it, Base64.NO_WRAP) }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv)) }
        String(c.doFinal(data))
    }.getOrNull()

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return gen.generateKey()
    }

    /** Screen off or lock screen showing. */
    fun locked(ctx: Context): Boolean {
        val power = ctx.getSystemService(PowerManager::class.java)
        val lock = ctx.getSystemService(KeyguardManager::class.java)
        return !power.isInteractive || lock.isKeyguardLocked
    }

    /** The auto-poster can get past the lock screen: no lock, a swipe-only lock, or a saved working PIN. */
    fun canGetIn(ctx: Context): Boolean {
        if (!locked(ctx)) return true
        val secure = ctx.getSystemService(KeyguardManager::class.java).isDeviceSecure
        return !secure || (has(ctx) && !isBad(ctx))
    }

    /** Turns the screen on and brings up the unlock screen (PIN pad); the auto-poster types the PIN. */
    fun wake(ctx: Context) {
        // 1) Turn the screen on directly.
        runCatching {
            @Suppress("DEPRECATION")
            ctx.getSystemService(PowerManager::class.java).newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                "clipflow:screen",
            ).acquire(20_000)
        }
        val open = Intent(ctx, UnlockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        // 2) Open the unlock screen over the lock screen.
        runCatching { ctx.startActivity(open) }
        // 3) Full-screen notification: the way alarm clocks wake the phone; works where 1 and 2 are blocked.
        runCatching {
            if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
                Build.VERSION.SDK_INT >= 33) return@runCatching
            val pi = PendingIntent.getActivity(ctx, 7303, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = NotificationCompat.Builder(ctx, ClipflowApp.CHANNEL_WAKE)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle("Clipflow публикует ролик")
                .setContentText("Разблокирую экран для публикации")
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setFullScreenIntent(pi, true)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setTimeoutAfter(90_000)
                .build()
            NotificationManagerCompat.from(ctx).notify(WAKE_ID, n)
        }
    }

    private const val WAKE_ID = 7303

    /** Done waking (unlocked or gave up): remove the full-screen notification. */
    fun doneWaking(ctx: Context) = NotificationManagerCompat.from(ctx).cancel(WAKE_ID)
}

/** Invisible: wakes the screen over the lock screen and asks the system to dismiss it. */
class UnlockActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val km = getSystemService(KeyguardManager::class.java)
        km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = finish()
            override fun onDismissCancelled() = finish()
            override fun onDismissError() = finish()
        })
        Handler(Looper.getMainLooper()).postDelayed({ if (!isFinishing) finish() }, 30_000)
    }
}
