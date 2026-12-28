package de.thailive.translator

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import de.thailive.translator.core.ConversationListener
import de.thailive.translator.core.DeviceChoice
import de.thailive.translator.core.HybridTranscriber
import de.thailive.translator.core.Languages
import de.thailive.translator.core.Microphone
import de.thailive.translator.core.Output
import de.thailive.translator.core.Phase
import de.thailive.translator.core.Problem
import de.thailive.translator.core.QualityTranslator
import de.thailive.translator.core.RouteNotice
import de.thailive.translator.core.RoutePlan
import de.thailive.translator.core.Suspension
import de.thailive.translator.core.TextTranslator
import de.thailive.translator.core.Transcriber
import de.thailive.translator.core.Turn
import de.thailive.translator.device.BetterTranslation
import de.thailive.translator.device.CarBluetooth
import de.thailive.translator.device.LiveSession
import de.thailive.translator.device.MlKitTranslator
import de.thailive.translator.device.PackDownloads
import de.thailive.translator.device.Settings
import de.thailive.translator.device.ThaiZipformer
import de.thailive.translator.device.WhisperTranscriber
import de.thailive.translator.device.betterModelFile
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var settings: Settings
    private var session: LiveSession? = null
    private var quality: QualityTranslator? = null
    private var preparing = 0
    private var phase = Phase.LISTENING
    private var routeText: String? = null

    private fun text(id: Int) = findViewById<View>(id) as TextView

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Settings.localized(base))

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        settings = Settings(this)
        volumeControlStream = AudioManager.STREAM_MUSIC
        setContentView(R.layout.main)
        arrange(resources.configuration)
        findViewById<View>(R.id.start).setOnClickListener { if (session != null || preparing > 0) stop() else begin() }
        findViewById<View>(R.id.settings).setOnClickListener { openSettings() }
        findViewById<View>(R.id.language).setOnClickListener {
            stop()
            settings.uiLanguage = if (settings.uiLanguage == "th") "de" else "th"
            recreate()
        }
        findViewById<View>(R.id.microphone).setOnClickListener { choose(R.string.microphone, settings.microphone) { settings.microphone = it } }
        findViewById<View>(R.id.output).setOnClickListener { choose(R.string.output, settings.output) { settings.output = it } }
        showIdle()
        showChoices()
        Thread({
            val ok = PackDownloads.essentialsInstalled(this, settings)
            runOnUiThread { if (!ok && !isFinishing && !isDestroyed && !PackDownloads.running) askForPacks() }
        }).start()
    }

    override fun onStart() { super.onStart(); session?.setVisible(true) }
    override fun onStop() { session?.setVisible(false); super.onStop() }
    override fun onDestroy() { stop(); super.onDestroy() }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        arrange(newConfig)
    }

    /** Side by side when the phone hangs sideways on the windscreen. */
    private fun arrange(configuration: Configuration) {
        val wide = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val panels = findViewById<View>(R.id.panels) as LinearLayout
        panels.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        for (id in intArrayOf(R.id.original_panel, R.id.translation_panel)) {
            val view = findViewById<View>(id)
            val p = view.layoutParams as LinearLayout.LayoutParams
            p.width = if (wide) 0 else LinearLayout.LayoutParams.MATCH_PARENT
            p.height = if (wide) LinearLayout.LayoutParams.MATCH_PARENT else 0
            view.layoutParams = p
        }
        val start = findViewById<View>(R.id.start)
        start.layoutParams = start.layoutParams.apply { height = dp(if (wide) 72 else 112) }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    // Start and stop

    private fun begin() {
        val wanted = ArrayList<String>()
        if (!granted(Manifest.permission.RECORD_AUDIO)) wanted.add(Manifest.permission.RECORD_AUDIO)
        val usesCar = settings.microphone != DeviceChoice.PHONE || settings.output != DeviceChoice.PHONE
        if (Build.VERSION.SDK_INT >= 31 && usesCar && !granted(BLUETOOTH_CONNECT)) wanted.add(BLUETOOTH_CONNECT)
        if (wanted.isEmpty()) prepare() else requestPermissions(wanted.toTypedArray(), 1)
    }

    private fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        // Bluetooth may be refused; the conversation then still works with what Android allows.
        if (granted(Manifest.permission.RECORD_AUDIO)) prepare() else notice(getString(R.string.mic_permission))
    }

    private fun prepare() {
        if (session != null || preparing > 0) return
        val run = nextRun++
        preparing = run
        notice(null)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        status(getString(R.string.loading))
        startButton(running = true)
        val app = applicationContext
        Thread({
            var missing = false
            var transcriber: Transcriber? = null
            var better: QualityTranslator? = null
            var betterBroken = false
            val baseline = MlKitTranslator()
            try {
                if (!PackDownloads.essentialsInstalled(this, settings)) missing = true
                else {
                    transcriber = HybridTranscriber(WhisperTranscriber.load(app, settings.model), ThaiZipformer.load(app))
                    if (settings.better && betterModelFile(app).exists()) {
                        val model = BetterTranslation.load(app)
                        if (model == null) betterBroken = true
                        else better = QualityTranslator(model, baseline, onGivenUp = {
                            runOnUiThread { notice(getString(R.string.better_given_up)) }
                        })
                    }
                }
            } catch (e: RuntimeException) {
                transcriber = null
            }
            runOnUiThread {
                if (preparing != run) { better?.close(); return@runOnUiThread }
                preparing = 0
                val t = transcriber
                when {
                    missing -> { stop(); askForPacks() }
                    t == null -> { stop(); notice(getString(R.string.load_failed)) }
                    else -> { quality = better; startSession(t, better ?: baseline); if (betterBroken) notice(getString(R.string.better_failed)) }
                }
            }
        }, "loading").start()
    }

    private fun startSession(transcriber: Transcriber, translator: TextTranslator) {
        val s = LiveSession(applicationContext, transcriber, translator, settings, conversation, routeStatus)
        session = s
        s.start()
    }

    private fun stop() {
        preparing = 0
        session?.stop()
        session = null
        quality?.close()
        quality = null
        routeText = null
        volumeControlStream = AudioManager.STREAM_MUSIC
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        text(R.id.devices).text = ""
        showIdle()
    }

    // What the conversation reports. These calls come from other threads.

    private fun ui(action: () -> Unit) = runOnUiThread { if (session != null) action() }

    private val conversation = object : ConversationListener {
        override fun onPhase(phase: Phase) = ui {
            this@MainActivity.phase = phase
            showStatus()
        }

        override fun onOriginal(text: String, language: String) = ui {
            notice(null)
            show(R.id.original, R.id.original_panel, text)
            text(R.id.translation).text = ""
        }

        override fun onTurn(turn: Turn) = ui { show(R.id.translation, R.id.translation_panel, turn.translation) }

        override fun onProblem(problem: Problem) = ui {
            notice(
                when (problem) {
                    is Problem.UnsupportedLanguage -> getString(R.string.problem_unsupported, name(problem.language))
                    is Problem.MissingPack -> getString(R.string.problem_pack, name(problem.language))
                    is Problem.MissingVoice -> getString(R.string.problem_voice, name(problem.language))
                    is Problem.VoiceFailed -> getString(R.string.problem_voice_failed, name(problem.language))
                    is Problem.Failure -> getString(R.string.problem_general, problem.message)
                },
            )
        }
    }

    private val routeStatus = object : LiveSession.Status {
        private var microphone = ""
        private var output = ""

        override fun onRoute(plan: RoutePlan?, connecting: Boolean, suspendedBy: Suspension?) = ui {
            routeText = when {
                suspendedBy == Suspension.PHONE_CALL -> getString(R.string.paused_call)
                suspendedBy == Suspension.OTHER_AUDIO -> getString(R.string.paused_audio)
                connecting -> getString(R.string.connecting_car)
                else -> null
            }
            if (plan != null) {
                microphone = getString(if (plan.microphone == Microphone.CAR) R.string.device_car_plain else R.string.device_phone)
                output = getString(if (plan.output == Output.PHONE) R.string.device_phone else R.string.device_car_plain)
                volumeControlStream =
                    if (plan.output == Output.CAR_HANDS_FREE) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC
            }
            showStatus()
            showDevices()
        }

        override fun onNotice(notice: RouteNotice) = ui {
            notice(
                getString(
                    when (notice) {
                        RouteNotice.CAR_LOST -> R.string.notice_car_lost
                        RouteNotice.CAR_BACK -> R.string.notice_car_back
                        RouteNotice.LINK_FAILED -> R.string.notice_link_failed
                        RouteNotice.CAR_MIC_UNAVAILABLE -> R.string.notice_no_car_mic
                        RouteNotice.CAR_OUTPUT_UNAVAILABLE -> R.string.notice_no_car_output
                    },
                ),
            )
        }

        override fun onMicrophoneDevice(device: AudioDeviceInfo?) = ui { device?.let { microphone = name(it) }; showDevices() }
        override fun onOutputDevice(device: AudioDeviceInfo?) = ui { device?.let { output = name(it) }; showDevices() }
        override fun onMicrophoneFailure() = ui { stop(); notice(getString(R.string.mic_failed)) }

        private fun showDevices() { text(R.id.devices).text = getString(R.string.active_devices, microphone, output) }

        private fun name(device: AudioDeviceInfo): String = when {
            CarBluetooth.isBluetooth(device.type) -> getString(R.string.device_car, device.productName)
            device.type == AudioDeviceInfo.TYPE_BUILTIN_MIC || device.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER ||
                device.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> getString(R.string.device_phone)
            else -> getString(R.string.device_other)
        }
    }

    // Screen

    private fun name(language: String) = Languages.name(language, Locale.forLanguageTag(settings.uiLanguage))

    private fun show(id: Int, panel: Int, value: String) {
        text(id).text = value
        (findViewById<View>(panel) as ScrollView).scrollTo(0, 0)
    }

    private fun status(value: String) { text(R.id.status).text = value }

    private fun showStatus() = status(
        routeText ?: getString(
            when (phase) {
                Phase.LISTENING -> R.string.listening
                Phase.HEARING -> R.string.hearing
                Phase.TRANSCRIBING -> R.string.transcribing
                Phase.TRANSLATING -> R.string.translating
                Phase.SPEAKING -> R.string.speaking
            },
        ),
    )

    private fun showIdle() {
        phase = Phase.LISTENING
        status(getString(R.string.ready))
        startButton(running = false)
    }

    private fun startButton(running: Boolean) {
        val button = findViewById<View>(R.id.start) as Button
        button.setText(if (running) R.string.stop else R.string.start)
        button.setBackgroundColor(getColor(if (running) R.color.stop else R.color.accent))
    }

    private fun notice(value: String?) {
        text(R.id.notice).text = value ?: ""
        text(R.id.notice).visibility = if (value == null) View.GONE else View.VISIBLE
    }

    private fun label(choice: DeviceChoice) = getString(
        when (choice) {
            DeviceChoice.AUTO -> R.string.choice_auto
            DeviceChoice.PHONE -> R.string.choice_phone
            DeviceChoice.CAR -> R.string.choice_car
        },
    )

    private fun showChoices() {
        text(R.id.microphone).text = "${getString(R.string.microphone)}: ${label(settings.microphone)}"
        text(R.id.output).text = "${getString(R.string.output)}: ${label(settings.output)}"
    }

    private fun choose(title: Int, current: DeviceChoice, store: (DeviceChoice) -> Unit) {
        val all = DeviceChoice.values()
        AlertDialog.Builder(this)
            .setTitle(title)
            .setSingleChoiceItems(all.map { label(it) }.toTypedArray(), all.indexOf(current)) { dialog, index ->
                dialog.dismiss()
                store(all[index])
                showChoices()
                notice(null)
                session?.choose(settings.microphone, settings.output)
            }
            .show()
    }

    private fun askForPacks() {
        AlertDialog.Builder(this)
            .setMessage(R.string.packs_needed)
            .setPositiveButton(R.string.open_download) { _, _ -> openSettings() }
            .setNegativeButton(R.string.later, null)
            .show()
    }

    private fun openSettings() {
        stop()
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    private companion object {
        const val BLUETOOTH_CONNECT = "android.permission.BLUETOOTH_CONNECT"
        var nextRun = 1
    }
}
