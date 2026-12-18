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

    fun readScreen(scale: Float, limit: Int = 15000): String {
        val sb = StringBuilder()
        val roots = windows.mapNotNull { it.root }.ifEmpty { listOfNotNull(rootInActiveWindow) }
        for (r in roots) dump(r, 0, sb, scale, limit)
        if (sb.isEmpty()) return "Nothing readable on screen."
        return "Items on screen. (x,y) are tap points:\n" + sb.toString().take(limit)
    }

    private fun dump(n: AccessibilityNodeInfo, depth: Int, sb: StringBuilder, scale: Float, limit: Int) {
        if (depth > 50 || sb.length > limit) return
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
        for (i in 0 until n.childCount) n.getChild(i)?.let { dump(it, depth + 1, sb, scale, limit) }
    }

    fun isLocked(): Boolean = getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked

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

    // ----- email -----
    /** Open a ready-to-go email (Gmail if installed) and press Send. */
    fun sendEmail(to: String, subject: String, body: String): String {
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + Uri.encode(to)))
            .putExtra(Intent.EXTRA_EMAIL, arrayOf(to))
            .putExtra(Intent.EXTRA_SUBJECT, subject)
            .putExtra(Intent.EXTRA_TEXT, body)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            packageManager.getPackageInfo("com.google.android.gm", 0)
            intent.setPackage("com.google.android.gm")
        } catch (_: Exception) { }
        try { startActivity(intent) } catch (e: Exception) { return "No email app could open: ${e.message}" }
        val pretty = if (subject.isNotBlank()) "Emailing $to\n\u201C$subject\u201D" else "Emailing $to"
        if (bubble?.confirm(pretty, 4) == false) return "The user cancelled. The email was NOT sent; it's still open as a draft."
        repeat(6) {                       // give the email app a moment to open, then send
            Thread.sleep(700)
            tapSend()?.let { return "Email sent to $to." }
        }
        return "The email is filled in but I couldn't find its Send button. Take a screenshot and tap Send."
    }

    // ----- calendar -----
    private fun calendarAllowed(write: Boolean) = checkSelfPermission(
        if (write) android.Manifest.permission.WRITE_CALENDAR else android.Manifest.permission.READ_CALENDAR
    ) == android.content.pm.PackageManager.PERMISSION_GRANTED

    fun addEvent(title: String, start: String, end: String?, location: String?, notes: String?): String {
        if (!calendarAllowed(true)) return "Calendar isn't allowed yet. Tell the user to tap \"Allow calendar\" in the Sky app."
        val zone = java.time.ZoneId.systemDefault()
        val startMs = try {
            java.time.LocalDateTime.parse(start).atZone(zone).toInstant().toEpochMilli()
        } catch (e: Exception) { return "Couldn't read the start time '$start'. Use the format 2026-12-17T15:00." }
        val endMs = end?.let {
            try { java.time.LocalDateTime.parse(it).atZone(zone).toInstant().toEpochMilli() } catch (_: Exception) { null }
        } ?: (startMs + 60 * 60_000)
        val cal = android.provider.CalendarContract.Calendars.CONTENT_URI
        var calId = -1L
        contentResolver.query(cal, arrayOf(
            android.provider.CalendarContract.Calendars._ID,
            android.provider.CalendarContract.Calendars.IS_PRIMARY,
            android.provider.CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL),
            "${android.provider.CalendarContract.Calendars.VISIBLE} = 1", null, null)?.use { c ->
            var bestPrimary = false
            while (c.moveToNext()) {
                if (c.getInt(2) < android.provider.CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR) continue
                val primary = c.getInt(1) == 1
                if (calId < 0 || (primary && !bestPrimary)) { calId = c.getLong(0); bestPrimary = primary }
            }
        }
        if (calId < 0) return "No calendar on this phone can be written to."
        val v = android.content.ContentValues().apply {
            put(android.provider.CalendarContract.Events.CALENDAR_ID, calId)
            put(android.provider.CalendarContract.Events.TITLE, title)
            put(android.provider.CalendarContract.Events.DTSTART, startMs)
            put(android.provider.CalendarContract.Events.DTEND, endMs)
            put(android.provider.CalendarContract.Events.EVENT_TIMEZONE, zone.id)
            if (!location.isNullOrBlank()) put(android.provider.CalendarContract.Events.EVENT_LOCATION, location)
            if (!notes.isNullOrBlank()) put(android.provider.CalendarContract.Events.DESCRIPTION, notes)
        }
        return try {
            contentResolver.insert(android.provider.CalendarContract.Events.CONTENT_URI, v)
            "Added \"$title\" on " + java.time.format.DateTimeFormatter.ofPattern("EEEE MMM d 'at' h:mm a")
                .format(java.time.Instant.ofEpochMilli(startMs).atZone(zone)) + "."
        } catch (e: Exception) { "Couldn't add the event: ${e.message}" }
    }

    fun readCalendar(days: Int): String {
        if (!calendarAllowed(false)) return "Calendar isn't allowed yet. Tell the user to tap \"Allow calendar\" in the Sky app."
        val zone = java.time.ZoneId.systemDefault()
        val from = java.time.LocalDate.now().atStartOfDay(zone).toInstant().toEpochMilli()
        val to = from + days.coerceIn(1, 31) * 86_400_000L
        val uri = android.provider.CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            android.content.ContentUris.appendId(it, from)
            android.content.ContentUris.appendId(it, to)
        }.build()
        val fmt = java.time.format.DateTimeFormatter.ofPattern("EEE MMM d, h:mm a")
        val sb = StringBuilder()
        contentResolver.query(uri, arrayOf(
            android.provider.CalendarContract.Instances.TITLE,
            android.provider.CalendarContract.Instances.BEGIN,
            android.provider.CalendarContract.Instances.EVENT_LOCATION,
            android.provider.CalendarContract.Instances.ALL_DAY), null, null,
            "${android.provider.CalendarContract.Instances.BEGIN} ASC")?.use { c ->
            while (c.moveToNext() && sb.length < 4000) {
                val whenText = if (c.getInt(3) == 1) "all day " +
                    java.time.format.DateTimeFormatter.ofPattern("EEE MMM d").format(
                        java.time.Instant.ofEpochMilli(c.getLong(1)).atZone(java.time.ZoneOffset.UTC))
                    else fmt.format(java.time.Instant.ofEpochMilli(c.getLong(1)).atZone(zone))
                sb.append("- ").append(whenText).append(": ").append(c.getString(0) ?: "(no title)")
                c.getString(2)?.takeIf { it.isNotBlank() }?.let { sb.append(" @ ").append(it) }
                sb.append('\n')
            }
        }
        return if (sb.isEmpty()) "Nothing on the calendar." else sb.toString()
    }

    /** Tap something by its visible label ("5", "Pay", "Send", a name). */
    fun tapText(label: String): Boolean {
        val want = label.trim().lowercase()
        val roots = windows.mapNotNull { it.root }.ifEmpty { listOfNotNull(rootInActiveWindow) }
        var best: AccessibilityNodeInfo? = null
        var bestScore = 0
        fun visit(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 60 || n.packageName?.toString() == packageName) return
            if (n.isVisibleToUser) {
                val t = n.text?.toString()?.trim()?.lowercase().orEmpty()
                val d = n.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
                val score = when {
                    t == want || d == want -> 3
                    t.startsWith(want) || d.startsWith(want) -> 2
                    want.length > 2 && (t.contains(want) || d.contains(want)) -> 1
                    else -> 0
                }
                if (score > bestScore) { best = n; bestScore = score }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { visit(it, depth + 1) }
        }
        roots.forEach { visit(it, 0) }
        val found = best ?: return false
        var target: AccessibilityNodeInfo? = found
        while (target != null && !target.isClickable) target = target.parent
        if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        val r = Rect()
        found.getBoundsInScreen(r)
        return tap(r.exactCenterX(), r.exactCenterY())
    }

    fun confirmPayment(text: String): Boolean = bubble?.confirm(text, 4) ?: true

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
        val pkg = match.first.activityInfo.packageName
        // Already on screen: launching it again can make it close and restart, so don't.
        if (rootInActiveWindow?.packageName?.toString() == pkg)
            return "${match.second} is already open on screen. Don't open it again; just use it."
        val intent = pm.getLaunchIntentForPackage(pkg)
            ?: return "Couldn't open ${match.second}."
        // Same as tapping its icon: brings it back where you left it instead of restarting it.
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
        return "Opened ${match.second}."
    }
}
