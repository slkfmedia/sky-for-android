package com.sky.android

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/** The setup screen: API key, turning Sky on, microphone, autopilot. */
class MainActivity : Activity() {

    private lateinit var keyStatus: TextView
    private lateinit var a11yStatus: TextView
    private lateinit var micStatus: TextView
    private lateinit var linkStatus: TextView
    private lateinit var errorText: TextView
    private lateinit var voiceStatus: TextView
    private lateinit var sleepStatus: TextView
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() { refresh(); main.postDelayed(this, 2000) }
    }

    private fun px(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = C.BG
        window.navigationBarColor = C.BG
        val prefs = Prefs.of(this)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(22), px(40), px(22), px(40))
        }
        col.addView(label("Sky for Android", 28f, C.TEXT, bold = true))
        col.addView(label("A floating helper that can see your screen and use your apps for you.",
            15f, C.MUTED).apply { setPadding(0, px(6), 0, px(8)) })

        // 1. API key
        col.addView(heading("1. Your API key"))
        val key = EditText(this).apply {
            hint = "Paste your Anthropic API key"
            setText(prefs.getString(Prefs.KEY, ""))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(C.TEXT)
            setHintTextColor(C.MUTED)
            background = box(C.PILL)
            setPadding(px(14), px(12), px(14), px(12))
        }
        col.addView(key, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        col.addView(button("Save key") {
            prefs.edit().putString(Prefs.KEY, Prefs.cleanKey(key.text.toString())).apply()
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show()
            refresh()
        })
        keyStatus = label("", 13f, C.MUTED)
        col.addView(keyStatus)
        col.addView(label("Optional: an OpenAI key lets the translator work out the language by " +
            "itself (\"Sky, translate\"). Without it, name the language (\"Sky, translate French\").",
            14f, C.MUTED).apply { setPadding(0, px(10), 0, px(4)) })
        val openai = EditText(this).apply {
            hint = "Paste your OpenAI API key (optional)"
            setText(prefs.getString(Prefs.OPENAI, ""))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(C.TEXT)
            setHintTextColor(C.MUTED)
            background = box(C.PILL)
            setPadding(px(14), px(12), px(14), px(12))
        }
        col.addView(openai, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        col.addView(button("Save OpenAI key") {
            prefs.edit().putString(Prefs.OPENAI, Prefs.cleanKey(openai.text.toString())).apply()
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show()
        })

        // 2. Accessibility
        col.addView(heading("2. Turn Sky on"))
        col.addView(label("Tap the button, find Sky (under Installed or Downloaded apps) and switch it on.\n\n" +
            "If the switch is greyed out: open your phone's Settings > Apps > Sky, tap the ⋮ menu " +
            "in the top corner, choose \"Allow restricted settings\", then come back and try again.",
            14f, C.MUTED))
        col.addView(button("Open Accessibility settings") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        a11yStatus = label("", 13f, C.MUTED)
        col.addView(a11yStatus)

        // 3. Microphone
        col.addView(heading("3. Talk to Sky (optional)"))
        col.addView(label("Lets you tap the microphone in the bubble and just say what you want. " +
            "When you talk to it, Sky also reads its answer out loud.", 14f, C.MUTED))
        col.addView(button("Allow microphone") {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO,
                Manifest.permission.POST_NOTIFICATIONS), 1)
        })
        col.addView(button("Keep Sky running when my phone sleeps") {
            try {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    android.net.Uri.parse("package:$packageName")))
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        })
        sleepStatus = label("", 13f, C.MUTED)
        col.addView(sleepStatus)
        col.addView(button("Allow message watching") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        col.addView(button("Allow calendar") {
            requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR,
                Manifest.permission.WRITE_CALENDAR), 3)
        })
        col.addView(button("Allow fast texting (contacts + SMS)") {
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS,
                Manifest.permission.SEND_SMS), 2)
        })
        micStatus = label("", 13f, C.MUTED)
        col.addView(micStatus)
        voiceStatus = label("", 13f, C.MUTED)
        col.addView(voiceStatus)
        col.addView(button("Turn Sky's listening back on") {
            prefs.edit().putBoolean(Prefs.ASLEEP, false).putBoolean(Prefs.WAKE, true).apply()
            SkyService.instance?.bubbleView?.setAsleep(false, quiet = true)
            VoiceService.start(this)
            Toast.makeText(this, "Listening again", Toast.LENGTH_SHORT).show()
            main.postDelayed({ refresh() }, 800)
        })
        col.addView(Switch(this).apply {
            text = "Listen for “Sky” (hands-free). It only reacts after you say its name."
            setTextColor(C.TEXT)
            textSize = 15f
            isChecked = prefs.getBoolean(Prefs.WAKE, true)
            setOnCheckedChangeListener { _, on ->
                prefs.edit().putBoolean(Prefs.WAKE, on).apply()
                if (on) VoiceService.start(this@MainActivity) else VoiceService.stop(this@MainActivity)
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(10) })

        // Link to the PC
        col.addView(heading("4. Link to your PC (optional)"))
        col.addView(label("On your PC, open Sky's chat panel (the ☰ icon on the bubble) and " +
            "type the Phone link code shown there. Then each one can do things on the other.",
            14f, C.MUTED))
        val linkBox = EditText(this).apply {
            hint = "XXXX-XXXX-XXXX"
            setText(prefs.getString(Prefs.LINK, ""))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            setTextColor(C.TEXT)
            setHintTextColor(C.MUTED)
            background = box(C.PILL)
            setPadding(px(14), px(12), px(14), px(12))
        }
        col.addView(linkBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        col.addView(button("Link to PC") {
            prefs.edit().putString(Prefs.LINK, linkBox.text.toString().trim().uppercase()).apply()
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show()
            refresh()
        })
        linkStatus = label("", 13f, C.MUTED)
        col.addView(linkStatus)

        // Look
        col.addView(heading("Sky's look"))
        col.addView(Switch(this).apply {
            text = "KITT style (red voice box). Off = the small wave."
            setTextColor(C.TEXT); textSize = 15f
            isChecked = prefs.getString(Prefs.STYLE, "kitt") == "kitt"
            setOnCheckedChangeListener { _, on ->
                prefs.edit().putString(Prefs.STYLE, if (on) "kitt" else "wave").apply()
                SkyService.instance?.bubbleView?.setStyle(on)
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        // Voice
        col.addView(heading("Sky's voice"))
        col.addView(label("Pick one, or just say \u201CSky, change your voice to Deep movie trailer.\u201D", 14f, C.MUTED))
        val group = android.widget.RadioGroup(this)
        Voices.ALL.forEachIndexed { i, p ->
            group.addView(android.widget.RadioButton(this).apply {
                id = 5000 + i
                text = p.name + if (p.female) "  (woman)" else "  (man)"
                setTextColor(C.TEXT)
                textSize = 15f
                isChecked = Voices.current(this@MainActivity).name == p.name
            })
        }
        group.setOnCheckedChangeListener { _, id ->
            Voices.choose(this, Voices.ALL[id - 5000])
            SkyService.instance?.bubbleView?.useVoice()
        }
        col.addView(group)

        // Morning routine
        col.addView(heading("Morning routine"))
        col.addView(label("Sky reads this out loud every morning and shows it as a checklist. " +
            "You can also change it by voice: \u201CSky, set my morning routine for 6:30.\u201D", 14f, C.MUTED))
        val timeBox = EditText(this).apply {
            hint = "07:00"
            setText(Routine.time(this@MainActivity))
            setTextColor(C.TEXT); setHintTextColor(C.MUTED)
            background = box(C.PILL); setPadding(px(14), px(12), px(14), px(12))
        }
        col.addView(timeBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val itemsBox = EditText(this).apply {
            setText(Routine.baseItems(this@MainActivity).joinToString("\n"))
            minLines = 4
            setTextColor(C.TEXT); setHintTextColor(C.MUTED)
            background = box(C.PILL); setPadding(px(14), px(12), px(14), px(12))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(8) }
        }
        col.addView(itemsBox)
        val weekdaysSwitch = Switch(this).apply {
            text = "Weekdays only (skip Saturday and Sunday)"
            setTextColor(C.TEXT); textSize = 15f
            isChecked = Routine.weekdaysOnly(this@MainActivity)
        }
        col.addView(weekdaysSwitch, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(8) })
        col.addView(button("Save routine") {
            val t = timeBox.text.toString().trim().let { if (it.length == 4 && it[1] == ':') "0$it" else it }
            try { java.time.LocalTime.parse(t) } catch (_: Exception) {
                Toast.makeText(this, "Use a time like 06:30 or 18:45", Toast.LENGTH_LONG).show(); return@button
            }
            Routine.save(this, t, itemsBox.text.toString().lines().filter { it.isNotBlank() },
                if (weekdaysSwitch.isChecked) "weekdays" else "every day")
            Toast.makeText(this, "Saved. Sky will read it every day at $t", Toast.LENGTH_SHORT).show()
        })

        // Autopilot
        col.addView(heading("Autopilot"))
        col.addView(Switch(this).apply {
            text = "Do everything I ask without checking with me (sending, buying, deleting, signing in)"
            setTextColor(C.TEXT)
            textSize = 15f
            isChecked = prefs.getBoolean(Prefs.AUTOPILOT, true)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean(Prefs.AUTOPILOT, on).apply() }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        col.addView(Switch(this).apply {
            text = "Smarter mode: better at hard jobs, but slower"
            setTextColor(C.TEXT)
            textSize = 15f
            isChecked = prefs.getBoolean(Prefs.SMART, false)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean(Prefs.SMART, on).apply() }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(10) })
        col.addView(heading("Last problem"))
        errorText = label("", 12f, C.MUTED).apply { setTextIsSelectable(true) }
        col.addView(errorText)
        col.addView(button("Copy problem details") {
            val err = Prefs.of(this).getString(Prefs.LAST_ERROR, "").orEmpty()
            val cm = getSystemService(android.content.ClipboardManager::class.java)
            cm.setPrimaryClip(android.content.ClipData.newPlainText("Sky problem", err))
            Toast.makeText(this, "Copied. Paste it to Claude.", Toast.LENGTH_SHORT).show()
        })
        col.addView(label("To stop Sky at any time, tap the red square in its bubble.",
            13f, C.MUTED).apply { setPadding(0, px(10), 0, 0) })

        setContentView(ScrollView(this).apply {
            setBackgroundColor(C.BG)
            addView(col)
        })
    }

    override fun onResume() {
        super.onResume()
        Routine.schedule(this)
        Reminders.scheduleAll(this)
        refresh()
        startVoiceIfWanted()
        main.postDelayed(ticker, 2000)
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(ticker)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        refresh()
        startVoiceIfWanted()
    }

    /** Android only lets the always-on listener start while this screen is open. */
    private fun startVoiceIfWanted() {
        if (Prefs.of(this).getBoolean(Prefs.WAKE, true)) VoiceService.start(this)
    }

    private fun refresh() {
        val pm = getSystemService(android.os.PowerManager::class.java)
        val free = pm.isIgnoringBatteryOptimizations(packageName)
        sleepStatus.text = if (free) "\u2713 Sky keeps running while your phone sleeps"
            else "Not yet: tap the button above and choose Allow. On Samsung also add Sky to " +
                "Settings > Battery > Background usage limits > Never sleeping apps."
        sleepStatus.setTextColor(if (free) C.DONE else C.MUTED)
        val p = Prefs.of(this)
        voiceStatus.text = "Voice: " + when {
            !p.getBoolean(Prefs.WAKE, true) -> "off (the switch below is off)"
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
                "needs the microphone. Tap Allow microphone."
            p.getBoolean(Prefs.ASLEEP, false) -> "off because you said \u201CSky, turn off\u201D. Tap the button below or tap the wave."
            VoiceService.instance == null -> "not running. Tap the button below."
            else -> VoiceService.instance!!.state
        }
        val err = Prefs.of(this).getString(Prefs.LAST_ERROR, "").orEmpty()
        errorText.text = err.ifBlank { "No problems so far." }
        val hasKey = !Prefs.of(this).getString(Prefs.KEY, "").isNullOrBlank()
        val saved = Prefs.cleanKey(Prefs.of(this).getString(Prefs.KEY, "").orEmpty())
        keyStatus.text = when {
            !hasKey -> "Get one at console.anthropic.com"
            !saved.startsWith("sk-ant-") -> "That doesn't look like an Anthropic key. It should start with sk-ant-"
            else -> "\u2713 Key saved: ${saved.take(10)}\u2026${saved.takeLast(4)} (${saved.length} characters)"
        }
        keyStatus.setTextColor(if (hasKey) C.DONE else C.MUTED)

        val enabled = Settings.Secure.getString(contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
        val on = enabled.contains("$packageName/")
        a11yStatus.text = if (on) "✓ Sky is on. Look for the round bubble on the right edge of your screen."
                          else "Sky is off."
        a11yStatus.setTextColor(if (on) C.DONE else C.MUTED)

        val mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        micStatus.text = if (mic) "✓ Microphone allowed" else "Microphone not allowed yet"
        micStatus.setTextColor(if (mic) C.DONE else C.MUTED)

        val linked = Prefs.of(this).getString(Prefs.LINK, "").orEmpty().length >= 12
        linkStatus.text = if (linked) "✓ Linked. Try: “On my PC, open Photoshop”"
                          else "Not linked"
        linkStatus.setTextColor(if (linked) C.DONE else C.MUTED)
    }

    // ----- small UI helpers -----
    private fun label(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setPadding(0, px(4), 0, px(4))
    }

    private fun heading(t: String) = label(t, 18f, C.TEXT, bold = true).apply {
        setPadding(0, px(26), 0, px(8))
    }

    private fun box(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = px(12).toFloat()
        setStroke(px(1), C.EDGE)
    }

    private fun button(t: String, onClick: () -> Unit) = TextView(this).apply {
        text = t
        textSize = 16f
        setTextColor(C.TEXT)
        gravity = Gravity.CENTER
        typeface = Typeface.DEFAULT_BOLD
        background = GradientDrawable().apply {
            setColor(C.A)
            cornerRadius = px(24).toFloat()
        }
        setPadding(px(18), px(14), px(18), px(14))
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(12) }
        setOnClickListener { onClick() }
    }
}
