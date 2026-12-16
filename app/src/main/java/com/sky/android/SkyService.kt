package com.sky.android

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.math.roundToInt

/** The part Android runs in the background: sees the screen and taps / types for Sky. */
class SkyService : AccessibilityService() {

    companion object {
        @Volatile var instance: SkyService? = null
            private set
    }

    private val main = Handler(Looper.getMainLooper())
    private var bubble: Bubble? = null
    val bubbleView: Bubble? get() = bubble
    @Volatile var link: Link? = null
        private set
    private val prefWatcher = SharedPreferences.OnSharedPreferenceChangeListener { _, k ->
        if (k == Prefs.LINK) startLink()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        bubble = Bubble(this).also { it.show() }
        instance = this
        Prefs.of(this).registerOnSharedPreferenceChangeListener(prefWatcher)
        startLink()
        if (Prefs.of(this).getBoolean(Prefs.WAKE, true)) VoiceService.start(this)
    }

    /** Connect to Sky on the PC using the link code from the Sky app. */
    private fun startLink() {
        link?.stop()
        val code = Prefs.of(this).getString(Prefs.LINK, "").orEmpty()
        link = if (code.isBlank()) null else Link(code, "phone", "pc") { id, text ->
            main.post { bubble?.runRemote(id, text) }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        VoiceService.stop(this)
        Prefs.of(this).unregisterOnSharedPreferenceChangeListener(prefWatcher)
        link?.stop()
        link = null
        bubble?.remove()
        bubble = null
        super.onDestroy()
    }

    // ----- seeing -----
    fun capture(): Bitmap? {
        repeat(3) { attempt ->
            val latch = CountDownLatch(1)
            var result: Bitmap? = null
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(shot: ScreenshotResult) {
                    try {
                        val hw = Bitmap.wrapHardwareBuffer(shot.hardwareBuffer, shot.colorSpace)
                        result = hw?.copy(Bitmap.Config.ARGB_8888, false)
                    } finally {
                        shot.hardwareBuffer.close()
                        latch.countDown()
                    }
                }

                override fun onFailure(errorCode: Int) {
                    latch.countDown()
                }
            })
            latch.await(5, TimeUnit.SECONDS)
            if (result != null) return result
            Thread.sleep(1100L * (attempt + 1))   // Android limits how often screenshots can be taken
        }
        return null
    }

    fun readScreen(scale: Float): String {
        val sb = StringBuilder()
        val roots = windows.mapNotNull { it.root }.ifEmpty { listOfNotNull(rootInActiveWindow) }
        for (r in roots) dump(r, 0, sb, scale)
        if (sb.isEmpty()) return "Nothing readable on screen."
        return "Items on screen. (x,y) are tap points in screenshot coordinates:\n" + sb.toString().take(15000)
    }

    private fun dump(n: AccessibilityNodeInfo, depth: Int, sb: StringBuilder, scale: Float) {
        if (depth > 50 || sb.length > 15000) return
        if (n.packageName?.toString() == packageName) return          // skip Sky's own bubble
        val t = n.text?.toString()?.trim().orEmpty()
        val d = n.contentDescription?.toString()?.trim().orEmpty()
        if (n.isVisibleToUser && (t.isNotEmpty() || d.isNotEmpty() || n.isClickable || n.isEditable)) {
            val r = Rect()
            n.getBoundsInScreen(r)
            val kind = n.className?.toString()?.substringAfterLast('.') ?: "View"
            val flags = listOfNotNull(
                if (n.isClickable) "tap" else null,
                if (n.isEditable) "text box" else null,
                if (n.isChecked) "checked" else null,
                if (n.isFocused) "focused" else null,
            ).joinToString(", ")
            sb.append("  ".repeat(min(depth, 10)))
                .append("(").append((r.centerX() / scale).roundToInt())
                .append(",").append((r.centerY() / scale).roundToInt()).append(") ")
                .append(kind)
            if (t.isNotEmpty()) sb.append(" \"").append(t.take(120)).append("\"")
            if (d.isNotEmpty() && d != t) sb.append(" [").append(d.take(120)).append("]")
            if (flags.isNotEmpty()) sb.append(" {").append(flags).append("}")
            sb.append('\n')
        }
        for (i in 0 until n.childCount) n.getChild(i)?.let { dump(it, depth + 1, sb, scale) }
    }

    /** Name of the app on screen right now. */
    fun currentApp(): String {
        val pkg = rootInActiveWindow?.packageName?.toString() ?: return "unknown"
        return try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        } catch (_: Exception) { pkg }
    }

    // ----- doing -----
    private fun gesture(path: Path, durationMs: Long): Boolean {
        val latch = CountDownLatch(1)
        var ok = false
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        main.post {
            val sent = dispatchGesture(g, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    ok = true
                    latch.countDown()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    latch.countDown()
                }
            }, null)
            if (!sent) latch.countDown()
        }
        latch.await(durationMs + 3000, TimeUnit.MILLISECONDS)
        return ok
    }

    fun tap(x: Float, y: Float) = gesture(Path().apply { moveTo(x, y) }, 60)

    fun longPress(x: Float, y: Float) = gesture(Path().apply { moveTo(x, y) }, 800)

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long) =
        gesture(Path().apply { moveTo(x1, y1); lineTo(x2, y2) }, ms.coerceIn(100, 3000))

    fun typeText(text: String, replace: Boolean): Boolean {
        val node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        val existing = if (replace || node.isShowingHintText) "" else node.text?.toString().orEmpty()
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, existing + text)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun press(key: String): String {
        val action = when (key.lowercase()) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents", "recent_apps" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            "lock" -> GLOBAL_ACTION_LOCK_SCREEN
            "enter", "send", "search" -> {
                val node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    ?: return "No text box is selected, so there is nothing to press Enter in."
                val ok = node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                return if (ok) "Pressed Enter." else "This text box doesn't take Enter. Tap the Send button instead."
            }
            else -> return "Unknown key '$key'."
        }
        return if (performGlobalAction(action)) "Pressed $key." else "Couldn't press $key."
    }

    /** Tap the Send button on screen (or press Enter in the text box). Returns null if none. */
    fun tapSend(): String? {
        val roots = windows.mapNotNull { it.root }.ifEmpty { listOfNotNull(rootInActiveWindow) }
        var best: AccessibilityNodeInfo? = null
        var bestScore = 0
        fun visit(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 60 || n.packageName?.toString() == packageName) return
            if (n.isVisibleToUser) {
                val label = ((n.contentDescription ?: "").toString() + " " + (n.text ?: "").toString())
                    .trim().lowercase()
                val score = when {
                    label == "send" || label == "send message" || label == "send sms" -> 3
                    label.startsWith("send") && label.length < 30 -> 2
                    n.viewIdResourceName?.lowercase()?.contains("send") == true -> 1
                    else -> 0
                }
                if (score > bestScore) { best = n; bestScore = score }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { visit(it, depth + 1) }
        }
        roots.forEach { visit(it, 0) }
        var target = best
        while (target != null && !target.isClickable) target = target.parent
        if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return "Sent."
        val input = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return null
        return if (input.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id))
            "Sent." else null
    }

    fun openApp(name: String): String {
        val q = name.trim()
        if (q.startsWith("http://") || q.startsWith("https://")) {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(q)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return "Opened $q."
        }
        val pm = packageManager
        val apps = pm.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it to it.loadLabel(pm).toString() }
        val lower = q.lowercase()
        val match = apps.firstOrNull { it.second.lowercase() == lower }
            ?: apps.firstOrNull { it.second.lowercase().startsWith(lower) }
            ?: apps.firstOrNull { it.second.lowercase().contains(lower) }
            ?: apps.firstOrNull { it.second.length > 2 && lower.contains(it.second.lowercase()) }
            ?: return "No app called '$q'. Installed apps: " +
                apps.map { it.second }.sorted().joinToString(", ").take(2000)
        val intent = pm.getLaunchIntentForPackage(match.first.activityInfo.packageName)
            ?: return "Couldn't open ${match.second}."
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return "Opened ${match.second}."
    }
}
