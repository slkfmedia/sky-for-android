package com.sky.android

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.InputType
import android.text.method.ScrollingMovementMethod
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import android.view.WindowManager.LayoutParams as WLP

/**
 * The floating bubble. Collapsed it's a small round orb on the edge of the screen.
 * Tap it and it listens; say what you want and Sky does it.
 */
class Bubble(private val svc: SkyService) {

    private val wm = svc.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private fun px(v: Int) = (v * svc.resources.displayMetrics.density).toInt()

    private val root = FrameLayout(svc)
    private val mini = WaveView(svc)
    private val pill = LinearLayout(svc)
    private val orb = OrbView(svc, 40, withBackground = false)
    private val status = TextView(svc)
    private val input = EditText(svc)
    private val keyboard = iconButton("⌨")      // type instead of talking
    private val mic = iconButton("🎙")      // talk
    private val send = iconButton("➤")
    private val stopBtn = iconButton("■").apply { setTextColor(C.ERR) }
    private val close = iconButton("✕")

    private val params = WLP(
        WLP.WRAP_CONTENT, WLP.WRAP_CONTENT,
        WLP.TYPE_ACCESSIBILITY_OVERLAY,
        WLP.FLAG_NOT_FOCUSABLE or WLP.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        softInputMode = WLP.SOFT_INPUT_ADJUST_NOTHING
    }

    @Volatile var busy = false
        private set
    @Volatile var speaking = false
        private set
    private var agent: Agent? = null
    private var tts: TextToSpeech? = null
    private var recognizer: SpeechRecognizer? = null
    private var miniX = -1
    private var miniY = -1
    private val autoCollapse = Runnable { if (!busy) collapse() }

