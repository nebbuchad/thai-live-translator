package de.thailive.translator.device

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import de.thailive.translator.core.Languages
import de.thailive.translator.core.Output
import de.thailive.translator.core.SpeechResult
import de.thailive.translator.core.VoiceInfo
import de.thailive.translator.core.VoiceOutput
import de.thailive.translator.core.Voices
import de.thailive.translator.core.WavAudio
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Lets the phone's text-to-speech write the sentence to a file and plays that
 * file itself. Only this way can the output be sent to a chosen device and the
 * exact end of the playback be known.
 */
class Speaker(
    private val context: Context,
    private val output: () -> Output,
    private val onDevice: (AudioDeviceInfo?) -> Unit,
) : VoiceOutput {
    private val ready = CountDownLatch(1)
    @Volatile private var usable = false
    @Volatile private var pending: Pair<String, CountDownLatch>? = null
    @Volatile private var synthesized = false
    private var counter = 0
    private val chosen = HashMap<String, Voice>()

    private val tts: TextToSpeech = TextToSpeech(
        context.applicationContext,
        { status -> usable = status == TextToSpeech.SUCCESS; ready.countDown() },
        speechEngine(context),
    )

    init {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) = finished(id, true)
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) = finished(id, false)
            override fun onError(id: String?, errorCode: Int) = finished(id, false)
            private fun finished(id: String?, ok: Boolean) {
                pending?.takeIf { it.first == id }?.let { synthesized = ok; it.second.countDown() }
            }
        })
    }

    override fun speak(text: String, language: String, stopped: () -> Boolean): SpeechResult {
        if (!ready.await(10, TimeUnit.SECONDS) || !usable) return SpeechResult.FAILED
        if (!chooseVoice(language)) return SpeechResult.VOICE_MISSING

        val file = File(context.cacheDir, "speech.wav")
        file.delete()
        val id = "t${counter++}"
        val done = CountDownLatch(1)
        synthesized = false
        pending = id to done
        val limited = text.take(TextToSpeech.getMaxSpeechInputLength() - 1)
        if (tts.synthesizeToFile(limited, Bundle(), file, id) != TextToSpeech.SUCCESS) return SpeechResult.FAILED
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
        while (!done.await(50, TimeUnit.MILLISECONDS)) {
            if (stopped()) { tts.stop(); return SpeechResult.INTERRUPTED }
            if (System.nanoTime() > end) return SpeechResult.FAILED
        }
        if (!synthesized) return SpeechResult.FAILED
        val wav = WavAudio.parse(file.readBytes()) ?: return SpeechResult.FAILED
        file.delete()
        return play(wav, stopped)
    }

    /**
     * Takes the voice of the language just detected, if possible one that works
     * without internet. A voice that is missing is requested for the next time.
     */
    private fun chooseVoice(language: String): Boolean {
        chosen[language]?.let { if (tts.setVoice(it) == TextToSpeech.SUCCESS) return true }
        val voices = tts.voiceList()
        val infos = voices.map { it.info() }
        fun use(info: VoiceInfo?): Voice? =
            voices.firstOrNull { it.name == info?.id }?.takeIf { tts.setVoice(it) == TextToSpeech.SUCCESS }

        use(Voices.ready(infos, language))?.let { chosen[language] = it; return true }
        if (!Voices.known(infos, language)) {
            return tts.setLanguage(Locale.forLanguageTag(Languages.speechTag(language))) >= TextToSpeech.LANG_AVAILABLE
        }
        if (currentNetwork(context) == Network.NONE) return false
        use(Voices.loadable(infos, language)) // selecting it starts the download
        return use(Voices.online(infos, language)) != null
    }

    private fun play(wav: WavAudio, stopped: () -> Boolean): SpeechResult {
        val target = output()
        // Bluetooth wakes up slowly and would swallow the first syllable.
        val lead = if (target == Output.PHONE) 0 else wav.sampleRate / 4 * wav.channels
        val samples = ShortArray(lead) + wav.samples
        val frames = samples.size / wav.channels
        val mask = if (wav.channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val min = AudioTrack.getMinBufferSize(wav.sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return SpeechResult.FAILED
        val track = AudioTrack(
            AudioAttributes.Builder()
                .setUsage(
                    if (target == Output.CAR_HANDS_FREE) AudioAttributes.USAGE_VOICE_COMMUNICATION
                    else AudioAttributes.USAGE_MEDIA,
                )
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
            AudioFormat.Builder().setSampleRate(wav.sampleRate).setChannelMask(mask)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build(),
            min * 2, AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE,
        )
        try {
            if (track.state != AudioTrack.STATE_INITIALIZED) return SpeechResult.FAILED
            deviceFor(target)?.let { track.setPreferredDevice(it) }
            track.play()
            var written = 0
            var reported = false
            val step = wav.sampleRate / 10 * wav.channels
            while (written < samples.size) {
                if (stopped()) return interrupt(track)
                val n = track.write(samples, written, minOf(step, samples.size - written))
                if (n < 0) return SpeechResult.FAILED
                written += n
                if (!reported) track.routedDevice?.let { onDevice(it); reported = true }
            }
            track.stop() // plays the rest of the buffer
            val end = System.nanoTime() + 1_000_000_000L * frames / wav.sampleRate + 2_000_000_000L
            while (track.playbackHeadPosition < frames && System.nanoTime() < end) {
                // After the end some phones reset the position to zero.
                if (track.playbackHeadPosition == 0 && written > step * 5) break
                if (stopped()) return interrupt(track)
                Thread.sleep(20)
            }
            return SpeechResult.SPOKEN
        } finally {
            track.release()
        }
    }

    private fun interrupt(track: AudioTrack): SpeechResult {
        track.pause()
        track.flush()
        return SpeechResult.INTERRUPTED
    }

    /** The hands-free link chooses its own device, so nothing is forced there. */
    private fun deviceFor(target: Output): AudioDeviceInfo? {
        val type = when (target) {
            Output.PHONE -> AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            Output.CAR_MEDIA -> AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
            Output.CAR_HANDS_FREE -> return null
        }
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == type }
    }

    fun shutdown() = tts.shutdown()
}
