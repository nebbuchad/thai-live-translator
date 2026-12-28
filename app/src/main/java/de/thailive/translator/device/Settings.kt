package de.thailive.translator.device

import android.app.ActivityManager
import android.content.Context
import android.content.res.Configuration
import de.thailive.translator.core.BetterModel
import de.thailive.translator.core.DeviceChoice
import de.thailive.translator.core.SpeechModel
import de.thailive.translator.core.UtteranceSegmenter
import java.util.Locale

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val totalMemory: Long = ActivityManager.MemoryInfo().also {
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(it)
    }.totalMem

    var silenceMs: Int
        get() = prefs.getInt("silenceMs", UtteranceSegmenter.DEFAULT_SILENCE_MS)
        set(v) = prefs.edit().putInt("silenceMs", v).apply()

    var echoTailMs: Int
        get() = prefs.getInt("echoTailMs", 800)
        set(v) = prefs.edit().putInt("echoTailMs", v).apply()

    var microphone: DeviceChoice
        get() = choice("microphone")
        set(v) = prefs.edit().putString("microphone", v.name).apply()

    var output: DeviceChoice
        get() = choice("output")
        set(v) = prefs.edit().putString("output", v.name).apply()

    var model: SpeechModel
        get() = SpeechModel.byId(prefs.getString("model", null)) ?: SpeechModel.recommendedFor(totalMemory)
        set(v) = prefs.edit().putString("model", v.id).apply()

    /** The bigger translation model needs memory and a build that contains it. */
    val betterPossible: Boolean get() = BetterModel.runsOn(totalMemory) && LlamaModel.available

    var better: Boolean
        get() = betterPossible && prefs.getBoolean("better", true)
        set(v) = prefs.edit().putBoolean("better", v).apply()

    /** "de" or "th" */
    var uiLanguage: String
        get() = prefs.getString("uiLanguage", null) ?: if (Locale.getDefault().language == "th") "th" else "de"
        set(v) { prefs.edit().putString("uiLanguage", v).commit() }

    private fun choice(key: String) =
        DeviceChoice.values().firstOrNull { it.name == prefs.getString(key, null) } ?: DeviceChoice.AUTO

    companion object {
        /** Context whose texts are in the chosen language. */
        fun localized(base: Context): Context {
            val configuration = Configuration(base.resources.configuration)
            configuration.setLocale(Locale.forLanguageTag(Settings(base).uiLanguage))
            return base.createConfigurationContext(configuration)
        }
    }
}
