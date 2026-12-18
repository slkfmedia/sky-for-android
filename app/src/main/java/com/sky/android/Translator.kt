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
        // "translate this page / profile / message": read the screen instead of listening.
        if (Regex("\\b(this|the|that|my|these|those|her|his|their)\\s+(page|screen|profile|post|posts|" +
                "message|messages|comment|comments|text|bio|caption|picture|photo|image|website|site|" +
                "article|menu|sign|email|chat|tweet|reply|description|review|reviews|app|document)\\b|" +
                "on (the|my) screen").containsMatchIn(t)) return null
        // "translate this text into Spanish for me" is a normal job, not listening mode.
        if (Regex("\\b(in ?to|to) (english|spanish|french|\\w+ish)\\b").containsMatchIn(t) &&
            !t.contains("listen") && !t.contains("saying") && !t.contains("conversation")) return null
        val lang = LANGS.entries.firstOrNull { Regex("\\b${it.key}\\b").containsMatchIn(t) }?.value
        return lang ?: ("auto" to "any language")  // no language named: work it out
    }

    /** Speech code for a language name such as "spanish" (from Whisper), or null. */
    fun codeFor(name: String): String? = LANGS[name.lowercase().trim()]?.first

    /** Is this a request to translate both ways (a conversation)? */
    fun twoWay(text: String): Boolean = Regex(
        "conversation|between|both ways|two.?way|back and forth|me and (him|her|them)|" +
        "(him|her|them) and me|talk(ing)? (to|with)|for (him|her|them)|so (he|she|they) can understand")
        .containsMatchIn(text.lowercase())

    /** Turn what the user said in English into natural [language] to be said out loud. */
    fun fromEnglish(c: Context, said: String, language: String): String = ask(c, said,
        "You are a live interpreter. The user just said this in English to someone who speaks " +
        "$language; the speech-to-text may have small mistakes. Translate it into short, natural, " +
        "spoken $language, fixing obvious mishearings. Output only the translation, no notes or " +
        "quotes. If it's empty or meaningless noise, output nothing at all.")

    private fun ask(c: Context, heard: String, system: String): String {
        val key = Prefs.cleanKey(Prefs.of(c).getString(Prefs.KEY, "").orEmpty())
        if (key.isBlank()) return ""
        val conn = URL("https://api.anthropic.com/v1/messages").openConnection() as HttpURLConnection
        return try {
            conn.requestMethod = "POST"; conn.doOutput = true
            conn.connectTimeout = 15000; conn.readTimeout = 30000
            conn.setRequestProperty("content-type", "application/json")
            conn.setRequestProperty("x-api-key", key)
            conn.setRequestProperty("anthropic-version", "2023-06-01")
            val body = JSONObject().put("model", "claude-haiku-5-5").put("max_tokens", 500)
                .put("system", system)
                .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", heard)))
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            if (conn.responseCode !in 200..299) return ""
            val r = JSONObject(conn.inputStream.bufferedReader().readText()).getJSONArray("content")
            (0 until r.length()).map { r.getJSONObject(it) }.filter { it.optString("type") == "text" }
                .joinToString("") { it.optString("text") }.trim()
        } catch (_: Exception) { "" } finally { conn.disconnect() }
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

/**
 * Auto-detect mode: Sky records what's said nearby herself, OpenAI's Whisper works out the
 * language and writes it down, then it's turned into English. Needs an OpenAI key.
 */
object AutoTranslator {
    private const val RATE = 16000

    fun hasKey(c: Context) = Prefs.cleanKey(Prefs.of(c).getString(Prefs.OPENAI, "").orEmpty()).isNotBlank()

    /**
     * Runs until isOn() is false. Calls heard(english, languageName) for each thing someone
     * says, and quiet() if nobody has spoken for 2 minutes.
     */
    @android.annotation.SuppressLint("MissingPermission")
    fun run(c: Context, isOn: () -> Boolean, isSpeaking: () -> Boolean,
            heard: (String, String) -> Unit, quiet: () -> Unit, failed: (String) -> Unit,
            mine: ((String) -> Unit)? = null) {
        Thread.sleep(350)                                   // let the wake-word listener let go
        val size = maxOf(android.media.AudioRecord.getMinBufferSize(RATE,
            android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT), 8192)
        val mic = try {
            android.media.AudioRecord(android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT, size)
        } catch (e: Exception) { failed("I couldn't use the microphone."); return }
        val frame = ShortArray(320)                         // 20 ms
        val pre = ArrayDeque<ShortArray>()                  // a little audio from just before speech
        val speech = java.io.ByteArrayOutputStream()
        var floor = 300.0
        var inSpeech = false
        var loudFrames = 0
        var silentFrames = 0
        var lastSpeech = System.currentTimeMillis()
        try {
            mic.startRecording()
            while (isOn()) {
                val n = mic.read(frame, 0, frame.size)
                if (n <= 0) { Thread.sleep(20); continue }
                if (isSpeaking()) {                         // never translate Sky's own voice
                    inSpeech = false; speech.reset(); pre.clear(); continue
                }
                var sum = 0.0
                for (i in 0 until n) sum += frame[i].toDouble() * frame[i]
                val rms = Math.sqrt(sum / n)
                val loud = rms > maxOf(floor * 2.8, 450.0)
                if (!loud) floor = floor * 0.98 + rms * 0.02 // learn the room's background level
                if (!inSpeech) {
                    pre.addLast(frame.copyOf(n)); if (pre.size > 15) pre.removeFirst()
                    loudFrames = if (loud) loudFrames + 1 else 0
                    if (loudFrames >= 4) {                  // ~80 ms of voice: someone's talking
                        inSpeech = true; silentFrames = 0; speech.reset()
                        pre.forEach { write(speech, it) }; pre.clear()
                    }
                    if (System.currentTimeMillis() - lastSpeech > 120_000) { quiet(); break }
                    continue
                }
                write(speech, frame.copyOf(n))
                silentFrames = if (loud) 0 else silentFrames + 1
                val secs = speech.size() / (RATE * 2.0)
                if (silentFrames >= 40 || secs >= 12) {     // 0.8 s pause, or a long stretch
                    inSpeech = false
                    lastSpeech = System.currentTimeMillis()
                    if (secs >= 0.7) {
                        val pcm = speech.toByteArray()
                        Thread {
                            val (text, lang) = transcribe(c, pcm)
                            if (text.isNotBlank() && lang.equals("english", true) && isOn()) {
                                mine?.invoke(text)          // the user talking, in a conversation
                            } else if (text.isNotBlank() && lang.isNotBlank() && isOn()) {
                                val english = Translator.toEnglish(c, text, lang.replaceFirstChar { it.uppercase() })
                                if (english.isNotBlank() && isOn()) heard(english, lang.replaceFirstChar { it.uppercase() })
                            }
                        }.start()
                    }
                    speech.reset()
                }
            }
        } catch (e: Exception) {
            failed("Auto-detect stopped: ${e.message}")
        } finally {
            try { mic.stop() } catch (_: Exception) { }
            mic.release()
        }
    }

    private fun write(out: java.io.ByteArrayOutputStream, s: ShortArray) {
        for (v in s) { out.write(v.toInt() and 0xff); out.write((v.toInt() shr 8) and 0xff) }
    }

    private fun wav(pcm: ByteArray): ByteArray {
        val b = java.nio.ByteBuffer.allocate(44 + pcm.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2)
            .putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(pcm.size).put(pcm)
        return b.array()
    }

    /** Whisper: (what was said, in its own language) and the language's name. */
    private fun transcribe(c: Context, pcm: ByteArray): Pair<String, String> {
        val key = Prefs.cleanKey(Prefs.of(c).getString(Prefs.OPENAI, "").orEmpty())
        val boundary = "sky" + System.nanoTime()
        val conn = URL("https://api.openai.com/v1/audio/transcriptions").openConnection() as HttpURLConnection
        return try {
            conn.requestMethod = "POST"; conn.doOutput = true
            conn.connectTimeout = 15000; conn.readTimeout = 30000
            conn.setRequestProperty("Authorization", "Bearer $key")
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            conn.outputStream.use { o ->
                fun field(name: String, value: String) = o.write(("--$boundary\r\nContent-Disposition: form-data; " +
                    "name=\"$name\"\r\n\r\n$value\r\n").toByteArray())
                field("model", "whisper-1")
                field("response_format", "verbose_json")
                o.write(("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.wav\"\r\n" +
                    "Content-Type: audio/wav\r\n\r\n").toByteArray())
                o.write(wav(pcm))
                o.write("\r\n--$boundary--\r\n".toByteArray())
            }
            if (conn.responseCode !in 200..299) return "" to ""
            val j = JSONObject(conn.inputStream.bufferedReader().readText())
            val segs = j.optJSONArray("segments")
            // Drop the bits Whisper makes up from background noise.
            val text = if (segs == null) j.optString("text") else (0 until segs.length())
                .map { segs.getJSONObject(it) }
                .filter { it.optDouble("no_speech_prob", 0.0) < 0.6 && it.optDouble("avg_logprob", 0.0) > -1.0 }
                .joinToString(" ") { it.optString("text").trim() }
            text.trim() to j.optString("language")
        } catch (_: Exception) { "" to "" } finally { conn.disconnect() }
    }
}
