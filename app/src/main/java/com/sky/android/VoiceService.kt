package com.sky.android

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream
import kotlin.math.max

private const val MODEL_NAME = "vosk-model-small-en-us-0.15"
private const val MODEL_URL = "https://alphacephei.com/vosk/models/$MODEL_NAME.zip"
private val WAKE = setOf("sky", "skye", "skies", "ski", "sky's", "skype")

/**
 * Listens for "Sky" all the time, right on the phone (nothing leaves the phone until
 * you say "Sky"), then hears what you want and hands it to the bubble.
 */
class VoiceService : Service() {

    companion object {
        @Volatile var instance: VoiceService? = null
            private set

        fun start(ctx: Context) {
            if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED) return
            try {
                ctx.startForegroundService(Intent(ctx, VoiceService::class.java))
            } catch (_: Exception) { }
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, VoiceService::class.java))
        }
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    @Volatile var listening = false
        private set
    @Volatile private var listenUntil = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) {
            running = true
            Thread { loop() }.start()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        instance = null
        super.onDestroy()
    }

    private fun bubble(): Bubble? = SkyService.instance?.bubbleView

    /** Tapping the bubble: skip the wake word and listen right away. */
    fun listenNow() {
        listening = true
        listenUntil = System.currentTimeMillis() + 10_000
        main.post { bubble()?.voiceStatus("Listening…") }
    }

    fun cancelListening() {
        listening = false
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("sky", "Sky listening", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "sky")
            .setSmallIcon(R.drawable.ic_sky)
            .setContentTitle("Sky is listening")
            .setContentText("Say “Sky” and what you need.")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    private fun note(text: String) {
        main.post { bubble()?.voiceStatus(text) }
    }

    private fun loadModel(): Model {
        val dir = File(filesDir, MODEL_NAME)
        if (!File(dir, "conf").exists()) {
            note("Setting up voice (one time, about a minute)…")
            val zip = File(cacheDir, "voice.zip")
            val conn = URL(MODEL_URL).openConnection() as HttpURLConnection
            conn.connectTimeout = 20000
            conn.readTimeout = 60000
            conn.inputStream.use { input -> zip.outputStream().use { input.copyTo(it) } }
            conn.disconnect()
            val root = filesDir.canonicalPath
            ZipInputStream(zip.inputStream()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val out = File(filesDir, e.name)
                    if (!out.canonicalPath.startsWith(root)) continue
                    if (e.isDirectory) out.mkdirs()
                    else {
                        out.parentFile?.mkdirs()
                        out.outputStream().use { z.copyTo(it) }
                    }
                }
            }
            zip.delete()
            main.post { bubble()?.voiceIdle() }
        }
        return Model(dir.absolutePath)
    }

    @SuppressLint("MissingPermission")
    private fun loop() {
        val model = try {
            loadModel()
        } catch (e: Exception) {
            note("Voice setup failed. Check your internet and reopen the Sky app.")
            running = false
            stopSelf()
            return
        }
        val rate = 16000
        val size = max(AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT), 8192)
        val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size)
        val rec = Recognizer(model, rate.toFloat())
        val buf = ShortArray(2048)
        try {
            mic.startRecording()
            while (running) {
                val n = mic.read(buf, 0, buf.size)
                if (n <= 0) continue
                val b = bubble()
                if (b == null || b.speaking) {       // don't hear Sky's own voice
                    rec.reset()
                    continue
                }
                if (listening && System.currentTimeMillis() > listenUntil) {
                    listening = false
                    main.post { b.voiceIdle() }
                }
                if (rec.acceptWaveForm(buf, n)) {
                    val text = JSONObject(rec.result).optString("text")
                    if (text.isNotBlank()) handle(text, b)
                } else if (listening) {
                    val partial = JSONObject(rec.partialResult).optString("partial")
                    if (partial.isNotBlank()) {
                        listenUntil = System.currentTimeMillis() + 10_000
                        main.post { b.voiceStatus(partial) }
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            try { mic.stop() } catch (_: Exception) { }
            mic.release()
            rec.close()
            model.close()
        }
    }

    private fun handle(text: String, b: Bubble) {
        val words = text.lowercase().split(" ").filter { it.isNotBlank() }
        val at = words.indexOfFirst { it in WAKE }
        if (b.busy) {                              // while working, only "Sky stop"
            if (at >= 0 && words.any { it == "stop" || it == "cancel" }) main.post { b.stopTask() }
            return
        }
        val command = when {
            listening -> (if (at >= 0) words.drop(at + 1) else words).joinToString(" ")
            at >= 0 -> {
                val rest = words.drop(at + 1)
                if (rest.size < 2) {
                    listenNow()                    // just "Sky": wait for the request
                    return
                }
                rest.joinToString(" ")
            }
            else -> return
        }
        listening = false
        if (command.isNotBlank()) main.post { b.submitVoice(command) }
        else main.post { b.voiceIdle() }
    }
}
