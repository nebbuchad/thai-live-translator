package de.thailive.translator.device

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import de.thailive.translator.core.Microphone
import de.thailive.translator.core.Resampler
import de.thailive.translator.core.WindowBuffer

/** Reads one microphone on its own thread until [close]. */
class MicCapture(
    private val context: Context,
    private val microphone: Microphone,
    /** False while the app speaks: audio is read but thrown away. */
    private val wantsAudio: () -> Boolean,
    private val onWindow: (window: FloatArray, probability: Float) -> Unit,
    /** Which microphone Android really uses; null if unknown. */
    private val onDevice: (AudioDeviceInfo?) -> Unit,
    private val onFailure: () -> Unit,
) {
    @Volatile private var open = true

    fun start() { Thread({ run() }, "microphone").start() }

    /** Returns at once; the thread ends after its current read. */
    fun close() { open = false }

    private fun run() {
        var record: AudioRecord? = null
        var detector: SpeechDetector? = null
        try {
            detector = SpeechDetector(context)
            // Android converts to 16 kHz itself on most phones. If it refuses, take
            // what the device offers and convert here.
            var rate = 0
            for (candidate in intArrayOf(16_000, 8_000, 48_000)) {
                record = createRecord(candidate)
                if (record != null) { rate = candidate; break }
            }
            val r = checkNotNull(record) { "no microphone" }
            r.startRecording()
            check(r.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "microphone in use" }

            val resampler = Resampler(rate)
            val windows = WindowBuffer()
            val raw = ShortArray(rate / 50)
            var wasDeaf = false
            var reads = 0
            while (open) {
                val n = r.read(raw, 0, raw.size)
                check(n >= 0) { "microphone gone" }
                if (n == 0) continue
                if (reads++ % 50 == 5) onDevice(r.routedDevice)
                if (!wantsAudio()) { wasDeaf = true; continue }
                if (wasDeaf) { detector.reset(); wasDeaf = false }
                val samples = resampler.process(FloatArray(n) { raw[it] / 32768f })
                windows.add(samples) { if (open) onWindow(it, detector.probability(it)) }
            }
        } catch (e: RuntimeException) {
            if (open) onFailure()
        } finally {
            try { record?.stop() } catch (_: IllegalStateException) {}
            record?.release()
            detector?.release()
        }
    }

    @SuppressLint("MissingPermission") // asked for before Start in MainActivity and SettingsActivity
    private fun createRecord(rate: Int): AudioRecord? {
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return null
        val source = if (microphone == Microphone.CAR) MediaRecorder.AudioSource.VOICE_COMMUNICATION
        else MediaRecorder.AudioSource.VOICE_RECOGNITION
        val record = try {
            AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min * 2, rate * 2))
        } catch (e: IllegalArgumentException) {
            return null
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) { record.release(); return null }
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val preferred = audio.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull {
            if (microphone == Microphone.CAR) CarBluetooth.isHandsFree(it.type) else it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC
        }
        if (preferred != null) record.setPreferredDevice(preferred)
        return record
    }
}
