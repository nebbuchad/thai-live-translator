package de.thailive.translator

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.ProgressBar
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import de.thailive.translator.core.InstallProgress
import de.thailive.translator.core.InstallSummary
import de.thailive.translator.core.MicTest
import de.thailive.translator.core.MicTestResult
import de.thailive.translator.core.Microphone
import de.thailive.translator.core.PackError
import de.thailive.translator.core.SpeechModel
import de.thailive.translator.core.StorageCheck
import de.thailive.translator.device.MicTester
import de.thailive.translator.device.Network
import de.thailive.translator.device.PackDownloads
import de.thailive.translator.device.Settings
import de.thailive.translator.device.currentNetwork
import java.util.Locale

class SettingsActivity : Activity(), PackDownloads.Observer, MicTester.Events {
    private lateinit var settings: Settings
    private lateinit var tester: MicTester
    private val results = HashMap<Microphone, String>()
    private val measured = HashMap<Microphone, MicTestResult>()
    private var wantedTest = Microphone.PHONE
    private var check = 0

    private fun text(id: Int) = findViewById<View>(id) as TextView
    private fun bar(id: Int) = findViewById<View>(id) as ProgressBar

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Settings.localized(base))

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        settings = Settings(this)
        tester = MicTester(this, this)
        setContentView(R.layout.settings)
        findViewById<View>(R.id.back).setOnClickListener { finish() }
        findViewById<View>(R.id.download).setOnClickListener { if (PackDownloads.running) PackDownloads.cancel() else askAndDownload() }
        findViewById<View>(R.id.voices).setOnClickListener { openVoices() }
        findViewById<View>(R.id.test_phone).setOnClickListener { test(Microphone.PHONE) }
        findViewById<View>(R.id.test_car).setOnClickListener { test(Microphone.CAR) }

        val better = findViewById<View>(R.id.better) as CheckBox
        better.isEnabled = settings.betterPossible
        better.isChecked = settings.better
        better.setOnCheckedChangeListener { _, on -> settings.better = on; showSize() }
        findViewById<View>(R.id.better_note).visibility = if (settings.betterPossible) View.GONE else View.VISIBLE

        val model = findViewById<View>(R.id.model) as RadioGroup
        model.check(if (settings.model == SpeechModel.ACCURATE) R.id.model_accurate else R.id.model_fast)
        model.setOnCheckedChangeListener { _, id ->
            settings.model = if (id == R.id.model_accurate) SpeechModel.ACCURATE else SpeechModel.FAST
            showSize()
        }

        slider(R.id.silence, R.id.silence_label, R.string.silence_label, 1000, settings.silenceMs) { settings.silenceMs = it }
        slider(R.id.tail, R.id.tail_label, R.string.tail_label, 200, settings.echoTailMs) { settings.echoTailMs = it }
    }

    override fun onStart() {
        super.onStart()
        PackDownloads.observer = this
        if (PackDownloads.running) PackDownloads.last?.let { onProgress(it) } else showSize()
        showRunning()
    }

    override fun onStop() {
        PackDownloads.observer = null
        tester.stop()
        super.onStop()
    }

    /** Steps of 0.1 seconds. */
    private fun slider(id: Int, labelId: Int, textId: Int, from: Int, value: Int, store: (Int) -> Unit) {
        val seek = findViewById<View>(id) as SeekBar
        fun label(ms: Int) { text(labelId).text = getString(textId, "%.1f".format(Locale.GERMAN, ms / 1000f)) }
        seek.progress = (value - from) / 100
        label(value)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, user: Boolean) {
                val ms = from + progress * 100
                label(ms)
                if (user) store(ms)
            }
            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
        })
    }

    // Downloads

    private fun size(bytes: Long) = "%.1f GB".format(Locale.GERMAN, bytes / 1e9)

    /** Counts what is missing in the background, then calls [then] on the main thread. */
    private fun measure(then: (needed: Long) -> Unit) {
        val run = ++check
        text(R.id.size).setText(R.string.download_checking)
        Thread({
            val needed = StorageCheck.remainingBytes(PackDownloads.packs(this, settings, true))
            runOnUiThread { if (run == check && !isDestroyed) then(needed) }
        }).start()
    }

    private fun showSize() = measure { showSizeText(it) }

    private fun askAndDownload() = measure { needed ->
        showSizeText(needed)
        val missing = StorageCheck.missingBytes(needed, filesDir.usableSpace)
        when {
            needed == 0L -> Unit
            missing > 0 -> state(getString(R.string.no_space, size(missing)))
            else -> when (currentNetwork(this)) {
                Network.NONE -> state(getString(R.string.no_network))
                Network.WIFI -> download(wifiOnly = true)
                Network.METERED -> AlertDialog.Builder(this)
                    .setMessage(getString(R.string.metered_question, size(needed)))
                    .setPositiveButton(R.string.download_anyway) { _, _ -> download(wifiOnly = false) }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }
    }

    private fun showSizeText(needed: Long) {
        text(R.id.size).text =
            if (needed == 0L) getString(R.string.download_done)
            else getString(R.string.download_size, size(needed), size(filesDir.usableSpace))
    }

    private fun download(wifiOnly: Boolean) {
        PackDownloads.start(PackDownloads.packs(Settings.localized(applicationContext), settings, wifiOnly))
        state(getString(R.string.download_keep_open))
        showRunning()
    }

    private fun state(value: String) { text(R.id.download_state).text = value }

    private fun showRunning() {
        val running = PackDownloads.running
        text(R.id.download).setText(if (running) R.string.cancel else R.string.download_all)
        findViewById<View>(R.id.progress).visibility = if (running) View.VISIBLE else View.GONE
        for (id in intArrayOf(R.id.model_accurate, R.id.model_fast)) findViewById<View>(id).isEnabled = !running
        findViewById<View>(R.id.better).isEnabled = !running && settings.betterPossible
        if (running) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onProgress(progress: InstallProgress) {
        bar(R.id.progress).progress = (progress.overall * 1000).toInt()
        val number = progress.done + 1
        val percent = if (progress.currentFraction > 0) " ${(progress.currentFraction * 100).toInt()} %" else ""
        val line =
            if (progress.attempt > 1) getString(R.string.download_retry, number, progress.total, progress.current + percent, progress.attempt)
            else getString(R.string.download_progress, number, progress.total, progress.current + percent)
        state(line + "\n" + getString(R.string.download_keep_open))
    }

    override fun onFinished(summary: InstallSummary) {
        showRunning()
        state(
            when {
                summary.cancelled -> getString(R.string.download_cancelled)
                summary.complete -> getString(R.string.download_done)
                else -> getString(R.string.download_failed, summary.failed.size, reason(summary.lastError)) +
                    (summary.lastDetail?.let { "\n($it)" } ?: "")
            },
        )
        showSize()
    }

    private fun reason(error: PackError?) = getString(
        when (error) {
            PackError.OFFLINE -> R.string.error_offline
            PackError.SERVER -> R.string.error_server
            PackError.LOGIN_REQUIRED -> R.string.error_login
            PackError.INTERRUPTED -> R.string.error_interrupted
            PackError.CHECKSUM -> R.string.error_checksum
            PackError.NOT_SAVED -> R.string.error_not_saved
            PackError.CANCELLED, PackError.OTHER, null -> R.string.error_other
        },
    )

    // Voices

    private fun openVoices() {
        for (action in arrayOf("com.android.settings.TTS_SETTINGS", android.provider.Settings.ACTION_SETTINGS)) {
            try {
                startActivity(Intent(action))
                Toast.makeText(this, R.string.voices_failed, Toast.LENGTH_LONG).show()
                return
            } catch (e: ActivityNotFoundException) {
                continue
            }
        }
    }

    // Microphone test

    private fun test(microphone: Microphone) {
        wantedTest = microphone
        val wanted = ArrayList<String>()
        if (!granted(Manifest.permission.RECORD_AUDIO)) wanted.add(Manifest.permission.RECORD_AUDIO)
        if (microphone == Microphone.CAR && Build.VERSION.SDK_INT >= 31 && !granted(BLUETOOTH_CONNECT)) wanted.add(BLUETOOTH_CONNECT)
        if (wanted.isEmpty()) tester.start(microphone) else requestPermissions(wanted.toTypedArray(), 1)
    }

    private fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, grants: IntArray) {
        if (granted(Manifest.permission.RECORD_AUDIO)) tester.start(wantedTest)
        else text(R.id.test_result).setText(R.string.mic_permission)
    }

    override fun onConnecting() = text(R.id.test_result).setText(R.string.connecting_car)

    override fun onLevel(db: Float) {
        // From -65 dB (quiet) to -5 dB (very loud).
        bar(R.id.level).progress = (db + 65).toInt().coerceIn(0, 60)
        text(R.id.test_result).setText(R.string.test_speak)
    }

    override fun onResult(microphone: Microphone, result: MicTestResult) {
        measured[microphone] = result
        results[microphone] =
            if (result.heardSpeech) getString(R.string.test_result, name(microphone), result.clearnessDb.toInt())
            else getString(R.string.test_nothing, name(microphone))
        showResults()
    }

    override fun onUnavailable(microphone: Microphone) {
        measured.remove(microphone)
        results[microphone] = getString(R.string.test_unavailable, name(microphone))
        showResults()
    }

    private fun name(m: Microphone) = getString(if (m == Microphone.CAR) R.string.device_car_plain else R.string.device_phone)

    private fun showResults() {
        bar(R.id.level).progress = 0
        val lines = ArrayList<String>()
        Microphone.values().mapNotNullTo(lines) { results[it] }
        val phone = measured[Microphone.PHONE]
        val car = measured[Microphone.CAR]
        if (phone != null && car != null) {
            val better = MicTest.better(phone, car)
            lines.add(if (better == null) getString(R.string.test_equal) else getString(R.string.test_better, name(better)))
        }
        text(R.id.test_result).text = lines.joinToString("\n")
    }

    private companion object { const val BLUETOOTH_CONNECT = "android.permission.BLUETOOTH_CONNECT" }
}
