package de.thailive.translator.device

import android.content.Context
import android.os.Handler
import android.os.Looper
import de.thailive.translator.core.CarAudio
import de.thailive.translator.core.Level
import de.thailive.translator.core.MicTest
import de.thailive.translator.core.MicTestResult
import de.thailive.translator.core.Microphone

/** Listens to one microphone for a few seconds and measures it. Main thread only. */
class MicTester(private val context: Context, private val events: Events) {
    interface Events {
        fun onConnecting()
        fun onLevel(db: Float)
        fun onResult(microphone: Microphone, result: MicTestResult)
        fun onUnavailable(microphone: Microphone)
    }

    private val main = Handler(Looper.getMainLooper())
    private var capture: MicCapture? = null
    private var test = MicTest()
    private val finish = Runnable { val t = test; val m = tested; stop(); events.onResult(m, t.result()) }
    private var tested = Microphone.PHONE

    private val bluetooth = CarBluetooth(context, object : CarBluetooth.Events {
        override fun onCarChanged(car: CarAudio) = Unit
        override fun onLinkConnected() = listen()
        override fun onLinkLost() = unavailable()
        override fun onLinkTimedOut() = unavailable()
    })

    fun start(microphone: Microphone) {
        stop()
        tested = microphone
        if (microphone == Microphone.PHONE) { listen(); return }
        if (!bluetooth.available().handsFree) { unavailable(); return }
        events.onConnecting()
        bluetooth.connect()
    }

    fun stop() {
        main.removeCallbacks(finish)
        capture?.close()
        capture = null
        bluetooth.disconnect()
    }

    private fun listen() {
        val t = MicTest()
        test = t
        lateinit var c: MicCapture
        c = MicCapture(
            context, tested, { true },
            onWindow = { w, p ->
                val db = Level.db(w)
                main.post { if (capture === c) { t.add(w, p); events.onLevel(db) } }
            },
            onDevice = {},
            onFailure = { main.post { if (capture === c) unavailable() } },
        )
        capture = c
        c.start()
        main.postDelayed(finish, SECONDS * 1000L)
    }

    private fun unavailable() { val m = tested; stop(); events.onUnavailable(m) }

    companion object { const val SECONDS = 6 }
}
