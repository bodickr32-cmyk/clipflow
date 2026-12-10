package com.clipflow.app.share

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.clipflow.app.ClipflowApp
import com.clipflow.app.R
import com.clipflow.app.data.AccountKind
import com.clipflow.app.data.ClipStatus
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Accessibility service that posts Clipflow clips in the TikTok app, one at a time:
 *  1. opens TikTok → Profile and reads the active @handle;
 *  2. if it's not the clip's account, opens the account switcher and taps the right one;
 *  3. hands TikTok the video, taps "Next", writes the caption, taps "Post".
 * Posting steps are chosen by what is on the screen right now (not by a fixed order), so a stray
 * "back" or a slow screen doesn't derail it. A step that makes no progress for 20 s fails
 * with a notification listing the buttons it saw, so the cause is visible.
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
        main.postDelayed(tick, 400)
    }

    // ---------- queue ----------

    private fun startNext() {
        if (active != null) return
        val p = queue.poll() ?: dueReadyClip() ?: return
        val store = ClipflowApp.instance.store
        if (store.clip(p.clipId) == null) return startNext()
        p.startedAt = System.currentTimeMillis()
        active = p
        store.updateClip(p.clipId) { it.copy(status = ClipStatus.UPLOADING, error = null) }
        if (p.handle == null) share(p) else openTikTok(p)
        reschedule()
    }

    /**
     * Safety net: a clip whose time has come but that never reached the queue (its start was lost),
     * picked up once the previous one is done. Only app-posted clips, oldest first.
     */
    private fun dueReadyClip(): Pending? {
        val store = ClipflowApp.instance.store
        val now = System.currentTimeMillis()
        val clip = store.current.clips
            .filter { it.status == ClipStatus.READY && it.scheduledAt <= now && now - it.scheduledAt < 2 * 3600_000L && it.id !in tried }
            .filter { c -> store.account(c.accountOpenId)?.kind != AccountKind.API }
            .minByOrNull { it.scheduledAt } ?: return null
        tried += clip.id // never loop on the same clip
        val handle = store.account(clip.accountOpenId)?.takeIf { it.kind == AccountKind.APP }?.displayName
            ?.trim()?.removePrefix("@")?.takeIf { HANDLE.matches("@$it") }
        return Pending(clip.id, clip.caption, Uri.parse(clip.uri), handle)
    }

    private val tried = HashSet<String>()

    private fun finish(p: Pending, status: ClipStatus, error: String?) {
        if (active !== p) return
        active = null
        main.removeCallbacks(tick)
        val store = ClipflowApp.instance.store
        store.updateClip(p.clipId) { it.copy(status = status, error = error) }
        if (status == ClipStatus.PUBLISHED) {
            store.clip(p.clipId)?.accountOpenId?.let(store::account)?.let { store.upsertAccount(it.copy(uploads = it.uploads + 1)) }
        } else if (error != null) {
            notifyError(p, error)
        }
        // Let TikTok settle before the next clip. If the next one goes to another account, give the upload
        // of this one a head start: TikTok refuses to switch accounts while it is still uploading.
        val next = queue.peek()
        val otherAccount = status == ClipStatus.PUBLISHED && next != null && next.handle != null &&
            !next.handle.equals(p.handle, ignoreCase = true)
        main.postDelayed({ startNext() }, if (otherAccount) 15_000L else 2000L)
    }

    private fun fail(p: Pending, why: String, root: AccessibilityNodeInfo?) {
        val seen = root?.let { visibleLabels(it) }.orEmpty()
        val tail = if (seen.isEmpty()) "" else "\nНа экране: " + seen.joinToString(" · ")
        finish(p, ClipStatus.FAILED, why + tail)
    }

    private fun openTikTok(p: Pending) {
        val pkg = PostActivity.tiktokPackage(this) ?: return fail(p, "Приложение TikTok не установлено", null)
        val launch = packageManager.getLaunchIntentForPackage(pkg) ?: return fail(p, "Не удалось открыть TikTok", null)
        startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        p.moveTo(Stage.PROFILE)
    }

    private fun share(p: Pending) {
        runCatching { PostActivity.openInTikTok(this, p.uri, p.caption) }
            .onFailure { return fail(p, "Не удалось открыть TikTok: ${it.message}", null) }
        ClipflowApp.instance.store.updateClip(p.clipId) { it.copy(status = ClipStatus.SENT) }
        p.moveTo(Stage.POSTING)
    }

    // ---------- the state machine ----------

    private fun step() {
        val p = active ?: return
        val now = System.currentTimeMillis()
        val root = rootInActiveWindow
        if (now - p.startedAt - p.uploadWaitMs > TIMEOUT_MS) return fail(p, "Автопубликация не успела за ${TIMEOUT_MS / 60000} мин (этап: ${p.stage.label})", root)
        if (now - p.stageSince > STALL_MS) return fail(p, "Застряло на этапе «${p.stage.label}»", root)
        if (root == null || root.packageName?.toString() !in PostActivity.TIKTOK_PACKAGES) return reschedule()
        if (now < p.waitUntil) return reschedule()

        // Switching accounts while TikTok still uploads the last video: it says "wait until it's uploaded".
        // Close that note and wait, without counting it as a failed switch.
        if (p.stage == Stage.PROFILE || p.stage == Stage.PICK || p.stage == Stage.MENU) {
            // Only matters when a switch is needed: on the right account the post can go ahead.
            val onTarget = p.stage == Stage.PROFILE && currentHandle(root)?.equals(p.handle, ignoreCase = true) == true
            if (!onTarget && uploadBusy(root)) {
                if (p.uploadWaitMs > UPLOAD_WAIT_MAX) return fail(p, "TikTok слишком долго загружает предыдущее видео", root)
                find(root, DISMISS)?.let { click(it) }
                p.uploadWaitMs += UPLOAD_POLL
                p.progress(); p.pause(UPLOAD_POLL)
                if (p.stage != Stage.PROFILE) { performGlobalAction(GLOBAL_ACTION_BACK); p.moveTo(Stage.PROFILE) }
                return reschedule()
            }
        }

        when (p.stage) {
            Stage.PROFILE -> profileStep(p, root)
            Stage.PICK -> pickStep(p, root)
            Stage.MENU -> menuStep(p, root)
            Stage.POSTING -> postingStep(p, root)
            Stage.POSTED -> postedStep(p, root)
        }
        if (active === p) reschedule()
    }

    private fun profileStep(p: Pending, root: AccessibilityNodeInfo) {
        val current = currentHandle(root)
        when {
            current == null -> { find(root, PROFILE_TAB)?.let { click(it) }; p.pause(1200) }
            current.equals(p.handle, ignoreCase = true) -> share(p)
            p.switchTries >= 4 -> fail(p, "В TikTok открыт @$current, не удалось переключиться на @${p.handle} — переключитесь вручную", root)
            else -> {
                p.switchTries++
                if (p.switchTries % 2 == 0) {
                    // Way 2: ☰ → Settings and privacy → Switch account.
                    val menu = find(root, MENU) ?: topRightButton(root)
                    if (menu != null) { click(menu); p.moveTo(Stage.MENU) }
                } else {
                    // Way 1: the nickname above the @handle opens the account list (new profile layout);
                    // older layouts have it centered at the top.
                    val direct = find(root, SWITCH)
                    if (direct != null) click(direct) else tapNickname(root, current)
                    p.moveTo(Stage.PICK)
                }
                p.pause(1500)
            }
        }
    }

    /** Taps the nickname shown just above the @handle (it isn't always a "button", so tap the screen there). */
    private fun tapNickname(root: AccessibilityNodeInfo, handle: String) {
        var handleNode: AccessibilityNodeInfo? = null
        walk(root) { n -> if (handleNode == null && n.isVisibleToUser && n.text?.toString()?.trim() == "@$handle") handleNode = n }
        val hb = handleNode?.let { bounds(it) }
        if (hb == null) { topTitle(root)?.let { click(it) }; return }
        // Nearest text right above the handle.
        var best: Pair<Int, AccessibilityNodeInfo>? = null
        walk(root) { n ->
            if (!n.isVisibleToUser || n.text.isNullOrBlank() || n == handleNode) return@walk
            val b = bounds(n)
            val gap = hb.top - b.bottom
            if (gap in -4..(hb.height() * 3) && b.left < hb.right && b.right > hb.left - hb.width()) {
                if (best == null || gap < best!!.first) best = gap to n
            }
        }
        val target = best?.second
        val c = target?.let { clickableAncestor(it) }
        if (c != null && bounds(c).height() < bounds(root).height() / 4) { click(c); return }
        val tb = target?.let { bounds(it) }
        val x = tb?.exactCenterX() ?: (hb.left + hb.height() * 1.5f)
        val y = tb?.exactCenterY() ?: (hb.top - hb.height() * 1.2f)
        tap(x, y)
    }

    /** ☰ → "Settings and privacy" → (scroll) → "Switch account". */
    private fun menuStep(p: Pending, root: AccessibilityNodeInfo) {
        find(root, SWITCH)?.let { click(it); p.moveTo(Stage.PICK); p.pause(1500); return }
        find(root, SETTINGS)?.let { click(it); p.progress(); p.pause(1500); return }
        if (p.scrolls < 8) {
            val list = scrollable(root)
            if (list != null && list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
                p.scrolls++; p.progress(); p.pause(700); return
            }
        }
        if (System.currentTimeMillis() - p.stageSince > 5000) {
            // Couldn't find it: back out to the profile and try the other way.
            performGlobalAction(GLOBAL_ACTION_BACK)
            performGlobalAction(GLOBAL_ACTION_BACK)
            p.scrolls = 0
            p.moveTo(Stage.PROFILE)
            p.pause(1500)
        }
    }

    private fun pickStep(p: Pending, root: AccessibilityNodeInfo) {
        val target = findAccount(root, p.handle!!)
        if (target != null) {
            click(target)
            p.moveTo(Stage.PROFILE)
            p.pause(3000) // switching reloads TikTok
        } else if (System.currentTimeMillis() - p.stageSince > 4000) {
            if (p.switchTries >= 4) return fail(p, "Аккаунта @${p.handle} нет в списке аккаунтов TikTok на этом телефоне — войдите в него в TikTok", root)
            performGlobalAction(GLOBAL_ACTION_BACK)
            p.moveTo(Stage.PROFILE)
            p.pause(1000)
        }
    }

    /** Editor ("Next") or the post screen (description + "Post"): act on whichever is showing. */
    private fun postingStep(p: Pending, root: AccessibilityNodeInfo) {
        // "Confirm that Everyone can see your post" and similar: it only shows after Post was pressed.
        find(root, CONFIRM)?.let { click(it); p.progress(); p.moveTo(Stage.POSTED); p.pause(1200); return }
        val field = editable(root)
        val post = find(root, POST)
        val keyboard = keyboardOpen()

        if (field != null && (post != null || keyboard || find(root, DRAFTS) != null)) {
            // Post screen.
            if (p.caption.isNotBlank() && !hasCaption(field, p.caption)) {
                if (p.captionTries >= 3) return fail(p, "TikTok не принимает подпись", root)
                p.captionTries++
                setCaption(field, p.caption)
                p.progress(); p.pause(1000)
                return
            }
            if (post == null) {
                // The Post button is hidden behind the keyboard: close only the keyboard.
                if (keyboard) { performGlobalAction(GLOBAL_ACTION_BACK); p.pause(800) }
                return
            }
            if (click(post)) { p.postClicks++; p.moveTo(Stage.POSTED); p.pause(1500) }
            return
        }
        // Editor (or back on it after a stray "back"): go forward.
        find(root, NEXT)?.let { click(it); p.progress(); p.pause(1500) }
    }

    private fun postedStep(p: Pending, root: AccessibilityNodeInfo) {
        find(root, POST_NOW)?.let { click(it); p.progress(); p.pause(1200); return }
        find(root, CONFIRM)?.let { click(it); p.progress(); p.pause(1200); return }
        val stillThere = editable(root) != null && find(root, POST) != null
        if (!stillThere) return finish(p, ClipStatus.PUBLISHED, null)
        // Still on the post screen: TikTok didn't take the tap (or is processing). Try once more, then go back to posting.
        if (System.currentTimeMillis() - p.stageSince > 5000) {
            if (p.postClicks >= 3) return fail(p, "TikTok не публикует — кнопка «Опубликовать» не срабатывает", root)
            p.moveTo(Stage.POSTING)
        }
    }

    private fun reschedule() { main.removeCallbacks(tick); main.postDelayed(tick, 800) }

    // ---------- actions ----------

    private fun hasCaption(field: AccessibilityNodeInfo, caption: String): Boolean {
        val have = field.text?.toString().orEmpty().replace(Regex("\\s+"), " ").trim()
        val want = caption.replace(Regex("\\s+"), " ").trim()
        return have.contains(want.take(25))
    }

    private fun setCaption(field: AccessibilityNodeInfo, caption: String) {
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, caption) }
        if (field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return
        // Some TikTok builds only accept a paste into a focused field (the caption is on the clipboard).
        field.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        field.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    private fun keyboardOpen() = runCatching { windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD } }.getOrDefault(false)

    private fun click(n: AccessibilityNodeInfo) = n.performAction(AccessibilityNodeInfo.ACTION_CLICK)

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

    /** In the account switcher: the row for [handle] ("handle" or "@handle"). */
    private fun findAccount(root: AccessibilityNodeInfo, handle: String): AccessibilityNodeInfo? {
        var hit: AccessibilityNodeInfo? = null
        walk(root) { n ->
            if (hit != null || !n.isVisibleToUser) return@walk
            val t = (n.text ?: n.contentDescription)?.toString()?.trim()?.removePrefix("@") ?: return@walk
            if (t.equals(handle, ignoreCase = true) || t.contains("@$handle", ignoreCase = true)) hit = clickableAncestor(n)
        }
        return hit
    }

    /** First visible, enabled node whose text or description is exactly one of [words], as a clickable node. */
    private fun find(root: AccessibilityNodeInfo, words: List<String>): AccessibilityNodeInfo? {
        for (w in words) {
            for (n in root.findAccessibilityNodeInfosByText(w)) {
                val label = (n.text ?: n.contentDescription)?.toString()?.trim() ?: continue
                if (!label.equals(w, ignoreCase = true) || !n.isVisibleToUser) continue
                val c = clickableAncestor(n) ?: continue
                if (c.isEnabled) return c
            }
        }
        return null
    }

    /** TikTok is still uploading/posting the previous video (a "please wait" note or a progress line). */
    private fun uploadBusy(root: AccessibilityNodeInfo): Boolean {
        var busy = false
        walk(root) { n ->
            if (busy || !n.isVisibleToUser) return@walk
            val t = (n.text ?: n.contentDescription)?.toString()?.lowercase() ?: return@walk
            if (t.length > 300) return@walk
            busy = UPLOAD_WORDS.any { it in t } || UPLOAD_PERCENT.containsMatchIn(t)
        }
        return busy
    }

    /** Short labels of visible clickable things, for error messages. */
    private fun visibleLabels(root: AccessibilityNodeInfo): List<String> {
        val out = LinkedHashSet<String>()
        walk(root) { n ->
            if (out.size >= 12 || !n.isVisibleToUser) return@walk
            val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
            if (t.isNotEmpty() && t.length <= 30 && (n.isClickable || n.isEditable)) out += t
        }
        return out.toList()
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

    /** Right-most clickable icon in the top bar (☰ on the profile). */
    private fun topRightButton(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val screen = bounds(root)
        var best: AccessibilityNodeInfo? = null
        walk(root) { n ->
            if (!n.isVisibleToUser || !n.isClickable) return@walk
            val b = bounds(n)
            if (b.top < screen.top + screen.height() / 10 && b.width() < screen.width() / 4 &&
                (best == null || b.right > bounds(best!!).right)
            ) best = n
        }
        return best
    }

    private fun scrollable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        node ?: return null
        if (node.isScrollable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) scrollable(node.getChild(i))?.let { return it }
        return null
    }

    private fun tap(x: Float, y: Float) {
        val path = android.graphics.Path().apply { moveTo(x, y) }
        val g = android.accessibilityservice.GestureDescription.Builder()
            .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 60))
            .build()
        dispatchGesture(g, null, null)
    }

    private fun notifyError(p: Pending, text: String) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val n = NotificationCompat.Builder(this, ClipflowApp.CHANNEL_UPLOADS)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Не удалось опубликовать" + (p.handle?.let { " в @$it" } ?: ""))
            .setContentText(text.lineSequence().first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(this).notify(p.clipId.hashCode(), n)
    }

    private enum class Stage(val label: String) {
        PROFILE("проверка аккаунта"), PICK("смена аккаунта"), MENU("меню → смена аккаунта"), POSTING("редактор и подпись"), POSTED("публикация")
    }

    private class Pending(val clipId: String, val caption: String, val uri: Uri, val handle: String?) {
        var startedAt = System.currentTimeMillis()
        var stage = Stage.PROFILE
        var stageSince = System.currentTimeMillis()
        var waitUntil = 0L
        var captionTries = 0
        var switchTries = 0
        var postClicks = 0
        var scrolls = 0
        /** time spent waiting for TikTok to finish uploading the previous video (not counted as "stuck") */
        var uploadWaitMs = 0L

        fun moveTo(s: Stage) { stage = s; progress() }
        /** Something happened: reset the "stuck" timer. */
        fun progress() { stageSince = System.currentTimeMillis() }
        fun pause(ms: Long) { waitUntil = System.currentTimeMillis() + ms }
    }

    companion object {
        private const val TIMEOUT_MS = 2 * 60_000L
        private const val STALL_MS = 20_000L
        private const val UPLOAD_POLL = 5_000L
        private const val UPLOAD_WAIT_MAX = 10 * 60_000L
        private val UPLOAD_WORDS = listOf(
            "wait until", "until your video", "until the video", "video is uploading", "is being uploaded",
            "uploading", "still posting", "подождите", "дождитесь", "загружается", "загрузка видео",
            "публикуется", "идёт публикация", "идет публикация", "пока видео",
        )
        private val UPLOAD_PERCENT = Regex("(post|upload|публик|загруз)[^\\n]{0,20}\\d{1,3}\\s?%")
        private val DISMISS = listOf("OK", "ОК", "Ok", "Got it", "Понятно", "Хорошо")
        private val HANDLE = Regex("^@[A-Za-z0-9._]{2,24}$")
        private val PROFILE_TAB = listOf("Profile", "Профиль", "Me", "Я")
        private val SWITCH = listOf("Switch account", "Switch accounts", "Сменить аккаунт", "Переключить аккаунт", "Переключение аккаунтов")
        private val MENU = listOf("Menu", "Меню", "Profile menu", "Settings and privacy", "Open menu")
        private val SETTINGS = listOf("Settings and privacy", "Настройки и конфиденциальность", "Настройки и приватность", "Settings", "Настройки")
        private val NEXT = listOf("Next", "Далее", "Дальше")
        private val POST = listOf("Post", "Опубликовать", "Publish", "Опубликовать видео")
        private val DRAFTS = listOf("Drafts", "Черновики", "Черновик", "Save draft")
        /** Confirmation dialogs after Post (audience "Everyone", etc.); never the "Change" button next to it. */
        private val CONFIRM = listOf("Confirm", "Подтвердить", "Подтверждаю")
        private val POST_NOW = listOf("Post now", "Опубликовать сейчас", "Всё равно опубликовать", "Все равно опубликовать")

        private val queue = ConcurrentLinkedQueue<Pending>()
        @Volatile private var active: Pending? = null
        @Volatile private var running: AutoPostService? = null

        /**
         * Queues a clip for auto-posting; [handle] is the TikTok @name to post from (null: whatever account is open).
         * Asking again for the same clip (a retry) drops its stuck attempt and starts over.
         * Returns false if the service is off.
         */
        fun enqueue(clipId: String, caption: String, uri: Uri, handle: String?): Boolean {
            val s = running ?: return false
            val h = handle?.trim()?.removePrefix("@")?.takeIf { HANDLE.matches("@$it") }
            queue.removeAll { it.clipId == clipId }
            queue += Pending(clipId, caption, uri, h)
            s.main.post {
                val a = active
                val stuck = a != null && (a.clipId == clipId || System.currentTimeMillis() - a.stageSince > STALL_MS)
                if (stuck) { active = null; s.main.removeCallbacks(s.tick) }
                s.startNext()
            }
            return true
        }

        fun isEnabled(ctx: Context): Boolean {
            val me = ComponentName(ctx, AutoPostService::class.java).flattenToString()
            val list = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
            return list.split(':').any { it.equals(me, ignoreCase = true) }
        }
    }
}
