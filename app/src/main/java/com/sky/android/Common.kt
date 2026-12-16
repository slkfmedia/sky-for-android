package com.sky.android

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color

object C {
    val BG = Color.parseColor("#101015")
    val PILL = Color.parseColor("#17171D")
    val EDGE = Color.parseColor("#33333F")
    val TEXT = Color.parseColor("#ECECF1")
    val MUTED = Color.parseColor("#8B8B99")
    val IDLE = Color.parseColor("#7C7C92")
    val A = Color.parseColor("#8B5CF6")
    val B = Color.parseColor("#22D3EE")
    val DONE = Color.parseColor("#34D399")
    val ERR = Color.parseColor("#F87171")
}

object Prefs {
    const val KEY = "api_key"
    const val AUTOPILOT = "autopilot"
    const val LINK = "link_code"
    const val WAKE = "wake"
    const val ASLEEP = "asleep"
    const val SMART = "smart"
    const val LAST_ERROR = "last_error"
    const val HISTORY = "history"
    const val NOTES = "notes"
    /** Anthropic keys only use letters, numbers, - and _. Strip anything else a paste added. */
    fun cleanKey(raw: String) = raw.filter { it.isLetterOrDigit() || it == '-' || it == '_' }

    fun of(c: Context): SharedPreferences = c.getSharedPreferences("sky", Context.MODE_PRIVATE)
}
