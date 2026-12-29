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
class VoiceLoader private constructor(private val context: Context) {
    interface Observer {
        /** states is empty if the phone has no usable text-to-speech. */
        fun onVoices(states: Map<String, VoiceState>, loading: String?, end: End?)
    }
    enum class End { FINISHED, INCOMPLETE, NO_NETWORK, CANCELLED }

    /** The screen, if one is open. Loading goes on without it. Main thread only. */
    private var observer: Observer? = null
    private var lastEnd: End? = null

    fun attach(o: Observer) { observer = o }

    /** The screen is gone; the speech service is released unless it is still loading. */
    fun detach(o: Observer) {
        if (observer !== o) return
        observer = null
        if (!running) close()
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val ready = CountDownLatch(1)
    @Volatile private var usable = false
    @Volatile private var closed = false
    @Volatile private var cancelled = false
    @Volatile var running = false
        private set

    private val tts = TextToSpeech(
        context,
        { status -> usable = status == TextToSpeech.SUCCESS; ready.countDown() },
        speechEngine(context),
    )

    fun refresh() { if (!closed) worker.execute { tell(loadingNow, null) } }

    fun load(allowMetered: Boolean) {
        if (running || closed) return
        running = true
        cancelled = false
        lastEnd = null
        worker.execute {
            val end = try { loadAll(allowMetered) } catch (e: RuntimeException) { End.INCOMPLETE }
            loadingNow = null
            running = false
            main.post { lastEnd = end }
            tell(null, end)
            main.post { if (observer == null && !running) close() }
        }
    }

    fun cancel() { cancelled = true }

    private fun close() {
        if (closed) return
        if (instance === this) instance = null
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
        main.post { if (!closed) observer?.onVoices(states, loading, end ?: lastEnd.takeIf { loading == null }) }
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
            loadingNow = language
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

    companion object {
        @Volatile private var instance: VoiceLoader? = null

        /** Language being loaded, for the notification. */
        @Volatile var loadingNow: String? = null
            private set

        val anyRunning: Boolean get() = instance?.running == true

        /** Main thread only. */
        fun get(context: Context): VoiceLoader =
            instance ?: VoiceLoader(context.applicationContext).also { instance = it }

        fun cancelRunning() { instance?.cancel() }
    }

    private fun networkAllowed(allowMetered: Boolean) = when (currentNetwork(context)) {
        Network.WIFI -> true
        Network.METERED -> allowMetered
        Network.NONE -> false
    }
}
