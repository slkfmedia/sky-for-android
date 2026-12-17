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
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.NoiseSuppressor
import android.speech.SpeechRecognizer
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
private val OFF = listOf("turn off", "go to sleep", "shut off", "stop listening")
private val ON = listOf("turn on", "wake up", "start listening")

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
    /** What the listener is doing right now, shown in the Sky app. */
    @Volatile var state = "Starting…"
        private set
    @Volatile var listening = false
        private set
    private val heard = StringBuilder()
    @Volatile private var listenStart = 0L
    @Volatile private var lastSpeech = 0L
    @Volatile private var talkingNow = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    private var wake: android.os.PowerManager.WakeLock? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (wake == null) {
            // keeps "Sky" listening while the screen is off
            wake = getSystemService(android.os.PowerManager::class.java)
                .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "sky:listening")
                .apply { setReferenceCounted(false); acquire() }
        }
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
        try { wake?.release() } catch (_: Exception) { }
        wake = null
        super.onDestroy()
    }

    private fun bubble(): Bubble? = SkyService.instance?.bubbleView

    /** Tapping the bubble: skip the wake word and listen right away. */
    fun listenNow(startWith: String = "") {
        synchronized(heard) {
            heard.setLength(0)
            heard.append(startWith)
        }
        listenStart = System.currentTimeMillis()
        lastSpeech = if (startWith.isNotBlank()) listenStart else 0L
        talkingNow = false
        listening = true
        main.post { bubble()?.voiceStatus(if (startWith.isBlank()) "Listening…" else startWith) }
    }

    fun cancelListening() {
        listening = false
    }

    private val useGoogle by lazy { SpeechRecognizer.isRecognitionAvailable(this) }
    @Volatile private var handingOff = false

    /** Free the mic and let Google's more accurate recognizer hear the request. */
    fun handoff() {
        if (handingOff) return
        handingOff = true
        listening = false
        main.postDelayed({
            val ok = bubble()?.listenWithGoogle() ?: false
            if (!ok) {
                handingOff = false
                listenNow()
            }
        }, 250)
    }

    fun handoffDone() {
        handingOff = false
    }

    /** Keep the wake-word listener off the mic (translator mode is using it). */
    fun holdMic() {
        handingOff = true
        listening = false
    }

    /** Decide whether you've finished talking (runs on every bit of audio). */
    private fun checkDone(b: Bubble) {
        if (!listening) return
        val now = System.currentTimeMillis()
        val text = synchronized(heard) { heard.toString().trim() }
        when {
            // Nothing said at all after "Sky"
            text.isEmpty() && lastSpeech == 0L && now - listenStart > 8_000 -> {
                listening = false
                main.post { b.voiceIdle() }
            }
            // You said something, then stayed quiet for ~1.8 seconds: that's the request
            text.isNotEmpty() && !talkingNow && lastSpeech > 0 && now - lastSpeech > 1_800 -> finish(b)
            // Safety limit for very long requests
            now - listenStart > 30_000 -> finish(b)
        }
    }

    private fun finish(b: Bubble) {
        listening = false
        val command = synchronized(heard) { heard.toString().trim() }
        if (OFF.any { command.lowercase() == it }) {   // "Sky ... turn off"
            main.post { b.setAsleep(true) }
            return
        }
        if (command.isBlank()) main.post { b.voiceIdle() }
        else main.post { b.submitVoice(command) }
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
            state = "Downloading the voice file (one time, about a minute)…"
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
            state = "Voice setup failed: ${e.message}. Check your internet and reopen the Sky app."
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
        try {
            if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(mic.audioSessionId)?.enabled = true
        } catch (_: Exception) { }
        val rec = Recognizer(model, rate.toFloat())
        val buf = ShortArray(2048)
        state = "Listening for “Sky”"
        val audio = getSystemService(AudioManager::class.java)
        var micOpen = false
        try {
            while (running) {
                // During any phone or voice call, step aside: free the mic and wait.
                val inCall = audio.mode == AudioManager.MODE_IN_CALL ||
                    audio.mode == AudioManager.MODE_IN_COMMUNICATION ||
                    audio.mode == AudioManager.MODE_RINGTONE
                if (inCall) {
                    if (micOpen) {
                        try { mic.stop() } catch (_: Exception) { }
                        micOpen = false
                        listening = false
                        rec.reset()
                        state = "Paused: a call or another app is using the microphone"
                        main.post { bubble()?.setPaused(true) }
                    }
                    Thread.sleep(1000)
                    continue
                }
                if (handingOff) {                     // Google is listening to the request
                    if (micOpen) {
                        try { mic.stop() } catch (_: Exception) { }
                        micOpen = false
                        rec.reset()
                    }
                    Thread.sleep(100)
                    continue
                }
                if (!micOpen) {
                    mic.startRecording()
                    micOpen = true
                    rec.reset()
                    state = "Listening for “Sky”"
                    main.post { bubble()?.setPaused(false) }
                }
                val n = mic.read(buf, 0, buf.size)
                if (n <= 0) {                        // mic busy elsewhere: never get stuck
                    bubble()?.let { checkDone(it) }
                    Thread.sleep(100)
                    continue
                }
                val b = bubble()
                if (b == null || b.speaking) {       // don't hear Sky's own voice
                    rec.reset()
                    continue
                }
                if (rec.acceptWaveForm(buf, n)) {
                    talkingNow = false
                    val text = JSONObject(rec.result).optString("text")
                    if (text.isNotBlank()) handle(text, b)
                } else {
                    val partial = JSONObject(rec.partialResult).optString("partial")
                    if (listening) {
                        talkingNow = partial.isNotBlank()
                        if (talkingNow) {
                            lastSpeech = System.currentTimeMillis()
                            val sofar = synchronized(heard) { heard.toString() }
                            main.post { b.voiceStatus("$sofar $partial".trim()) }
                        }
                    } else if (useGoogle && !b.busy && !b.asleep &&
                        partial.split(" ").any { it in WAKE }) {
                        rec.reset()
                        handoff()                     // "Sky" heard: hand the request to Google
                    }
                }
                checkDone(b)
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
        val said = words.joinToString(" ")
        val wantsOff = at >= 0 && OFF.any { said.contains(it) }
        val wantsOn = at >= 0 && (ON.any { said.contains(it) } ||
            words.drop(at + 1).any { it == "on" || it == "up" || it == "back" })
        if (b.asleep) {                            // while off, only "Sky, turn on"
            if (wantsOn) {
                listening = false
                main.post { b.setAsleep(false) }
            }
            return
        }
        if (wantsOff && !b.busy) {
            listening = false
            main.post { b.setAsleep(true) }
            return
        }
        if (b.busy) {                              // while working, only "Sky stop"
            if (at >= 0 && words.any { it == "stop" || it == "cancel" }) main.post { b.stopTask() }
            return
        }
        if (listening) {
            // Keep adding what you say until you pause; drop a repeated "Sky" at the start.
            val part = (if (at in 0..1) words.drop(at + 1) else words).joinToString(" ")
            if (part.isNotBlank()) {
                synchronized(heard) { heard.append(' ').append(part) }
                lastSpeech = System.currentTimeMillis()
                val sofar = synchronized(heard) { heard.toString().trim() }
                main.post { b.voiceStatus(sofar) }
            }
        } else if (at >= 0) {
            // "Sky" heard: start listening, keeping anything said right after it.
            if (useGoogle) handoff() else listenNow(words.drop(at + 1).joinToString(" "))
        }
    }
}
