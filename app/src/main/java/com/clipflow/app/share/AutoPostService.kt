package com.clipflow.app.share

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.clipflow.app.ClipflowApp
import com.clipflow.app.data.ClipStatus

/**
 * Accessibility service that finishes a post in the TikTok app after Clipflow hands it the video:
 * taps "Next", writes the caption, taps "Post". It acts only while a Clipflow post is pending
 * (for a few minutes after the clip was opened) and only inside the TikTok app.
 */
class AutoPostService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private val tick = Runnable { step() }

    override fun onServiceConnected() { running = this }
    override fun onDestroy() { if (running === this) running = null; super.onDestroy() }
    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (pending == null) return
        main.removeCallbacks(tick)
        main.postDelayed(tick, 700)
    }

    private fun step() {
        val p = pending ?: return
        val now = System.currentTimeMillis()
        if (now - p.startedAt > TIMEOUT_MS) {
            finish(p, ClipStatus.SENT, "Автопубликация не успела — проверьте TikTok и нажмите «Опубликовать» сами")
            return
        }
        val root = rootInActiveWindow ?: return reschedule()
        if (root.packageName?.toString() !in PostActivity.TIKTOK_PACKAGES) return reschedule()
        if (now - p.lastActionAt < 1500) return reschedule()

        when (p.stage) {
            Stage.EDIT -> {
                // Post screen already? (has the description field and a Post button)
                val post = find(root, POST)
                val field = editable(root)
                if (post != null && field != null) { p.stage = Stage.DESCRIBE; return step() }
                find(root, NEXT)?.let { click(it); p.lastActionAt = now }
            }
            Stage.DESCRIBE -> {
                val field = editable(root)
                if (p.caption.isNotBlank() && field != null && p.captionTries < 3 &&
                    !(field.text?.toString().orEmpty().contains(p.caption.take(20)))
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
                if (now - p.postedAt > 4000) {
                    finish(p, ClipStatus.PUBLISHED, null)
                    return
                }
            }
        }
        reschedule()
    }

    private fun reschedule() { main.removeCallbacks(tick); main.postDelayed(tick, 1500) }

    private fun finish(p: Pending, status: ClipStatus, error: String?) {
        pending = null
        main.removeCallbacks(tick)
        ClipflowApp.instance.store.updateClip(p.clipId) { it.copy(status = status, error = error) }
    }

    /** First visible, enabled node whose text or description is exactly one of [words], or its clickable parent. */
    private fun find(root: AccessibilityNodeInfo, words: List<String>): AccessibilityNodeInfo? {
        for (w in words) {
            for (n in root.findAccessibilityNodeInfosByText(w)) {
                val label = (n.text ?: n.contentDescription)?.toString()?.trim() ?: continue
                if (!label.equals(w, ignoreCase = true) || !n.isVisibleToUser || !n.isEnabled) continue
                var c: AccessibilityNodeInfo? = n
                while (c != null && !c.isClickable) c = c.parent
                if (c != null) return c
            }
        }
        return null
    }

    private fun editable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        node ?: return null
        if (node.isEditable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) editable(node.getChild(i))?.let { return it }
        return null
    }

    private fun click(n: AccessibilityNodeInfo) = n.performAction(AccessibilityNodeInfo.ACTION_CLICK)

    private enum class Stage { EDIT, DESCRIBE, POSTED }

    private class Pending(val clipId: String, val caption: String) {
        val startedAt = System.currentTimeMillis()
        var stage = Stage.EDIT
        var lastActionAt = 0L
        var postedAt = 0L
        var captionTries = 0
        var backPressed = false
    }

    companion object {
        private const val TIMEOUT_MS = 3 * 60_000L
        private val NEXT = listOf("Next", "Далее", "Дальше")
        private val POST = listOf("Post", "Опубликовать", "Publish")
        private val POST_NOW = listOf("Post now", "Опубликовать сейчас", "Всё равно опубликовать", "Все равно опубликовать")

        @Volatile private var pending: Pending? = null
        @Volatile private var running: AutoPostService? = null

        /** Arms the service for this clip; returns false if the service is off. */
        fun arm(clipId: String, caption: String): Boolean {
            val s = running ?: return false
            pending = Pending(clipId, caption)
            s.main.post { s.reschedule() }
            return true
        }

        fun isEnabled(ctx: Context): Boolean {
            val me = ComponentName(ctx, AutoPostService::class.java).flattenToString()
            val list = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
            return list.split(':').any { it.equals(me, ignoreCase = true) }
        }
    }
}
