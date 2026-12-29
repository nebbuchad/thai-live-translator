package de.thailive.translator.device

import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import de.thailive.translator.core.VoiceInfo
import de.thailive.translator.core.VoiceState
import de.thailive.translator.core.Voices
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private const val GOOGLE_TTS = "com.google.android.tts"

/** Google's voices cover the most languages; null means the phone's own default. */
fun speechEngine(context: Context): String? = try {
    context.packageManager.getPackageInfo(GOOGLE_TTS, 0)
    GOOGLE_TTS
} catch (e: PackageManager.NameNotFoundException) {
    null
}

fun Voice.info() = VoiceInfo(
    id = name,
    language = locale.language,
    region = locale.country,
    needsNetwork = isNetworkConnectionRequired,
    installed = features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true,
    quality = quality,
)

/** Some engines throw or return null instead of an empty list. */
fun TextToSpeech.voiceList(): List<Voice> = try { voices?.filterNotNull().orEmpty() } catch (e: RuntimeException) { emptyList() }

/**
 * Shows which voices are on the phone and downloads the missing ones. Android
 * has no download call: selecting a voice that is not installed starts it, so
 * this selects one voice after the other and watches until it is there.
 */
class VoiceLoader(private val context: Context, private val observer: Observer) {
    interface Observer {
        /** states is empty if the phone has no usable text-to-speech. */
        fun onVoices(states: Map<String, VoiceState>, loading: String?, end: End?)
    }
    enum class End { FINISHED, INCOMPLETE, NO_NETWORK, CANCELLED }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val ready = CountDownLatch(1)
    @Volatile private var usable = false
    @Volatile private var closed = false
    @Volatile private var cancelled = false
    @Volatile var running = false
        private set

    private val tts = TextToSpeech(
        context.applicationContext,
        { status -> usable = status == TextToSpeech.SUCCESS; ready.countDown() },
        speechEngine(context),
    )

    fun refresh() { if (!running && !closed) worker.execute { tell(null, null) } }

    fun load(allowMetered: Boolean) {
        if (running || closed) return
        running = true
        cancelled = false
        worker.execute {
            val end = loadAll(allowMetered)
            running = false
            tell(null, end)
        }
    }

    fun cancel() { cancelled = true }

    fun close() {
        closed = true
        cancelled = true
        worker.shutdown()
        tts.shutdown()
    }

    private fun current(): List<Voice> =
        if (closed || !ready.await(10, TimeUnit.SECONDS) || !usable) emptyList() else tts.voiceList()

    private fun states(): Map<String, VoiceState> {
        val infos = current().map { it.info() }
        return if (infos.isEmpty()) emptyMap() else Voices.WANTED.associateWith { Voices.state(infos, it) }
    }

    private fun tell(loading: String?, end: End?) {
        val states = states()
        main.post { if (!closed) observer.onVoices(states, loading, end) }
    }

    private fun loadAll(allowMetered: Boolean): End {
        var failed = 0
        var inARow = 0
        for (language in Voices.WANTED) {
            if (cancelled) return End.CANCELLED
            val voices = current()
            val infos = voices.map { it.info() }
            if (Voices.state(infos, language) != VoiceState.LOADABLE) continue
            val id = Voices.loadable(infos, language)?.id ?: continue
            if (!networkAllowed(allowMetered)) return End.NO_NETWORK
            tell(language, null)
            // The result is not checked: for a missing voice it may be an error although the download starts.
            voices.firstOrNull { it.name == id }?.let { tts.setVoice(it) }
            if (waitFor(language, allowMetered)) inARow = 0
            else {
                if (cancelled) return End.CANCELLED
                failed++
                // The speech service does not react; waiting for fifty more languages would not help.
                if (++inARow == 3) return End.INCOMPLETE
            }
        }
        return if (failed == 0) End.FINISHED else End.INCOMPLETE
    }

    private fun waitFor(language: String, allowMetered: Boolean): Boolean {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(90)
        while (System.nanoTime() < end && !cancelled && networkAllowed(allowMetered)) {
            Thread.sleep(1500)
            if (Voices.ready(current().map { it.info() }, language) != null) return true
        }
        return false
    }

    private fun networkAllowed(allowMetered: Boolean) = when (currentNetwork(context)) {
        Network.WIFI -> true
        Network.METERED -> allowMetered
        Network.NONE -> false
    }
}
