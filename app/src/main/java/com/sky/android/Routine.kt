package com.sky.android

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** The morning routine: a list Sky reads out (and shows) at a set time every day. */
object Routine {
    const val DEFAULT_ITEMS = "Get up\nGet dressed\nTake a shower\nEat breakfast\nGrab your badge\nGrab your keys"
    const val DEFAULT_TIME = "07:00"

    fun time(c: Context) = Prefs.of(c).getString(Prefs.ROUTINE_TIME, DEFAULT_TIME) ?: DEFAULT_TIME
    fun baseItems(c: Context) = (Prefs.of(c).getString(Prefs.ROUTINE_ITEMS, DEFAULT_ITEMS) ?: DEFAULT_ITEMS)
        .lines().map { it.trim().trimStart('-', '\u2022', ' ') }.filter { it.isNotEmpty() }

    /** Today's list: the usual steps plus anything added just for today. */
    fun items(c: Context): List<String> {
        val today = LocalDate.now().toString()
        return baseItems(c) + extras(c).filter { it.first == today }.map { it.second }
    }

    fun weekdaysOnly(c: Context) = Prefs.of(c).getString(Prefs.ROUTINE_DAYS, "weekdays") == "weekdays"

    private fun extras(c: Context): List<Pair<String, String>> = try {
        val a = org.json.JSONArray(Prefs.of(c).getString(Prefs.ROUTINE_EXTRA, "[]"))
        (0 until a.length()).map { a.getJSONObject(it).let { o -> o.getString("d") to o.getString("i") } }
    } catch (_: Exception) { emptyList() }

    /** Add a step for one day only, e.g. "bring my laptop" tomorrow. */
    fun addExtra(c: Context, date: LocalDate, item: String) {
        val keep = extras(c).filter { !LocalDate.parse(it.first).isBefore(LocalDate.now()) } + (date.toString() to item)
        val a = org.json.JSONArray()
        keep.forEach { a.put(org.json.JSONObject().put("d", it.first).put("i", it.second)) }
        Prefs.of(c).edit().putString(Prefs.ROUTINE_EXTRA, a.toString()).apply()
    }
    fun enabled(c: Context) = Prefs.of(c).getBoolean(Prefs.ROUTINE_ON, true)

    fun spoken(c: Context): String {
        val list = items(c)
        if (list.isEmpty()) return "You don't have a morning routine set yet."
        return "Good morning! Here's your routine: " + list.joinToString(", ") +
            ". Don't forget your badge and keys!".takeIf { list.none { it.contains("badge", true) } }.orEmpty()
    }

    fun save(c: Context, time: String?, items: List<String>?, days: String? = null) {
        val e = Prefs.of(c).edit()
        days?.let { e.putString(Prefs.ROUTINE_DAYS, if (it.contains("week")) "weekdays" else "every day") }
        time?.let { e.putString(Prefs.ROUTINE_TIME, it) }
        items?.let { e.putString(Prefs.ROUTINE_ITEMS, it.joinToString("\n")) }
        e.putBoolean(Prefs.ROUTINE_ON, true).apply()
        schedule(c)
    }

    /** Set the alarm for the next time the routine is due (today if it hasn't passed, else tomorrow). */
    fun schedule(c: Context) {
        val am = c.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(c, 7, Intent(c, RoutineReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        am.cancel(pi)
        if (!enabled(c)) return
        val t = try { LocalTime.parse(time(c)) } catch (_: Exception) { LocalTime.of(7, 0) }
        val zone = ZoneId.systemDefault()
        var at = LocalDate.now().atTime(t).atZone(zone)
        if (!at.isAfter(java.time.ZonedDateTime.now())) at = at.plusDays(1)
        if (weekdaysOnly(c)) while (at.dayOfWeek.value >= 6) at = at.plusDays(1)   // skip Sat/Sun
        setAlarm(am, at.toInstant().toEpochMilli(), pi)
    }
}

class RoutineReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            Routine.schedule(c)
            Reminders.scheduleAll(c)
            return
        }
        // A notification with the checklist, in case the phone is on silent or you're away from it.
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("routine", "Morning routine",
            NotificationManager.IMPORTANCE_HIGH))
        val list = Routine.items(c)
        val n = android.app.Notification.Builder(c, "routine")
            .setSmallIcon(R.drawable.ic_sky)
            .setContentTitle("Good morning! Your routine")
            .setContentText(list.joinToString(" \u2022 "))
            .setStyle(android.app.Notification.BigTextStyle().bigText(list.joinToString("\n") { "\u2610 $it" }))
            .setAutoCancel(true)
            .build()
        try { nm.notify(42, n) } catch (_: Exception) { }
        // And read it out loud.
        SkyService.instance?.bubbleView?.sayRoutine()
        Routine.schedule(c)                       // set up tomorrow's
    }
}


