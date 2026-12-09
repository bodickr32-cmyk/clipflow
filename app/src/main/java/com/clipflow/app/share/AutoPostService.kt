package com.clipflow.app.share

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.clipflow.app.ClipflowApp
import com.clipflow.app.data.ClipStatus
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Accessibility service that posts Clipflow clips in the TikTok app, one at a time:
 *  1. opens TikTok → Profile and reads the active @handle;
 *  2. if it's not the clip's account, opens the account switcher and taps the right one;
 *  3. hands TikTok the video, taps "Next", writes the caption, taps "Post".
 * It acts only while a Clipflow post is in progress and only inside the TikTok app.
 */
class AutoPostService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private val tick = Runnable { step() }

    override fun onServiceConnected() { running = this; main.post { startNext() } }
    override fun onDestroy() { if (running === this) running = null; super.onDestroy() }
    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (active == null) return
        main.removeCallbacks(tick)
        main.postDelayed(tick, 700)
    }

    // ---------- queue ----------

    private fun startNext() {
        if (active != null) return
        val p = queue.poll() ?: return
        val store = ClipflowApp.instance.store
        if (store.clip(p.clipId) == null) return startNext()
        p.startedAt = System.currentTimeMillis()
        active = p
        store.updateClip(p.clipId) { it.copy(status = ClipStatus.UPLOADING, error = null) }
        if (p.handle == null) share(p) else openTikTok(p)
        reschedule()
    }

    private fun finish(p: Pending, status: ClipStatus, error: String?) {
        if (active !== p) return
        active = null
        main.removeCallbacks(tick)
        val store = ClipflowApp.instance.store
        store.updateClip(p.clipId) { it.copy(status = status, error = error) }
        if (status == ClipStatus.PUBLISHED) {
            store.clip(p.clipId)?.accountOpenId?.let(store::account)?.let { store.upsertAccount(it.copy(uploads = it.uploads + 1)) }
        }
        // Let TikTok settle before the next clip.
        main.postDelayed({ startNext() }, 3000)
    }

    private fun openTikTok(p: Pending) {
        val pkg = PostActivity.tiktokPackage(this)
            ?: return finish(p, ClipStatus.FAILED, "Приложение TikTok не установлено")
        val launch = packageManager.getLaunchIntentForPackage(pkg)
            ?: return finish(p, ClipStatus.FAILED, "Не удалось открыть TikTok")
        startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        p.stage = Stage.PROFILE
        p.lastActionAt = System.currentTimeMillis()
    }

    private fun share(p: Pending) {
        runCatching { PostActivity.openInTikTok(this, p.uri, p.caption) }
            .onFailure { return finish(p, ClipStatus.FAILED, "Не удалось открыть TikTok: ${it.message}") }
        ClipflowApp.instance.store.updateClip(p.clipId) { it.copy(status = ClipStatus.SENT) }
        p.stage = Stage.EDIT
        p.lastActionAt = System.currentTimeMillis()
    }

    // ---------- the state machine, driven by TikTok's screen changes ----------

    private fun step() {
        val p = active ?: return
        val now = System.currentTimeMillis()
        if (now - p.startedAt > TIMEOUT_MS) {
            return finish(
                p, if (p.stage >= Stage.EDIT) ClipStatus.SENT else ClipStatus.FAILED,
                "Автопубликация не успела (этап: ${p.stage.label}) — проверьте TikTok",
            )
        }
        val root = rootInActiveWindow ?: return reschedule()
        if (root.packageName?.toString() !in PostActivity.TIKTOK_PACKAGES) return reschedule()
        if (now - p.lastActionAt < 1800) return reschedule()

        when (p.stage) {
            Stage.PROFILE -> {
                val current = currentHandle(root)
                if (current == null) {
                    // Not on the profile yet: tap the "Profile" tab.
                    find(root, PROFILE_TAB)?.let { click(it) }
                    p.lastActionAt = now
                } else if (current.equals(p.handle, ignoreCase = true)) {
                    share(p)
                } else if (p.switchTries >= 3) {
                    return finish(p, ClipStatus.FAILED, "В TikTok открыт @$current, не удалось переключиться на @${p.handle} — переключитесь вручную")
                } else {
                    p.switchTries++
                    val switcher = find(root, SWITCH) ?: topTitle(root)
                    if (switcher != null) { click(switcher); p.stage = Stage.PICK }
                    p.lastActionAt = now
                }
            }
            Stage.PICK -> {
                val target = findAccount(root, p.handle!!)
                if (target != null) {
                    click(target)
                    p.stage = Stage.PROFILE
                    p.lastActionAt = now + 2500 // switching reloads TikTok
                } else {
                    // Sheet didn't open or the account isn't signed in on this phone.
                    if (now - p.lastActionAt > 6000) {
                        if (p.switchTries >= 3) {
                            return finish(p, ClipStatus.FAILED, "Аккаунта @${p.handle} нет в списке аккаунтов TikTok на этом телефоне — войдите в него в TikTok")
                        }
                        performGlobalAction(GLOBAL_ACTION_BACK)
                        p.stage = Stage.PROFILE
                        p.lastActionAt = now
                    }
                }
            }
            Stage.EDIT -> {
                if (find(root, POST) != null && editable(root) != null) { p.stage = Stage.DESCRIBE; return step() }
                find(root, NEXT)?.let { click(it); p.lastActionAt = now }
            }
            Stage.DESCRIBE -> {
                val field = editable(root)
                if (p.caption.isNotBlank() && field != null && p.captionTries < 3 &&
                    !field.text?.toString().orEmpty().contains(p.caption.take(20))
                ) {
                    p.captionTries++
                    field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    val args = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, p.caption)
                    }
                    if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                        field.performAction(AccessibilityNodeInfo.ACTION_PASTE) // caption is on the clipboard
                    }
                    p.lastActionAt = now
                    return reschedule()
                }
                // Close the keyboard / hashtag suggestions before posting.
                if (p.captionTries > 0 && !p.backPressed) {
                    p.backPressed = true
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    p.lastActionAt = now
                    return reschedule()
                }
                val post = find(root, POST) ?: return reschedule()
                if (click(post)) { p.stage = Stage.POSTED; p.lastActionAt = now; p.postedAt = now }
            }
            Stage.POSTED -> {
                find(root, POST_NOW)?.let { click(it); p.lastActionAt = now; return reschedule() }
                if (now - p.postedAt > 4000) return finish(p, ClipStatus.PUBLISHED, null)
            }
        }
        reschedule()
    }

    private fun reschedule() { main.removeCallbacks(tick); main.postDelayed(tick, 1500) }

    // ---------- reading TikTok's screen ----------

    /** The active account's @handle on the Profile screen: the topmost visible "@name" text. */
    private fun currentHandle(root: AccessibilityNodeInfo): String? {
        val found = mutableListOf<Pair<Int, String>>()
        walk(root) { n ->
            val t = n.text?.toString()?.trim() ?: return@walk
            if (n.isVisibleToUser && HANDLE.matches(t)) found += bounds(n).top to t.removePrefix("@")
        }
        return found.minByOrNull { it.first }?.second
    }

    /** The account name at the top of the Profile screen (tapping it opens the account switcher). */
    private fun topTitle(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val screen = bounds(root)
        var best: AccessibilityNodeInfo? = null
        walk(root) { n ->
            if (best != null || !n.isVisibleToUser || n.text.isNullOrBlank()) return@walk
            val b = bounds(n)
            val centered = kotlin.math.abs(b.centerX() - screen.centerX()) < screen.width() / 5
            if (b.top < screen.top + screen.height() / 7 && centered) best = clickableAncestor(n)
        }
        return best
    }

    /** In the account switcher: the row for [handle] (shown as "handle", "@handle" or the nickname containing it). */
    private fun findAccount(root: AccessibilityNodeInfo, handle: String): AccessibilityNodeInfo? {
        var hit: AccessibilityNodeInfo? = null
        walk(root) { n ->
            if (hit != null || !n.isVisibleToUser) return@walk
            val t = (n.text ?: n.contentDescription)?.toString()?.trim()?.removePrefix("@") ?: return@walk
            if (t.equals(handle, ignoreCase = true)) hit = clickableAncestor(n)
        }
        return hit
    }

    /** First visible, enabled node whose text or description is exactly one of [words], as a clickable node. */
    private fun find(root: AccessibilityNodeInfo, words: List<String>): AccessibilityNodeInfo? {
        for (w in words) {
            for (n in root.findAccessibilityNodeInfosByText(w)) {
                val label = (n.text ?: n.contentDescription)?.toString()?.trim() ?: continue
                if (!label.equals(w, ignoreCase = true) || !n.isVisibleToUser || !n.isEnabled) continue
                clickableAncestor(n)?.let { return it }
            }
        }
        return null
    }

    private fun clickableAncestor(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var c: AccessibilityNodeInfo? = n
        while (c != null && !c.isClickable) c = c.parent
        return c
    }

    private fun editable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        node ?: return null
        if (node.isEditable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) editable(node.getChild(i))?.let { return it }
        return null
    }

    private fun walk(node: AccessibilityNodeInfo?, visit: (AccessibilityNodeInfo) -> Unit) {
        node ?: return
        visit(node)
        for (i in 0 until node.childCount) walk(node.getChild(i), visit)
    }

    private fun bounds(n: AccessibilityNodeInfo) = Rect().also { n.getBoundsInScreen(it) }

    private fun click(n: AccessibilityNodeInfo) = n.performAction(AccessibilityNodeInfo.ACTION_CLICK)

    private enum class Stage(val label: String) {
        PROFILE("проверка аккаунта"), PICK("смена аккаунта"), EDIT("редактор"), DESCRIBE("подпись"), POSTED("публикация")
    }

    private class Pending(val clipId: String, val caption: String, val uri: Uri, val handle: String?) {
        var startedAt = System.currentTimeMillis()
        var stage = Stage.PROFILE
        var lastActionAt = 0L
        var postedAt = 0L
        var captionTries = 0
        var switchTries = 0
        var backPressed = false
    }

    companion object {
        private const val TIMEOUT_MS = 4 * 60_000L
        private val HANDLE = Regex("^@[A-Za-z0-9._]{2,24}$")
        private val PROFILE_TAB = listOf("Profile", "Профиль", "Me", "Я")
        private val SWITCH = listOf("Switch account", "Сменить аккаунт", "Переключить аккаунт")
        private val NEXT = listOf("Next", "Далее", "Дальше")
        private val POST = listOf("Post", "Опубликовать", "Publish")
        private val POST_NOW = listOf("Post now", "Опубликовать сейчас", "Всё равно опубликовать", "Все равно опубликовать")

        private val queue = ConcurrentLinkedQueue<Pending>()
        @Volatile private var active: Pending? = null
        @Volatile private var running: AutoPostService? = null

        /**
         * Queues a clip for auto-posting; [handle] is the TikTok @name to post from (null: whatever account is open).
         * Returns false if the service is off.
         */
        fun enqueue(clipId: String, caption: String, uri: Uri, handle: String?): Boolean {
            val s = running ?: return false
            if (active?.clipId == clipId || queue.any { it.clipId == clipId }) return true
            queue += Pending(clipId, caption, uri, handle?.trim()?.removePrefix("@")?.takeIf { HANDLE.matches("@$it") })
            s.main.post { s.startNext() }
            return true
        }

        fun isEnabled(ctx: Context): Boolean {
            val me = ComponentName(ctx, AutoPostService::class.java).flattenToString()
            val list = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
            return list.split(':').any { it.equals(me, ignoreCase = true) }
        }
    }
}
