package com.sky.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Who to watch for, and what to do when they message. */
object Watch {
    data class Rule(val who: String, val app: String, val action: String, val style: String)

    fun rules(c: Context): List<Rule> = try {
        val a = JSONArray(Prefs.of(c).getString(Prefs.WATCH, "[]"))
        (0 until a.length()).map {
            val o = a.getJSONObject(it)
            Rule(o.getString("who"), o.optString("app"), o.optString("action", "read"), o.optString("style"))
        }
    } catch (_: Exception) { emptyList() }

    private fun store(c: Context, list: List<Rule>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("who", it.who).put("app", it.app).put("action", it.action).put("style", it.style)) }
        Prefs.of(c).edit().putString(Prefs.WATCH, a.toString()).apply()
    }

    fun add(c: Context, r: Rule): String {
        store(c, rules(c).filterNot { it.who.equals(r.who, true) && it.app.equals(r.app, true) } + r)
        val what = when (r.action) {
            "reply" -> "reply to them for you"
            "notify" -> "let you know"
            "calendar" -> "put any dates and schedules in your calendar"
            else -> "read them out to you"
        }
        return "Okay: when ${r.who} messages" + (if (r.app.isNotBlank()) " on ${r.app}" else "") + ", I'll $what." +
            if (!allowed(c)) " (First allow message watching in the Sky app.)" else ""
    }

    fun remove(c: Context, who: String): String {
        val before = rules(c)
        val after = before.filterNot { it.who.contains(who, true) }
        store(c, after)
        return "Stopped watching ${before.size - after.size} rule(s)."
    }

    fun allowed(c: Context): Boolean {
        val s = android.provider.Settings.Secure.getString(c.contentResolver, "enabled_notification_listeners") ?: ""
        return s.contains(c.packageName)
    }

    /** One quick question to Claude, no tools. */
    fun ask(c: Context, system: String, prompt: String): String? {
        val key = Prefs.cleanKey(Prefs.of(c).getString(Prefs.KEY, "").orEmpty())
        if (key.isBlank()) return null
        val conn = URL("https://api.anthropic.com/v1/messages").openConnection() as HttpURLConnection
        return try {
            conn.requestMethod = "POST"; conn.doOutput = true
            conn.connectTimeout = 20000; conn.readTimeout = 60000
            conn.setRequestProperty("content-type", "application/json")
            conn.setRequestProperty("x-api-key", key)
            conn.setRequestProperty("anthropic-version", "2023-06-01")
            val body = JSONObject().put("model", "claude-haiku-5-5").put("max_tokens", 600).put("system", system)
                .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            if (conn.responseCode !in 200..299) return null
            val r = JSONObject(conn.inputStream.bufferedReader().readText()).getJSONArray("content")
            (0 until r.length()).map { r.getJSONObject(it) }.filter { it.optString("type") == "text" }
                .joinToString("") { it.optString("text") }.trim()
        } catch (_: Exception) { null } finally { conn.disconnect() }
    }
}

/** Looks things up on the web (game unlock costs, restaurant menus, prices, facts). */
object Web {
    /** Current betting odds from several sportsbooks plus Polymarket, for building parlays. */
    fun odds(c: Context, question: String): String = lookUp(c, question,
        "You are a sports odds researcher. Today is ${java.time.LocalDate.now()}. Search the web for " +
        "the CURRENT lines for what's asked: moneyline, spread and total where relevant, from as many " +
        "books as you can find (DraftKings, FanDuel, BetMGM, Caesars, ESPN Bet, Fanatics, bet365, " +
        "odds comparison sites) and the Polymarket price in cents if listed. For each game give: " +
        "teams, start time, each book's American odds, the BEST available price per side and where, " +
        "and any key injury news. Say when lines couldn't be found. Plain text, compact, no tables.",
        model = "claude-sonnet-5-5", maxTokens = 2500, maxUses = 10)

    fun lookUp(c: Context, question: String, system: String? = null, model: String = "claude-haiku-5-5",
               maxTokens: Int = 1200, maxUses: Int = 5): String {
        val key = Prefs.cleanKey(Prefs.of(c).getString(Prefs.KEY, "").orEmpty())
        if (key.isBlank()) return "No API key."
        val conn = URL("https://api.anthropic.com/v1/messages").openConnection() as HttpURLConnection
        return try {
            conn.requestMethod = "POST"; conn.doOutput = true
            conn.connectTimeout = 20000; conn.readTimeout = 180000
            conn.setRequestProperty("content-type", "application/json")
            conn.setRequestProperty("x-api-key", key)
            conn.setRequestProperty("anthropic-version", "2023-06-01")
            val body = JSONObject().put("model", model).put("max_tokens", maxTokens)
                .put("system", system ?: ("Search the web and answer precisely with exact numbers, names and " +
                    "costs. Be brief: a few sentences or a short list. Today is ${java.time.LocalDate.now()}."))
                .put("tools", JSONArray().put(JSONObject().put("type", "web_search_20250305")
                    .put("name", "web_search").put("max_uses", maxUses)))
                .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", question)))
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            val txt = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.readText().orEmpty()
            if (code !in 200..299) {
                val msg = try { JSONObject(txt).getJSONObject("error").optString("message") } catch (_: Exception) { "" }
                return if (msg.contains("not enabled", true))
                    "Web search is turned off for this Anthropic account. Turn it on in the console under Settings > Capabilities (or Privacy)."
                else "The web lookup failed ($code). $msg".trim()
            }
            val r = JSONObject(txt).getJSONArray("content")
            (0 until r.length()).map { r.getJSONObject(it) }.filter { it.optString("type") == "text" }
                .joinToString("") { it.optString("text") }.trim().ifEmpty { "I couldn't find an answer." }
        } catch (e: Exception) { "The web lookup failed: ${e.message}" } finally { conn.disconnect() }
    }
}

