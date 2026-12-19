package com.sky.android

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Remembers the parlay Sky suggested (with the odds and the time she saw them), re-checks the
 * odds when asked, and can keep watching them every 30 minutes, telling the user when they move.
 */
object Parlay {
    private const val SAVED = "parlay_saved"
    private const val WATCH_UNTIL = "parlay_watch_until"
    private const val LAST_CHECK = "parlay_last_check"
    private const val EVERY_MS = 30 * 60 * 1000L

    private fun now() = SimpleDateFormat("EEE h:mm a", Locale.US).format(Date())

    fun save(c: Context, legs: String): String {
        Prefs.of(c).edit().putString(SAVED, JSONObject().put("time", now())
            .put("ms", System.currentTimeMillis()).put("legs", legs).toString())
            .putString(LAST_CHECK, "").apply()
        return "Saved this parlay with the odds as of ${now()}."
    }

    fun saved(c: Context): String {
        val raw = Prefs.of(c).getString(SAVED, "").orEmpty()
        if (raw.isBlank()) return "No parlay saved yet."
        val o = JSONObject(raw)
        val last = Prefs.of(c).getString(LAST_CHECK, "").orEmpty()
        return "Saved parlay (odds as of ${o.optString("time")}):\n${o.optString("legs")}" +
            (if (last.isNotBlank()) "\n\nLatest re-check:\n$last" else "")
    }

    fun watch(c: Context, hours: Int): String {
        if (Prefs.of(c).getString(SAVED, "").isNullOrBlank()) return "Save a parlay first, then I can watch it."
        val until = System.currentTimeMillis() + hours.coerceIn(1, 24) * 3600_000L
        Prefs.of(c).edit().putLong(WATCH_UNTIL, until).apply()
        schedule(c, System.currentTimeMillis() + EVERY_MS)
        return "Watching the odds on your parlay every 30 minutes for the next ${hours.coerceIn(1, 24)} hours. " +
            "I'll tell you if anything moves."
    }

    fun stop(c: Context): String {
        Prefs.of(c).edit().putLong(WATCH_UNTIL, 0).apply()
        c.getSystemService(AlarmManager::class.java).cancel(pending(c))
        return "Stopped watching the parlay odds."
    }

    private fun pending(c: Context) = PendingIntent.getBroadcast(c, 7177,
        Intent(c, ParlayReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun schedule(c: Context, at: Long) =
        setAlarm(c.getSystemService(AlarmManager::class.java), at, pending(c))

    /** Runs every 30 minutes while watching. Returns what to tell the user, or null if nothing changed. */
    fun check(c: Context): String? {
        val p = Prefs.of(c)
        if (System.currentTimeMillis() > p.getLong(WATCH_UNTIL, 0)) return null
        schedule(c, System.currentTimeMillis() + EVERY_MS)
        val raw = p.getString(SAVED, "").orEmpty()
        if (raw.isBlank()) return null
        val o = JSONObject(raw)
        val fresh = Web.odds(c, "Current odds right now for each of these picks:\n" + o.optString("legs"))
        val verdict = compare(c, o.optString("time"), o.optString("legs"), fresh) ?: return null
        p.edit().putString(LAST_CHECK, "${now()}: $verdict").apply()
        return if (verdict.startsWith("NO CHANGE", true)) null else verdict
    }

    private fun compare(c: Context, savedAt: String, legs: String, fresh: String): String? {
        val key = Prefs.cleanKey(Prefs.of(c).getString(Prefs.KEY, "").orEmpty())
        if (key.isBlank()) return null
        val conn = URL("https://api.anthropic.com/v1/messages").openConnection() as HttpURLConnection
        return try {
            conn.requestMethod = "POST"; conn.doOutput = true
            conn.connectTimeout = 15000; conn.readTimeout = 60000
            conn.setRequestProperty("content-type", "application/json")
            conn.setRequestProperty("x-api-key", key)
            conn.setRequestProperty("anthropic-version", "2023-06-01")
            val body = JSONObject().put("model", "claude-haiku-5-5").put("max_tokens", 400)
                .put("system", "Compare a saved parlay's odds with fresh odds. If no leg moved meaningfully " +
                    "(less than about 10 cents of American odds or 3c on Polymarket) and no game started or " +
                    "had key injury news, reply exactly NO CHANGE. Otherwise reply in 1-3 short spoken " +
                    "sentences, plain text: what moved (was X at $savedAt, now Y, and where), and what to do " +
                    "(lock it in now, swap a leg, or wait).")
                .put("messages", JSONArray().put(JSONObject().put("role", "user")
                    .put("content", "Saved at $savedAt:\n$legs\n\nFresh odds now:\n$fresh")))
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            if (conn.responseCode !in 200..299) return null
            val r = JSONObject(conn.inputStream.bufferedReader().readText()).getJSONArray("content")
            (0 until r.length()).map { r.getJSONObject(it) }.filter { it.optString("type") == "text" }
                .joinToString("") { it.optString("text") }.trim().ifEmpty { null }
        } catch (_: Exception) { null } finally { conn.disconnect() }
    }
}

class ParlayReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        val done = goAsync()
        Thread {
            try {
                val msg = Parlay.check(c)
                if (msg != null) {
                    val nm = c.getSystemService(NotificationManager::class.java)
                    nm.createNotificationChannel(NotificationChannel("parlay", "Parlay odds",
                        NotificationManager.IMPORTANCE_HIGH))
                    val n = android.app.Notification.Builder(c, "parlay")
                        .setSmallIcon(R.drawable.ic_sky)
                        .setContentTitle("Your parlay odds moved")
                        .setContentText(msg)
                        .setStyle(android.app.Notification.BigTextStyle().bigText(msg))
                        .setAutoCancel(true)
                        .build()
                    try { nm.notify(7177, n) } catch (_: Exception) { }
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        SkyService.instance?.bubbleView?.announce(msg)
                    }
                }
            } finally { done.finish() }
        }.start()
    }
}
