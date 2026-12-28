package de.thailive.translator.device

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import de.thailive.translator.core.CarAudio
import de.thailive.translator.core.ConversationEngine
import de.thailive.translator.core.ConversationListener
import de.thailive.translator.core.DeviceChoice
import de.thailive.translator.core.Output
import de.thailive.translator.core.RouteAction
import de.thailive.translator.core.RouteNotice
import de.thailive.translator.core.RoutePlan
import de.thailive.translator.core.RouteSession
import de.thailive.translator.core.Suspension
import de.thailive.translator.core.TextTranslator
import de.thailive.translator.core.Transcriber

/** One conversation from Start to Stop: ties routing, microphone and engine together. Main thread only. */
class LiveSession(
    private val context: Context,
    transcriber: Transcriber,
    translator: TextTranslator,
    settings: Settings,
    conversation: ConversationListener,
    private val status: Status,
) {
    interface Status {
        /** plan is null while connecting or paused. */
        fun onRoute(plan: RoutePlan?, connecting: Boolean, suspendedBy: Suspension?)
        fun onNotice(notice: RouteNotice)
        fun onMicrophoneDevice(device: AudioDeviceInfo?)
        fun onOutputDevice(device: AudioDeviceInfo?)
        fun onMicrophoneFailure()
    }

    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val main = Handler(Looper.getMainLooper())
    private var mic: MicCapture? = null
    private var ended = false
    private var ducked = false
    private var focusHeld = false
    @Volatile private var output = Output.PHONE

    private val bluetooth = CarBluetooth(context, object : CarBluetooth.Events {
        override fun onCarChanged(car: CarAudio) = carry { it.carChanged(car) }
        override fun onLinkConnected() = carry { it.linkConnected() }
        override fun onLinkLost() = carry { it.linkLost() }
        override fun onLinkTimedOut() = carry { it.linkTimedOut() }
    })
    private val route = RouteSession(settings.microphone, settings.output, bluetooth.available())
    private val speaker = Speaker(context, { output }, { d -> main.post { if (!ended) status.onOutputDevice(d) } })
    private val engine = ConversationEngine(
        transcriber, translator, speaker, conversation,
        silenceMs = settings.silenceMs, echoTailMs = { settings.echoTailMs.toLong() },
    )

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT -> {
                focusHeld = true
                ducked = false
                carry { it.resume(Suspension.OTHER_AUDIO) }
            }
            // A short announcement, e.g. navigation: do not listen, but keep the connection.
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> { ducked = true; updateEngine() }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> carry { it.suspend(Suspension.OTHER_AUDIO) }
            AudioManager.AUDIOFOCUS_LOSS -> { focusHeld = false; carry { it.suspend(Suspension.OTHER_AUDIO) } }
        }
    }

    /** Phone calls are visible in the audio mode, which needs no extra permission. */
    private val watch = object : Runnable {
        override fun run() {
            if (ended) return
            val mode = audio.mode
            if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_RINGTONE) {
                carry { it.suspend(Suspension.PHONE_CALL) }
            } else {
                carry { it.resume(Suspension.PHONE_CALL) }
                if (!focusHeld && mode == AudioManager.MODE_NORMAL && !audio.isMusicActive) requestFocus()
            }
            main.postDelayed(this, 400)
        }
    }

    fun start() {
        bluetooth.register()
        engine.pause()
        engine.start()
        requestFocus()
        carry { it.start() }
        watch.run()
    }

    fun stop() {
        if (ended) return
        carry { it.stop() }
        ended = true
        engine.stop()
        bluetooth.unregister()
        main.removeCallbacks(watch)
        abandonFocus()
        speaker.shutdown()
    }

    fun choose(microphone: DeviceChoice, output: DeviceChoice) = carry { it.choose(microphone, output) }

    /** The microphone is silent in the background, so the session waits for the screen. */
    fun setVisible(visible: Boolean) =
        carry { if (visible) it.resume(Suspension.APP_HIDDEN) else it.suspend(Suspension.APP_HIDDEN) }

    private fun carry(step: (RouteSession) -> List<RouteAction>) {
        if (ended) return
        val before = route.suspendedBy
        val actions = step(route)
        for (action in actions) when (action) {
            is RouteAction.ConnectLink -> bluetooth.connect()
            is RouteAction.DisconnectLink -> bluetooth.disconnect()
            is RouteAction.CloseMic -> { mic?.close(); mic = null }
            is RouteAction.OpenMic -> open(action.plan)
            is RouteAction.Tell -> status.onNotice(action.notice)
        }
        updateEngine()
        if (actions.isNotEmpty() || before != route.suspendedBy) {
            status.onRoute(route.openPlan, route.connecting, route.suspendedBy)
        }
    }

    private fun open(plan: RoutePlan) {
        output = plan.output
        lateinit var capture: MicCapture
        capture = MicCapture(
            context, plan.microphone,
            wantsAudio = { engine.acceptsAudio },
            onWindow = { w, p -> engine.onWindow(w, p) },
            onDevice = { d -> main.post { if (mic === capture) status.onMicrophoneDevice(d) } },
            onFailure = { main.post { if (mic === capture) status.onMicrophoneFailure() } },
        )
        mic = capture
        capture.start()
    }

    private fun updateEngine() = if (route.openPlan == null || ducked) engine.pause() else engine.resume()

    @Suppress("DEPRECATION")
    private fun requestFocus() {
        val answer = audio.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        focusHeld = answer == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (focusHeld) carry { it.resume(Suspension.OTHER_AUDIO) }
    }

    @Suppress("DEPRECATION")
    private fun abandonFocus() { audio.abandonAudioFocus(focusListener) }
}