    fun show() {
        pill.orientation = LinearLayout.HORIZONTAL
        pill.gravity = Gravity.CENTER_VERTICAL
        pill.background = GradientDrawable().apply {
            setColor(C.PILL)
            cornerRadius = px(28).toFloat()
            setStroke(px(1), C.EDGE)
        }
        pill.setPadding(px(10), px(8), px(6), px(8))
        pill.elevation = px(8).toFloat()

        status.setTextColor(C.TEXT)
        status.textSize = 15f
        status.maxLines = 8
        status.movementMethod = ScrollingMovementMethod()

        input.setTextColor(C.TEXT)
        input.setHintTextColor(C.MUTED)
        input.hint = "Ask Sky anything…"
        input.textSize = 15f
        input.background = null
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        input.imeOptions = EditorInfo.IME_ACTION_SEND
        input.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_SEND) { submit(input.text.toString(), false); true } else false
        }

        val middle = FrameLayout(svc).apply {
            addView(status, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER_VERTICAL))
            addView(input, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER_VERTICAL))
        }
        pill.addView(orb)
        pill.addView(middle, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
            marginStart = px(10)
            marginEnd = px(4)
        })
        for (b in listOf(keyboard, mic, send, stopBtn, close)) pill.addView(b)

        onTap(keyboard) { showInput() }
        onTap(mic) { listen() }
        onTap(send) { submit(input.text.toString(), false) }
        onTap(stopBtn) { stopTask() }
        onTap(close) {
            confirmCancel?.let { it(); return@onTap }   // cancel an email/payment about to go out
            recognizer?.cancel()
            VoiceService.instance?.cancelListening()
            collapse()
        }
        onTap(status) { if (!busy) listen() }
        onTap(orb) { if (!busy) listen() }

        root.addView(mini, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        root.addView(pill, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        mini.setOnTouchListener(DragListener())

        tts = TextToSpeech(svc) { status ->
            if (status == TextToSpeech.SUCCESS) main.post { pickBestVoice() }
        }.apply {
            setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    speaking = true
                    main.post { mini.talking = true }
                }
                override fun onDone(utteranceId: String?) {
                    main.post { mini.talking = false }
                    main.postDelayed({ speaking = false }, 400)
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { speaking = false }
            })
        }
        val prefs = Prefs.of(svc)
        miniX = prefs.getInt("wave_x", -1)
        miniY = prefs.getInt("wave_y", -1)
        mini.asleep = prefs.getBoolean(Prefs.ASLEEP, false)
        mini.kitt = prefs.getString(Prefs.STYLE, "kitt") == "kitt"
        wm.addView(root, params)
        collapse()
    }

    /** Use the most natural-sounding English voice the phone has, not the robotic default. */
    private fun pickBestVoice() {
        tts?.let { Voices.apply(it, svc) }
    }

    /** Switch to a new voice and say hello in it. */
    fun useVoice() {
        main.post {
            pickBestVoice()
            say("Hey, this is my new voice. How do I sound?")
        }
    }

    fun remove() {
        main.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        tts?.shutdown()
        try { wm.removeView(root) } catch (_: Exception) { }
    }

    // ----- layouts -----
    private fun screenW() = wm.currentWindowMetrics.bounds.width()
    private fun screenH() = wm.currentWindowMetrics.bounds.height()

    private fun collapse() {
        main.removeCallbacks(autoCollapse)
        hideKeyboard()
        pill.visibility = View.GONE
        mini.visibility = View.VISIBLE
        params.width = WLP.WRAP_CONTENT
        // default spot: bottom middle, just above the navigation bar
        if (miniX < 0) miniX = (screenW() - px(56)) / 2
        if (miniY < 0) miniY = screenH() - px(24) - px(96)
        params.x = miniX
        params.y = miniY
        params.flags = WLP.FLAG_NOT_FOCUSABLE or WLP.FLAG_NOT_TOUCH_MODAL
        wm.updateViewLayout(root, params)
    }

    private fun expand(focusable: Boolean) {
        mini.visibility = View.GONE
        pill.visibility = View.VISIBLE
        params.width = screenW() - px(24)
        params.x = px(12)
        params.y = px(56)
        params.flags = if (focusable) WLP.FLAG_NOT_TOUCH_MODAL
                       else WLP.FLAG_NOT_FOCUSABLE or WLP.FLAG_NOT_TOUCH_MODAL
        wm.updateViewLayout(root, params)
    }

    private fun buttons(vararg shown: View) {
        for (b in listOf(keyboard, mic, send, stopBtn, close)) {
            b.visibility = if (b in shown) View.VISIBLE else View.GONE
        }
    }

    private fun showText(text: String) {
        input.visibility = View.GONE
        status.visibility = View.VISIBLE
        status.text = text
        status.scrollTo(0, 0)
    }

    private fun showInput() {
        main.removeCallbacks(autoCollapse)
        recognizer?.cancel()
        expand(true)
        orb.busy = false
        status.visibility = View.GONE
        input.visibility = View.VISIBLE
        buttons(mic, send, close)
        input.requestFocus()
        main.postDelayed({
            svc.getSystemService(InputMethodManager::class.java).showSoftInput(input, 0)
        }, 200)
    }

    private fun showBusy(text: String) {
        main.removeCallbacks(autoCollapse)
        hideKeyboard()
        expand(false)
        orb.busy = true
        showText(text)
        buttons(stopBtn)
    }

    private fun showReply(text: String, ok: Boolean) {
        expand(false)
        orb.busy = false
        orb.flash(if (ok) C.DONE else C.ERR)
        showText(text)
        buttons(mic, keyboard, close)
        main.removeCallbacks(autoCollapse)
        main.postDelayed(autoCollapse, 20000)
    }

    private fun hideKeyboard() {
        svc.getSystemService(InputMethodManager::class.java)
            .hideSoftInputFromWindow(input.windowToken, 0)
    }

    /**
     * Taps are handled directly on touch-up, so they work even when the bubble's
     * window doesn't have focus.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun onTap(v: View, action: () -> Unit) {
        v.isClickable = true
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { view.alpha = 0.5f; true }
                MotionEvent.ACTION_UP -> {
                    view.alpha = 1f
                    if (e.x >= 0 && e.y >= 0 && e.x <= view.width && e.y <= view.height) action()
                    true
                }
                MotionEvent.ACTION_CANCEL -> { view.alpha = 1f; true }
                else -> true
            }
        }
    }

    // ----- called by the always-on "Sky" listener -----
    /** Listening: just make the small bubble glow. No bar, no words on screen. */
    @Suppress("UNUSED_PARAMETER")
    fun voiceStatus(text: String) {
        if (busy) return
        if (pill.visibility == View.VISIBLE) collapse()
        mini.busy = true
    }

    fun voiceIdle() {
        if (busy) return
        mini.busy = false
    }

    private fun showCompactBusy() {
        if (pill.visibility == View.VISIBLE) collapse()
        mini.busy = true
    }

    fun submitVoice(text: String) = submit(text, true)

    fun setStyle(kitt: Boolean) {
        Prefs.of(svc).edit().putString(Prefs.STYLE, if (kitt) "kitt" else "wave").apply()
        main.post { mini.kitt = kitt }
    }

    fun announce(text: String) {
        main.post {
            mini.flash(C.DONE)
            say(text)
        }
    }

    fun sayRoutine() {
        main.post {
            mini.flash(C.DONE)
            say(Routine.spoken(svc))
        }
    }

    // ----- safety check before an email or payment goes out -----
    @Volatile private var confirmCancel: (() -> Unit)? = null
    @Volatile private var compactNow = false

    /**
     * Shows e.g. "Emailing jmoreno@redflamemedia.com" for a few seconds with an X to cancel.
     * Called from the worker thread. Returns false if the user tapped X.
     */
    fun confirm(text: String, seconds: Int): Boolean {
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        val shown = CountDownLatch(1)
        main.post {
            expand(false)
            orb.busy = false
            showText("$text\nTap \u2715 to cancel")
            buttons(close)
            confirmCancel = { cancelled.set(true) }
            shown.countDown()
        }
        shown.await(2, TimeUnit.SECONDS)
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end && !cancelled.get()) Thread.sleep(100)
        val ok = !cancelled.get()
        main.post {
            confirmCancel = null
            if (compactNow) { collapse(); mini.busy = busy } else if (busy) showBusy(if (ok) "Sending\u2026" else "Cancelled")
        }
        return ok
    }

    /**
     * After "Sky": beep, then listen with Google's speech recognition, which is much
     * better at picking your voice out of background noise. Capped at 12 seconds.
     */
    fun listenWithGoogle(): Boolean {
        if (!SpeechRecognizer.isRecognitionAvailable(svc)) return false
        try {
            android.media.ToneGenerator(android.media.AudioManager.STREAM_NOTIFICATION, 60)
                .startTone(android.media.ToneGenerator.TONE_PROP_BEEP, 120)
        } catch (_: Exception) { }
        if (pill.visibility == View.VISIBLE) collapse()
        mini.busy = true
        spoken.setLength(0)
        listenStarted = System.currentTimeMillis()
        startSession(first = true)
        return true
    }

    // ----- keeps listening across pauses until you've really finished -----
    private val spoken = StringBuilder()
    private var listenStarted = 0L
    private var session = 0

    private fun startSession(first: Boolean) {
        val id = ++session
        recognizer?.destroy()
        var heardSpeech = false
        // After a pause: if you don't start talking again within ~3 seconds, you're done.
        val waitForMore = Runnable { if (id == session && !heardSpeech) finishListening() }
        val hardCap = Runnable { if (id == session) recognizer?.stopListening() }
        if (!first) main.postDelayed(waitForMore, 3000)
        main.postDelayed(hardCap, 25_000)
        fun cleanup() {
            main.removeCallbacks(waitForMore)
            main.removeCallbacks(hardCap)
        }
        recognizer = SpeechRecognizer.createSpeechRecognizer(svc).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onBeginningOfSpeech() {
                    if (id != session) return
                    heardSpeech = true
                    main.removeCallbacks(waitForMore)
                }

                override fun onResults(results: Bundle?) {
                    if (id != session) return
                    cleanup()
                    val part = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull().orEmpty().trim()
                    if (part.isNotEmpty()) spoken.append(' ').append(part)
                    val all = spoken.toString().trim()
                    when {
                        all.isEmpty() -> giveUp(true)
                        saidDone(all) -> finishListening()
                        System.currentTimeMillis() - listenStarted > 90_000 -> finishListening()
                        else -> startSession(first = false)      // keep listening for more
                    }
                }

                override fun onError(error: Int) {
                    if (id != session) return
                    cleanup()
                    if (spoken.isNotBlank()) finishListening()   // quiet after talking = done
                    else giveUp(error != SpeechRecognizer.ERROR_CLIENT)
                }

                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 3000L)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 3000L)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 4000L))
        }
    }

    private val doneWords = listOf("that's it", "thats it", "that's all", "that is all", "i'm done",
        "done", "over", "go ahead", "go")

    private fun saidDone(all: String): Boolean {
        val t = all.lowercase().trimEnd('.', '!', '?', ' ')
        return doneWords.any { t.endsWith(" $it") || t == it } || t.endsWith(" send it") ||
            t.endsWith(" send") || t == "send it" || t == "send"
    }

    private fun finishListening() {
        session++                                  // ignore anything still in flight
        recognizer?.cancel()
        VoiceService.instance?.handoffDone()
        mini.busy = false
        var text = spoken.toString().trim().trimEnd('.', '!', '?', ' ')
        for (w in doneWords) {
            if (text.lowercase().endsWith(" $w")) { text = text.dropLast(w.length).trimEnd(' ', ',', '.'); break }
        }
        spoken.setLength(0)
        handleHeard(text)
    }

    // ----- translator mode -----
    @Volatile private var translating = false
    private var trLang = "es-MX"
    private var trName = "Spanish"
    private var trLastHeard = 0L
    private var trStarted = 0L

    private var trLoud = false
    private var trTwoWay = false
    private var trTheirName = ""     // the other person's language, once heard (or named)
    private var trTheirCode = ""

    /** Show (or, when loud, also say) a line while translating. */
    private fun trShow(text: String, onDone: () -> Unit = {}) {
        showReply(text, true)
        if (trLoud) { say(text); afterSpeaking(onDone) } else onDone()
    }

    private fun startTranslating(code: String, name: String, loud: Boolean, twoWay: Boolean = false) {
        trTwoWay = twoWay
        trTheirName = if (code == "auto") "" else name
        trTheirCode = if (code == "auto") "" else code
        session++
        recognizer?.cancel()
        VoiceService.instance?.holdMic()
        translating = true
        trLastLang = ""
        trLang = code; trName = name
        trStarted = System.currentTimeMillis(); trLastHeard = trStarted
        trLoud = loud
        mini.busy = true
        if (twoWay && !AutoTranslator.hasKey(svc)) {
            trTwoWay = false
            if (code == "auto") { trLang = "es-MX"; trName = "Spanish" }
            trShow("Two-way needs your OpenAI key in the Sky app, so I'll just translate " +
                "them into English for now. Tap me to stop.") { trListen() }
            return
        }
        if (twoWay) {
            trShow("Conversation mode. I'll tell you what they say, and say what you say " +
                (if (trTheirName.isEmpty()) "in their language" else "in $trTheirName") +
                ". Tap me to stop.") { trAuto() }
            return
        }
        if (code == "auto" && !AutoTranslator.hasKey(svc)) {
            trLang = "es-MX"; trName = "Spanish"
            trShow("To work out the language by itself, add your OpenAI key in the Sky app. " +
                "Translating Spanish for now. Tap me to stop.") { trListen() }
            return
        }
        if (code == "auto") {
            trShow("Translating whatever language I hear" + (if (loud) ", out loud" else "") +
                ". Tap me to stop.") { trAuto() }
            return
        }
        trShow("Translating $name" + (if (loud) " out loud" else "") + ". Tap me to stop.") { trListen() }
    }

    private fun stopTranslating(quiet: Boolean = false) {
        if (!translating) return
        translating = false
        session++
        recognizer?.cancel()
        mini.busy = false
        VoiceService.instance?.handoffDone()
        if (!quiet) { showReply("Stopped translating.", true); if (trLoud) say("Stopped translating.") }
    }

    private var trLastLang = ""

    private fun trAuto() {
        Thread {
            AutoTranslator.run(svc, { translating }, { speaking },
                heard = { english, lang -> main.post {
                    if (!translating) return@post
                    val line = if (lang != trLastLang) "($lang) $english" else english
                    trLastLang = lang
                    if (trTwoWay) {                     // remember who we're talking to
                        Translator.codeFor(lang)?.let { trTheirCode = it; trTheirName = lang }
                        showReply(line, true)
                        say(english)                    // conversations are always out loud
                        return@post
                    }
                    showReply(line, true)
                    if (trLoud) say(english)
                } },
                quiet = { main.post {
                    if (!translating) return@post
                    translating = false
                    mini.busy = false
                    VoiceService.instance?.handoffDone()
                    showReply("It's gone quiet, so I've stopped translating.", true)
                    if (trLoud) say("It's gone quiet, so I've stopped translating.")
                } },
                failed = { msg -> main.post { stopTranslating(quiet = true); showReply(msg, false) } },
                mine = if (!trTwoWay) null else { said -> trSayForThem(said) })
        }.start()
    }

    /** Conversation mode: say what the user said, in the other person's language. */
    private fun trSayForThem(said: String) {
        val name = trTheirName
        if (name.isEmpty()) {
            main.post { if (translating) showReply("I'll speak for you once I hear their language.", true) }
            return
        }
        val out = Translator.fromEnglish(svc, said, name)
        if (out.isBlank()) return
        main.post {
            if (!translating) return@post
            showReply("($name) $out", true)
            sayIn(out, trTheirCode)
        }
    }

    /** Say something in another language, then go back to Sky's usual voice. */
    private fun sayIn(text: String, code: String) {
        val t = tts ?: return
        try { t.language = java.util.Locale.forLanguageTag(code) } catch (_: Exception) { }
        say(text)
        afterSpeaking { pickBestVoice() }
    }

    /** Run once Sky has finished talking, so she never translates her own voice. */
    private fun afterSpeaking(then: () -> Unit) {
        main.postDelayed({ if (speaking) afterSpeaking(then) else then() }, 250)
    }

    private fun trListen() {
        if (!translating) return
        val now = System.currentTimeMillis()
        if (now - trLastHeard > 120_000 || now - trStarted > 30 * 60_000) {   // quiet for 2 min
            translating = false
            session++
            mini.busy = false
            VoiceService.instance?.handoffDone()
            showReply("It's gone quiet, so I've stopped translating.", true)
            if (trLoud) say("It's gone quiet, so I've stopped translating.")
            return
        }
        val id = ++session
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(svc).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle?) {
                    if (id != session || !translating) return
                    val heard = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull().orEmpty().trim()
                    if (heard.isEmpty()) { trListen(); return }
                    trLastHeard = System.currentTimeMillis()
                    trListen()                                   // keep catching the next bit
                    Thread {
                        val english = Translator.toEnglish(svc, heard, trName)
                        if (english.isNotBlank()) main.post {
                            if (!translating) return@post
                            if (trLoud) {
                                session++                        // pause the mic while she talks
                                recognizer?.cancel()
                                trShow(english) { trListen() }
                            } else showReply(english, true)      // text only: keep listening
                        }
                    }.start()
                }

                override fun onError(error: Int) {
                    if (id != session || !translating) return
                    if (error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                        error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) {
                        stopTranslating(quiet = true)
                        showReply("Sorry, this phone can't listen in $trName yet.", false)
                        if (trLoud) say("Sorry, this phone can't listen in $trName yet.")
                        return
                    }
                    main.postDelayed({ if (id == session) trListen() }, 300)
                }

                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, trLang)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, trLang)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1000L))
        }
    }

    private fun giveUp(showError: Boolean) {
        session++
        VoiceService.instance?.handoffDone()
        mini.busy = false
        if (showError) mini.flash(C.ERR)
    }

    private fun handleHeard(text: String) {
        val s = text.lowercase().trim().trimEnd('.', '!', '?')
        when {
            s.isBlank() -> mini.flash(C.ERR)
            listOf("turn off", "go to sleep", "shut off", "stop listening").any { s.startsWith(it) } ->
                setAsleep(true)
            s in setOf("stop", "cancel", "never mind", "nevermind", "nothing") -> mini.flash(C.DONE)
            else -> submit(text, true)
        }
    }

    /** "Sky, turn off" / "Sky, turn on". While off, it ignores everything else. */
    fun setAsleep(off: Boolean, quiet: Boolean = false) {
        mini.asleep = off
        Prefs.of(svc).edit().putBoolean(Prefs.ASLEEP, off).apply()
        if (off) collapse()
        if (!quiet) say(if (off) "Okay, I'm off. Say Sky, turn on, or tap me, when you need me."
                        else "I'm back on.")
    }

    val asleep: Boolean get() = mini.asleep

    fun setPaused(on: Boolean) {
        mini.paused = on
        if (on && !busy) mini.busy = false
    }

    fun stopTask() {
        agent?.stop = true
        setStatus("Stopping")
    }

    // ----- talking -----
    private fun listen() {
        if (translating) { stopTranslating(); return }
        main.removeCallbacks(autoCollapse)
        VoiceService.instance?.let {
            tts?.stop()
            it.handoff()            // beep, then Google hears the request
            return
        }
        val allowed = svc.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!allowed || !SpeechRecognizer.isRecognitionAvailable(svc)) {
            showInput()      // no microphone: fall back to typing
            if (!allowed) input.hint = "Type here (open the Sky app to allow the mic)"
            return
        }
        tts?.stop()
        hideKeyboard()
        expand(false)
        orb.busy = true
        showText("Listening…")
        buttons(keyboard, close)

        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(svc).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle?) {
                    orb.busy = false
                    val heard = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (heard.isNullOrBlank()) showReply("I didn't catch that. Tap me and try again.", false)
                    else submit(heard, true)
                }

                override fun onPartialResults(partial: Bundle?) {
                    val p = partial?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (!p.isNullOrBlank()) status.text = p
                }

                override fun onError(error: Int) {
                    orb.busy = false
                    showReply(when (error) {
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                            "I'm not allowed to use the microphone. Open the Sky app and allow it."
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                            "I didn't catch that. Tap me and try again."
                        else -> "The microphone isn't available right now (code $error). " +
                            "Open the Sky app and turn on “Listen for Sky”."
                    }, false)
                }

                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { status.text = "Got it…" }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2000L)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 3000L))
        }
    }

    // ----- doing the task -----
    /** Your PC asked the phone to do something. */
    fun runRemote(id: String, text: String) {
        if (busy) {
            svc.link?.reply(id, "Sky on the phone is busy with another task. Try again in a minute.")
            return
        }
        submit(text, false, id)
    }

    private fun submit(raw: String, byVoice: Boolean, remoteId: String? = null) {
        val text = raw.trim()
        if (text.isEmpty() || busy) return
        val key = Prefs.of(svc).getString(Prefs.KEY, "").orEmpty()
        if (key.isBlank()) {
            remoteId?.let { svc.link?.reply(it, "Sky on the phone doesn't have an API key yet.") }
            showReply("Open the Sky app and paste your API key first.", false)
            return
        }
        input.setText("")
        // "Sky, translate (French)": listen to people nearby and tell you in English.
        Translator.parse(text)?.let { (code, name) ->
            remoteId?.let { svc.link?.reply(it, "Translating $name on the phone.") }
            val loud = Regex("out ?loud|aloud|say it|speak|talk|read it|tell me|in my (ear|head)|headphone|earphone|earbud|airpod")
                .containsMatchIn(text.lowercase())
            startTranslating(code, name, loud, Translator.twoWay(text))
            return
        }
        // Locked phone + an instant command that needs the screen: wake it, get the unlock
        // (face/fingerprint/PIN), then do it. Bigger jobs unlock inside the AI's steps.
        if (Unlock.needed(svc) && needsScreen(text) && quickMatches(text)) {
            busy = true
            Thread {
                val ok = Unlock.ask(svc, { announce(it) })
                main.post {
                    busy = false
                    if (ok) submit(raw, byVoice, remoteId)
                    else {
                        mini.flash(C.ERR)
                        remoteId?.let { svc.link?.reply(it, "The phone is locked.") }
                    }
                }
            }.start()
            return
        }
        // Simple commands ("open Discord", "go home") happen instantly, no AI needed.
        quick(text)?.let { done ->
            remoteId?.let { svc.link?.reply(it, done) }
            if (pill.visibility == View.VISIBLE) collapse()
            mini.busy = false
            mini.flash(C.DONE)
            if (byVoice && (done.startsWith("Texted") || done == "Sent.")) say(done)   // read back what was sent
            return
        }
        busy = true
        val compact = byVoice || remoteId != null   // spoken requests stay a small glowing bubble
        compactNow = compact
        if (compact) showCompactBusy() else showBusy("Looking at your screen…")
        val a = Agent(svc, this, key, Prefs.of(svc).getBoolean(Prefs.AUTOPILOT, true),
                      remote = remoteId != null)
        agent = a
        Thread {
            val (reply, ok) = a.run(text)
            remoteId?.let { svc.link?.reply(it, reply) }
            main.post {
                busy = false
                agent = null
                if (compact) {
                    mini.busy = false
                    mini.flash(if (ok) C.DONE else C.ERR)
                } else {
                    showReply(reply, ok)
                }
                if (byVoice) say(reply)
            }
        }.start()
    }

    /** Instant commands that need the screen (open an app, go home, send). */
    private fun needsScreen(text: String): Boolean {
        var t = text.lowercase().trim().trimEnd('.', '!', '?')
        for (p in listOf("please ", "can you ", "could you ", "hey ")) t = t.removePrefix(p)
        t = t.trim()
        if (t.contains("routine") || t == "good morning") return false
        if (Regex("^(text|send (a )?(text|text message|sms) to) ").containsMatchIn(t)) return false
        return true
    }

    /** Would quick() handle this? (Checks only; doesn't do anything.) */
    private fun quickMatches(text: String): Boolean {
        var t = text.lowercase().trim().trimEnd('.', '!', '?')
        for (p in listOf("please ", "can you ", "could you ", "hey ")) t = t.removePrefix(p)
        t = t.trim()
        if (t in setOf("go home", "home", "home screen", "go to the home screen", "go to home screen",
                "go back", "back", "show notifications", "open notifications", "notifications",
                "recent apps", "show recent apps", "recents", "send", "send it", "send that",
                "hit send", "press send", "send the message", "send message", "send the text",
                "send this", "go ahead and send it", "go ahead and send")) return true
        if (" and " in t || " then " in t || " to " in t.removePrefix("go to ")) return false
        val m = Regex("^(open|launch|start|pull up|bring up|go to)\\s+(up\\s+)?(the\\s+|my\\s+)?(.+?)(\\s+app)?$")
            .find(t) ?: return false
        val name = m.groupValues[4].trim()
        return name.isNotEmpty() && name.split(" ").size <= 3
    }

    /** Strip formatting marks (**bold**, # headings, bullets, `code`, links) before speaking. */
    private fun plainSpeech(text: String): String {
        var t = text.replace(Regex("```.*?```", RegexOption.DOT_MATCHES_ALL), " ")
        t = t.replace(Regex("\\[([^\\]]+)\\]\\([^)]+\\)"), "$1")
        t = t.replace(Regex("https?://\\S+"), "the link")
        t = t.replace(Regex("(?m)^\\s{0,3}(#{1,6}|[-*\u2022]|\\d+[.)])\\s+"), "")
        t = t.replace(Regex("[*_`#~>|]+"), "")
        t = t.replace(Regex("\\s*\\n\\s*"), ". ").replace(Regex("\\.\\s*\\."), ".")
        return t.replace(Regex("\\s{2,}"), " ").trim()
    }

    private fun say(raw: String) {
        val text = plainSpeech(raw)
        speaking = true
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "sky")
        // safety net so listening always comes back, even if the voice never reports "done"
        main.postDelayed({ speaking = false }, 2500L + text.length * 90L)
    }

    /**
     * "Text Mom saying I'm on my way": find the contact and send the text message
     * directly, in about a second. Returns null (so the AI handles it) if anything's unclear.
     */
    private fun quickText(original: String): String? {
        val m = Regex(
            "^(?:please\\s+)?(?:send\\s+(?:a\\s+)?(?:text|text message|sms)\\s+to|text)\\s+" +
            "(.+?)\\s*[,:]?\\s+(?:saying|that says|and say|and tell (?:him|her|them)|telling (?:him|her|them)|that)\\s+(.+)$",
            RegexOption.IGNORE_CASE).find(original.trim()) ?: return null
        val name = m.groupValues[1].trim()
        val body = m.groupValues[2].trim().replaceFirstChar { it.uppercase() }
        if (name.isEmpty() || body.isEmpty() || name.split(" ").size > 3) return null
        if (svc.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED ||
            svc.checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) return null
        val (who, number) = findContact(name) ?: return null
        return try {
            @Suppress("DEPRECATION")
            val sms = svc.getSystemService(android.telephony.SmsManager::class.java)
                ?: android.telephony.SmsManager.getDefault()
            sms.sendMultipartTextMessage(number, null, sms.divideMessage(body), null, null)
            "Texted $who: $body"
        } catch (_: Exception) { null }
    }

    private fun findContact(name: String): Pair<String, String>? {
        val uri = android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val cols = arrayOf(
            android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER)
        val found = mutableListOf<Pair<String, String>>()
        try {
            svc.contentResolver.query(uri, cols,
                "${cols[0]} LIKE ?", arrayOf("%$name%"), null)?.use { c ->
                while (c.moveToNext()) found.add(c.getString(0) to c.getString(1))
            }
        } catch (_: Exception) { return null }
        if (found.isEmpty()) return null
        found.firstOrNull { it.first.equals(name, true) }?.let { return it }
        // only send if every match is the same person; otherwise let the AI ask
        return if (found.map { it.first }.distinct().size == 1) found.first() else null
    }

    /** Handles everyday one-step commands on the spot. Returns null if it needs the AI. */
    private fun quick(text: String): String? {
        var t = text.lowercase().trim().trimEnd('.', '!', '?')
        for (p in listOf("please ", "can you ", "could you ", "hey ")) t = t.removePrefix(p)
        t = t.trim()
        when (t) {
            "go home", "home", "home screen", "go to the home screen", "go to home screen" ->
                return svc.press("home")
            "go back", "back" -> return svc.press("back")
            "show notifications", "open notifications", "notifications" ->
                return svc.press("notifications")
            "recent apps", "show recent apps", "recents" -> return svc.press("recents")
            "good morning", "morning routine", "my morning routine", "what's my routine",
            "what's my morning routine", "read my routine" -> {
                sayRoutine()
                return "Read your routine."
            }
            "send", "send it", "send that", "hit send", "press send", "send the message",
            "send message", "send the text", "send this", "go ahead and send it", "go ahead and send" ->
                return svc.tapSend()
        }
        quickText(text)?.let { return it }
        if (" and " in t || " then " in t || " to " in t.removePrefix("go to ")) return null
        val m = Regex("^(open|launch|start|pull up|bring up|go to)\\s+(up\\s+)?(the\\s+|my\\s+)?(.+?)(\\s+app)?$")
            .find(t) ?: return null
        val name = m.groupValues[4].trim()
        if (name.isEmpty() || name.split(" ").size > 3) return null
        val r = svc.openApp(name)
        return if (r.startsWith("Opened")) r else null
    }

    fun setStatus(s: String) {
        main.post { if (busy) status.text = "$s…" }
    }

    /** Hide the bubble while Sky takes a screenshot or taps, so it never gets in the way. */
    fun <T> hidden(block: () -> T): T {
        onMain {
            root.visibility = View.INVISIBLE
            params.flags = params.flags or WLP.FLAG_NOT_TOUCHABLE
            wm.updateViewLayout(root, params)
        }
        Thread.sleep(60)
        try {
            return block()
        } finally {
            onMain {
                root.visibility = View.VISIBLE
                params.flags = params.flags and WLP.FLAG_NOT_TOUCHABLE.inv()
                wm.updateViewLayout(root, params)
            }
        }
    }

    private fun onMain(r: () -> Unit) {
        val latch = CountDownLatch(1)
        main.post {
            try { r() } finally { latch.countDown() }
        }
        latch.await(2, TimeUnit.SECONDS)
    }

    private fun iconButton(t: String) = TextView(svc).apply {
        text = t
        textSize = 18f
        setTextColor(C.MUTED)
        gravity = Gravity.CENTER
        minWidth = px(42)
        minHeight = px(42)
    }

    /** Drag the small orb up and down the edge; a quick tap starts listening. */
    private inner class DragListener : View.OnTouchListener {
        private var startX = 0f
        private var startY = 0f
        private var startTop = 0
        private var startLeft = 0
        private var moved = false

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = e.rawX
                    startY = e.rawY
                    startTop = params.y
                    startLeft = params.x
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - startX
                    val dy = e.rawY - startY
                    if (abs(dy) > px(8) || abs(dx) > px(8)) moved = true
                    if (moved) {
                        params.x = (startLeft + dx).toInt().coerceIn(0, screenW() - px(56))
                        params.y = (startTop + dy).toInt().coerceIn(0, screenH() - px(24))
                        miniX = params.x
                        miniY = params.y
                        wm.updateViewLayout(root, params)
                    }
                }
                MotionEvent.ACTION_UP -> if (moved) {
                    Prefs.of(svc).edit().putInt("wave_x", miniX).putInt("wave_y", miniY).apply()
                } else when {
                    busy -> stopTask()                   // tap while working = stop
                    VoiceService.instance?.listening == true -> {   // tap while listening = cancel
                        VoiceService.instance?.cancelListening()
                        voiceIdle()
                    }
                    mini.asleep -> setAsleep(false)      // tap while off = turn back on
                    else -> listen()
                }
            }
            return true
        }
    }
}
