package com.sky.android

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice

/** Sky's voice choices: different people and vibes, built from the phone's best voices. */
object Voices {
    data class Preset(val name: String, val female: Boolean, val country: String,
                      val pitch: Float, val rate: Float)

    val ALL = listOf(
        Preset("Sky (default)", true, "US", 1.0f, 1.05f),
        Preset("KITT-style", false, "GB", 0.9f, 0.94f),
        Preset("Smooth guy", false, "US", 0.92f, 1.0f),
        Preset("Deep movie trailer", false, "US", 0.68f, 0.9f),
        Preset("Fast rapper", false, "US", 0.95f, 1.4f),
        Preset("Laid-back", false, "US", 0.85f, 0.88f),
        Preset("British gent", false, "GB", 0.95f, 1.0f),
        Preset("Aussie mate", false, "AU", 1.0f, 1.05f),
        Preset("Sweet", true, "US", 1.18f, 1.0f),
        Preset("Sultry", true, "US", 0.82f, 0.86f),
        Preset("Fierce", true, "US", 0.95f, 1.28f),
        Preset("Cheerful", true, "US", 1.12f, 1.15f),
        Preset("British lady", true, "GB", 1.0f, 1.0f),
        Preset("Aussie lady", true, "AU", 1.05f, 1.05f),
    )

    // Google's voice codes, by whether they sound male or female.
    private val MALE = setOf("iol", "iom", "tpd", "gbb", "gbd", "rjs", "aub", "aud")
    private val FEMALE = setOf("sfg", "iob", "iog", "tpc", "tpf", "gba", "gbc", "gbg", "afh", "aua", "auc")

    fun current(c: Context): Preset {
        val n = Prefs.of(c).getString(Prefs.VOICE, ALL[0].name)
        return ALL.firstOrNull { it.name == n } ?: ALL[0]
    }

    fun find(name: String): Preset? =
        ALL.firstOrNull { it.name.equals(name, true) } ?: ALL.firstOrNull { it.name.contains(name, true) }

    fun choose(c: Context, p: Preset) = Prefs.of(c).edit().putString(Prefs.VOICE, p.name).apply()

    private fun code(v: Voice) = Regex("-x-([a-z]{3})").find(v.name.lowercase())?.groupValues?.get(1)

    fun apply(tts: TextToSpeech, c: Context) {
        val p = current(c)
        try {
            val ok = tts.voices?.filter {
                it.locale.language == "en" &&
                    !it.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
            }.orEmpty()
            fun score(v: Voice): Int {
                val cd = code(v)
                val sexMatch = when {
                    cd == null -> 0
                    p.female && cd in FEMALE -> 40
                    !p.female && cd in MALE -> 40
                    else -> -40
                }
                return sexMatch + (if (v.locale.country == p.country) 30 else 0) +
                    v.quality / 10 + (if (v.isNetworkConnectionRequired) 15 else 0) - v.latency / 100
            }
            ok.maxByOrNull { score(it) }?.let { tts.voice = it }
            tts.setPitch(p.pitch)
            tts.setSpeechRate(p.rate)
        } catch (_: Exception) { }
    }
}
