package com.sky.android

import android.util.Base64
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

private const val SERVER = "https://ntfy.sh"   // relay; messages are end-to-end encrypted

/**
 * Passes tasks between Sky on the phone and Sky on the PC. Everything is encrypted
 * with the link code shown on the PC, so the relay only ever sees scrambled text.
 */
class Link(
    code: String,
    me: String,
    other: String,
    private val onTask: (id: String, text: String) -> Unit,
) {
    private val key: SecretKeySpec
    private val inbox: String
    private val outbox: String
    private val pending = ConcurrentHashMap<String, Slot>()
    @Volatile private var running = true

    private class Slot {
        val latch = CountDownLatch(1)
        @Volatile var text: String? = null
    }

    init {
        val c = code.uppercase().replace(Regex("[^A-Z0-9]"), "")
        key = SecretKeySpec(sha("sky-key:$c"), "AES")
        val base = "sky-" + sha("sky-topic:$c").joinToString("") { "%02x".format(it) }.take(28)
        inbox = "$base-to-$me"
        outbox = "$base-to-$other"
        Thread { listen() }.start()
    }

    fun stop() {
        running = false
    }

    private fun sha(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray())

    private fun now() = System.currentTimeMillis() / 1000.0

    private fun seal(o: JSONObject): String {
        val nonce = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce))
        return Base64.encodeToString(nonce + c.doFinal(o.toString().toByteArray()), Base64.NO_WRAP)
    }

    private fun unseal(s: String): JSONObject {
        val raw = Base64.decode(s, Base64.DEFAULT)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, raw, 0, 12))
        return JSONObject(String(c.doFinal(raw, 12, raw.size - 12)))
    }

    private fun post(o: JSONObject) {
        val conn = URL("$SERVER/$outbox").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            conn.outputStream.use { it.write(seal(o).toByteArray()) }
            conn.responseCode
        } finally {
            conn.disconnect()
        }
    }

    private fun listen() {
        var since: String? = null
        while (running) {
            var conn: HttpURLConnection? = null
            var reader: BufferedReader? = null
            try {
                val url = "$SERVER/$inbox/json" + (since?.let { "?since=$it" } ?: "")
                conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 15000
                conn.readTimeout = 120000
                reader = conn.inputStream.bufferedReader()
                while (running) {
                    val line = reader.readLine() ?: break
                    val ev = JSONObject(line)
                    if (ev.optString("event") != "message") continue
                    since = ev.optString("id")
                    val msg = try { unseal(ev.optString("message")) } catch (e: Exception) { continue }
                    if (now() - msg.optDouble("t", 0.0) > 600) continue
                    when (msg.optString("kind")) {
                        "task" -> onTask(msg.optString("id"), msg.optString("text"))
                        "result" -> pending[msg.optString("id")]?.let {
                            it.text = msg.optString("text")
                            it.latch.countDown()
                        }
                    }
                }
            } catch (e: Exception) {
                if (running) Thread.sleep(5000)
            } finally {
                try { reader?.close() } catch (_: Exception) { }
                conn?.disconnect()
            }
        }
    }

    /** Ask the other device to do something and wait (up to 5 minutes) for its answer. */
    fun ask(task: String, stopped: () -> Boolean): String? {
        val id = UUID.randomUUID().toString().replace("-", "").take(12)
        val slot = Slot()
        pending[id] = slot
        try {
            post(JSONObject().put("kind", "task").put("id", id).put("text", task).put("t", now()))
            val end = System.currentTimeMillis() + 300_000
            while (System.currentTimeMillis() < end) {
                if (slot.latch.await(1, TimeUnit.SECONDS)) return slot.text
                if (stopped()) return "Stopped."
            }
            return null
        } catch (e: Exception) {
            return null
        } finally {
            pending.remove(id)
        }
    }

    fun reply(id: String, text: String) {
        Thread {
            try {
                post(JSONObject().put("kind", "result").put("id", id)
                    .put("text", text.take(2500)).put("t", now()))
            } catch (_: Exception) { }
        }.start()
    }
}