/** One-off or repeating reminders, e.g. "you're streaming at 7" with a 15-minute heads-up. */
object Reminders {
    private fun load(c: Context): org.json.JSONArray = try {
        org.json.JSONArray(Prefs.of(c).getString(Prefs.REMINDERS, "[]"))
    } catch (_: Exception) { org.json.JSONArray() }

    private fun store(c: Context, a: org.json.JSONArray) =
        Prefs.of(c).edit().putString(Prefs.REMINDERS, a.toString()).apply()

    private fun pending(c: Context, id: Int) = PendingIntent.getBroadcast(c, 1000 + id,
        Intent(c, ReminderReceiver::class.java).putExtra("id", id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private val fmt = java.time.format.DateTimeFormatter.ofPattern("EEE MMM d 'at' h:mm a")

    fun add(c: Context, text: String, atMs: Long, before: Int, repeat: String): String {
        val a = load(c)
        val id = (System.currentTimeMillis() / 1000 % 100000).toInt()
        a.put(org.json.JSONObject().put("id", id).put("text", text).put("at", atMs)
            .put("before", before).put("repeat", repeat))
        store(c, a)
        scheduleAll(c)
        val whenText = fmt.format(java.time.Instant.ofEpochMilli(atMs).atZone(ZoneId.systemDefault()))
        return "Reminder set: $text, $whenText" + (if (before > 0) " (heads-up $before minutes before)" else "") +
            (if (repeat != "none") ", repeating $repeat" else "") + "."
    }

    fun list(c: Context): String {
        val a = load(c)
        if (a.length() == 0) return "No reminders."
        return (0 until a.length()).joinToString("\n") {
            val o = a.getJSONObject(it)
            "- " + o.getString("text") + ", " +
                fmt.format(java.time.Instant.ofEpochMilli(o.getLong("at")).atZone(ZoneId.systemDefault())) +
                (if (o.optString("repeat", "none") != "none") " (" + o.getString("repeat") + ")" else "")
        }
    }

    fun cancel(c: Context, words: String): String {
        val a = load(c)
        val keep = org.json.JSONArray()
        var n = 0
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            if (o.getString("text").contains(words, true)) {
                c.getSystemService(AlarmManager::class.java).cancel(pending(c, o.getInt("id"))); n++
            } else keep.put(o)
        }
        store(c, keep)
        return "Cancelled $n reminder(s)."
    }

    fun scheduleAll(c: Context) {
        val am = c.getSystemService(AlarmManager::class.java)
        val a = load(c)
        val now = System.currentTimeMillis()
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            val fire = o.getLong("at") - o.optInt("before", 0) * 60_000L
            if (fire > now) setAlarm(am, fire, pending(c, o.getInt("id")))
        }
    }

    /** Called when a reminder goes off: returns what to say, and moves repeating ones forward. */
    fun fire(c: Context, id: Int): String? {
        val a = load(c)
        val keep = org.json.JSONArray()
        var say: String? = null
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            if (o.getInt("id") != id) { keep.put(o); continue }
            val at = java.time.Instant.ofEpochMilli(o.getLong("at")).atZone(ZoneId.systemDefault())
            val before = o.optInt("before", 0)
            say = if (before > 0) "Heads up: " + o.getString("text") + " in $before minutes, at " +
                java.time.format.DateTimeFormatter.ofPattern("h:mm a").format(at) + "."
                else "Reminder: " + o.getString("text") + "."
            var next = when (o.optString("repeat", "none")) {
                "daily" -> at.plusDays(1)
                "weekly" -> at.plusWeeks(1)
                "weekdays" -> at.plusDays(1).let { d -> var x = d; while (x.dayOfWeek.value >= 6) x = x.plusDays(1); x }
                else -> null
            }
            if (next != null) keep.put(o.put("at", next.toInstant().toEpochMilli()))
        }
        store(c, keep)
        scheduleAll(c)
        return say
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        val text = Reminders.fire(c, intent.getIntExtra("id", -1)) ?: return
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("reminders", "Reminders",
            NotificationManager.IMPORTANCE_HIGH))
        val n = android.app.Notification.Builder(c, "reminders")
            .setSmallIcon(R.drawable.ic_sky)
            .setContentTitle("Sky reminder")
            .setContentText(text)
            .setAutoCancel(true)
            .build()
        try { nm.notify((System.currentTimeMillis() % 100000).toInt(), n) } catch (_: Exception) { }
        SkyService.instance?.bubbleView?.announce(text)
    }
}


/** Fire at the exact minute, even when the phone is asleep (falls back to "close to" if not allowed). */
fun setAlarm(am: AlarmManager, atMs: Long, pi: PendingIntent) {
    try {
        if (android.os.Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi)
            return
        }
    } catch (_: SecurityException) { }
    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi)
}
