package com.sky.android

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * "Sky, translate" / "Sky, translate French": Sky listens to the people around you in that
 * language and tells you in English what they're saying, until you tap her to stop.
 */
object Translator {
    /** Spoken name -> (speech recognizer language code, display name). */
    private val LANGS = linkedMapOf(
        "spanish" to ("es-MX" to "Spanish"), "french" to ("fr-FR" to "French"),
        "portuguese" to ("pt-BR" to "Portuguese"), "brazilian" to ("pt-BR" to "Portuguese"),
        "mandarin" to ("cmn-Hans-CN" to "Mandarin"), "chinese" to ("cmn-Hans-CN" to "Mandarin"),
        "cantonese" to ("yue-Hant-HK" to "Cantonese"), "arabic" to ("ar-SA" to "Arabic"),
        "vietnamese" to ("vi-VN" to "Vietnamese"), "korean" to ("ko-KR" to "Korean"),
        "japanese" to ("ja-JP" to "Japanese"), "german" to ("de-DE" to "German"),
        "italian" to ("it-IT" to "Italian"), "hindi" to ("hi-IN" to "Hindi"),
        "russian" to ("ru-RU" to "Russian"), "tagalog" to ("fil-PH" to "Tagalog"),
        "filipino" to ("fil-PH" to "Tagalog"), "polish" to ("pl-PL" to "Polish"),
        "ukrainian" to ("uk-UA" to "Ukrainian"), "urdu" to ("ur-PK" to "Urdu"),
        "turkish" to ("tr-TR" to "Turkish"), "greek" to ("el-GR" to "Greek"),
        "punjabi" to ("pa-IN" to "Punjabi"), "gujarati" to ("gu-IN" to "Gujarati"),
        "bengali" to ("bn-IN" to "Bengali"), "farsi" to ("fa-IR" to "Farsi"),
        "persian" to ("fa-IR" to "Farsi"), "hebrew" to ("he-IL" to "Hebrew"),
        "thai" to ("th-TH" to "Thai"), "dutch" to ("nl-NL" to "Dutch"),
        "somali" to ("so-SO" to "Somali"), "swahili" to ("sw-KE" to "Swahili"),
        "haitian" to ("ht-HT" to "Haitian Creole"), "creole" to ("ht-HT" to "Haitian Creole"),
        "amharic" to ("am-ET" to "Amharic"), "romanian" to ("ro-RO" to "Romanian"),
        "indonesian" to ("id-ID" to "Indonesian"), "malay" to ("ms-MY" to "Malay"),
    )

    /** Is this a request to start translating? Returns (language code, name) or null. */
    fun parse(text: String): Pair<String, String>? {
        val t = text.lowercase().trim().trimEnd('.', '!', '?')
        val asks = Regex("\\btranslat(e|or|ing)\\b").containsMatchIn(t) ||
            Regex("what (are|is) (they|he|she|that person|these people|those people) saying").containsMatchIn(t)
        if (!asks) return null
        // "translate this text into Spanish for me" is a normal job, not listening mode.
        if (Regex("\\b(in ?to|to) (english|spanish|french|\\w+ish)\\b").containsMatchIn(t) &&
            !t.contains("listen") && !t.contains("saying") && !t.contains("conversation")) return null
        val lang = LANGS.entries.firstOrNull { Regex("\\b${it.key}\\b").containsMatchIn(t) }?.value
        return lang ?: ("es-MX" to "Spanish")      // no language named: Spanish is the most common
    }

    /** Turn what was overheard into natural English. Empty string = nothing worth saying. */
    fun toEnglish(c: Context, heard: String, language: String): String {
        val key = Prefs.cleanKey(Prefs.of(c).getString(Prefs.KEY, "").orEmpty())
        if (key.isBlank()) return "Open the Sky app and paste your API key first."
        val conn = URL("https://api.anthropic.com/v1/messages").openConnection() as HttpURLConnection
        return try {
            conn.requestMethod = "POST"; conn.doOutput = true
            conn.connectTimeout = 15000; conn.readTimeout = 30000
            conn.setRequestProperty("content-type", "application/json")
            conn.setRequestProperty("x-api-key", key)
            conn.setRequestProperty("anthropic-version", "2023-06-01")
            val body = JSONObject().put("model", "claude-haiku-5-5").put("max_tokens", 500)
                .put("system", "You are a live interpreter. The user is overhearing people speak " +
                    "$language near them; the speech-to-text may have small mistakes. Translate it " +
                    "into short, natural, everyday English, fixing obvious mishearings. Output only " +
                    "the translation, no notes or quotes. If it's empty, already English, or " +
                    "meaningless noise, output nothing at all.")
                .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", heard)))
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            if (conn.responseCode !in 200..299) return ""
            val r = JSONObject(conn.inputStream.bufferedReader().readText()).getJSONArray("content")
            (0 until r.length()).map { r.getJSONObject(it) }.filter { it.optString("type") == "text" }
                .joinToString("") { it.optString("text") }.trim()
        } catch (_: Exception) { "" } finally { conn.disconnect() }
    }
}
