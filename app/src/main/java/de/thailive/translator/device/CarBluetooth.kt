package de.thailive.translator.device

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import de.thailive.translator.core.CarAudio
import de.thailive.translator.core.RoutePlanner

/** Sees which Bluetooth audio devices are there and opens the hands-free connection. Main thread only. */
class CarBluetooth(private val context: Context, private val events: Events) {
    interface Events {
        fun onCarChanged(car: CarAudio)
        fun onLinkConnected()
        fun onLinkLost()
        fun onLinkTimedOut()
    }

    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val main = Handler(Looper.getMainLooper())
    private var wanted = false
    private var connected = false
    private var newListener: AudioManager.OnCommunicationDeviceChangedListener? = null

    private val timeout = Runnable { if (wanted && !connected) events.onLinkTimedOut() }

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = changed()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = changed()
        private fun changed() = events.onCarChanged(available())
    }

    /** Android 11 and older report the state of the hands-free link this way. */
    private val scoReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            when (intent.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, AudioManager.SCO_AUDIO_STATE_ERROR)) {
                AudioManager.SCO_AUDIO_STATE_CONNECTED -> linkState(true)
                AudioManager.SCO_AUDIO_STATE_DISCONNECTED, AudioManager.SCO_AUDIO_STATE_ERROR -> linkState(false)
            }
        }
    }

    fun register() = audio.registerAudioDeviceCallback(deviceCallback, main)

    fun unregister() {
        disconnect()
        audio.unregisterAudioDeviceCallback(deviceCallback)
    }

    fun available(): CarAudio = CarAudio(media = mediaDevice() != null, handsFree = handsFreeAvailable())

    private fun mediaDevice(): AudioDeviceInfo? =
        audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }

    private fun handsFreeAvailable(): Boolean =
        if (Build.VERSION.SDK_INT >= 31) handsFreeDevice() != null
        else audio.isBluetoothScoAvailableOffCall &&
            audio.getDevices(AudioManager.GET_DEVICES_INPUTS or AudioManager.GET_DEVICES_OUTPUTS)
                .any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }

    private fun handsFreeDevice(): AudioDeviceInfo? {
        val devices = audio.availableCommunicationDevices.filter { isHandsFree(it.type) }
        val index = RoutePlanner.pickHandsFree(devices.map { it.productName.toString() }, mediaDevice()?.productName?.toString())
        return devices.getOrNull(index)
    }

    /** Answers later through [events]; Bluetooth needs up to several seconds. */
    fun connect() {
        if (wanted) return
        wanted = true
        connected = false
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        main.postDelayed(timeout, LINK_TIMEOUT_MS)
        if (Build.VERSION.SDK_INT >= 31) {
            val listener = AudioManager.OnCommunicationDeviceChangedListener { d -> linkState(d != null && isHandsFree(d.type)) }
            newListener = listener
            audio.addOnCommunicationDeviceChangedListener({ main.post(it) }, listener)
            val device = handsFreeDevice()
            val accepted = device != null && try {
                audio.setCommunicationDevice(device)
            } catch (e: IllegalArgumentException) {
                false
            }
            if (!accepted) {
                main.removeCallbacks(timeout)
                main.post(timeout)
            } else if (audio.communicationDevice?.id == device?.id) {
                main.post { linkState(true) }
            }
        } else {
            context.registerReceiver(scoReceiver, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED))
            @Suppress("DEPRECATION")
            audio.startBluetoothSco()
        }
    }

    fun disconnect() {
        if (!wanted) return
        wanted = false
        connected = false
        main.removeCallbacks(timeout)
        if (Build.VERSION.SDK_INT >= 31) {
            newListener?.let { audio.removeOnCommunicationDeviceChangedListener(it) }
            newListener = null
            audio.clearCommunicationDevice()
        } else {
            context.unregisterReceiver(scoReceiver)
            @Suppress("DEPRECATION")
            audio.stopBluetoothSco()
        }
        audio.mode = AudioManager.MODE_NORMAL
    }

    private fun linkState(on: Boolean) {
        if (!wanted) return
        if (on && !connected) {
            connected = true
            main.removeCallbacks(timeout)
            events.onLinkConnected()
        } else if (!on && connected) {
            // While connecting, "off" is only the starting state; the timeout covers a failure.
            connected = false
            events.onLinkLost()
        }
    }

    companion object {
        const val LINK_TIMEOUT_MS = 15_000L
        private const val TYPE_BLE_HEADSET = 26 // AudioDeviceInfo.TYPE_BLE_HEADSET, Android 12

        fun isHandsFree(type: Int) = type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || type == TYPE_BLE_HEADSET
        fun isBluetooth(type: Int) = isHandsFree(type) || type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
    }
}