/**
 * Sees incoming notifications (texts, Linky, Discord...). Android only lets it run after you
 * turn on "Notification access" for Sky. Nothing is sent anywhere unless a rule matches.
 */
class NotifWatcher : NotificationListenerService() {

    private val recent = LinkedHashMap<String, Long>()

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName || sbn.isOngoing) return
        val rules = Watch.rules(this)
        if (rules.isEmpty()) return
        val ex = sbn.notification.extras
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: return
        val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim() ?: return
        if (text.isEmpty()) return
        val app = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        } catch (_: Exception) { sbn.packageName }
        val rule = rules.firstOrNull { r ->
            title.contains(r.who, true) &&
                (r.app.isBlank() || app.contains(r.app, true) || sbn.packageName.contains(r.app, true))
        } ?: return

        // Messaging apps re-post the same notification; handle each message once.
        val sig = "${sbn.packageName}|$title|$text"
        val now = System.currentTimeMillis()
        recent.entries.removeAll { now - it.value > 10 * 60_000 }
        if (recent.containsKey(sig)) return
        recent[sig] = now

        val bubble = SkyService.instance?.bubbleView
        when (rule.action) {
            "notify" -> {
                alert("$title messaged you on $app", text)
                bubble?.announce("$title messaged you on $app.")
            }
            "reply" -> Thread {
                val reply = Watch.ask(this,
                    "You write text replies for the user, as if he typed them himself to $title. " +
                        "Casual, warm, short, natural texting style, no signatures, no quotes. " +
                        (if (rule.style.isNotBlank()) "How he wants it: ${rule.style}. " else "") +
                        "Reply with only the message text.",
                    "$title just texted: \"$text\"") ?: return@Thread
                val sent = sendReply(sbn.notification, reply)
                alert(if (sent) "Replied to $title" else "Couldn't reply to $title in $app", reply)
                if (sent) bubble?.announce("$title said: $text. I replied: $reply")
            }.start()
            "calendar" -> Thread {
                val zone = java.time.ZoneId.systemDefault()
                val json = Watch.ask(this,
                    "Pull any events, schedules, practices, programs or appointments out of this message. " +
                        "Today is ${java.time.LocalDate.now()} (${java.time.LocalDate.now().dayOfWeek}). " +
                        "Return ONLY a JSON array like [{\"title\":\"...\",\"start\":\"2026-12-17T15:00\",\"end\":\"2026-12-17T16:00\",\"location\":\"...\"}]. " +
                        "Return [] if there are none.",
                    "From $title: \"$text\"") ?: return@Thread
                val events = try { JSONArray(json.substring(json.indexOf('['), json.lastIndexOf(']') + 1)) }
                             catch (_: Exception) { JSONArray() }
                val added = mutableListOf<String>()
                for (i in 0 until events.length()) {
                    val e = events.getJSONObject(i)
                    val svc = SkyService.instance ?: break
                    val t = "${e.optString("title")} ($title)"
                    val r = svc.addEvent(t, e.optString("start"), e.optString("end").ifBlank { null },
                        e.optString("location").ifBlank { null }, "From $title: $text")
                    if (r.startsWith("Added")) {
                        added += r.removePrefix("Added ").trimEnd('.')
                        try {
                            val at = java.time.LocalDateTime.parse(e.optString("start")).atZone(zone).toInstant().toEpochMilli()
                            Reminders.add(this, t, at, 30, "none")
                        } catch (_: Exception) { }
                    }
                }
                if (added.isNotEmpty()) {
                    alert("Added to your calendar from $title", added.joinToString("\n"))
                    bubble?.announce("From $title's message, I added " + added.joinToString(" and ") + " to your calendar.")
                }
            }.start()
            else -> bubble?.announce("$title says: $text")
        }
    }

    /** Reply through the notification's own reply box, the same as replying from the shade. */
    private fun sendReply(n: Notification, msg: String): Boolean {
        val actions = (n.actions?.toList() ?: emptyList()) + Notification.WearableExtender(n).actions
        val act = actions.firstOrNull { !it.remoteInputs.isNullOrEmpty() } ?: return false
        return try {
            val intent = Intent()
            val bundle = Bundle()
            act.remoteInputs.forEach { bundle.putCharSequence(it.resultKey, msg) }
            RemoteInput.addResultsToIntent(act.remoteInputs, intent, bundle)
            act.actionIntent.send(this, 0, intent)
            true
        } catch (_: Exception) { false }
    }

    private fun alert(title: String, text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("watch", "Messages Sky is watching",
            NotificationManager.IMPORTANCE_HIGH))
        val n = Notification.Builder(this, "watch")
            .setSmallIcon(R.drawable.ic_sky)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .build()
        try { nm.notify((System.currentTimeMillis() % 100000).toInt(), n) } catch (_: Exception) { }
    }
}
