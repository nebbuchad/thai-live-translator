package de.thailive.translator.core

/** What the user picks, separately for microphone and output. */
enum class DeviceChoice { AUTO, PHONE, CAR }

enum class Microphone { PHONE, CAR }

/**
 * CAR_MEDIA is the normal music connection (A2DP). CAR_HANDS_FREE is the
 * telephone connection (HFP/SCO or Bluetooth LE), the only one with a microphone.
 */
enum class Output { PHONE, CAR_MEDIA, CAR_HANDS_FREE }

data class CarAudio(val media: Boolean, val handsFree: Boolean)

data class RoutePlan(val microphone: Microphone, val output: Output) {
    val needsHandsFreeLink: Boolean
        get() = microphone == Microphone.CAR || output == Output.CAR_HANDS_FREE
}

object RoutePlanner {
    fun plan(mic: DeviceChoice, output: DeviceChoice, car: CarAudio, linkUsable: Boolean = true): RoutePlan {
        val handsFree = car.handsFree && linkUsable
        val microphone = if (mic != DeviceChoice.PHONE && handsFree) Microphone.CAR else Microphone.PHONE
        val out = when {
            output == DeviceChoice.PHONE -> Output.PHONE
            // The music connection is suspended while the car microphone is open.
            microphone == Microphone.CAR -> Output.CAR_HANDS_FREE
            car.media -> Output.CAR_MEDIA
            handsFree -> Output.CAR_HANDS_FREE
            else -> Output.PHONE
        }
        return RoutePlan(microphone, out)
    }

    /**
     * Several hands-free devices can be connected, e.g. car and watch. Prefer the
     * one that also plays music, otherwise the first.
     */
    fun pickHandsFree(names: List<String>, mediaName: String?): Int =
        names.indexOfFirst { mediaName != null && it == mediaName }.let { if (it >= 0) it else if (names.isEmpty()) -1 else 0 }
}

enum class Suspension { PHONE_CALL, APP_HIDDEN, OTHER_AUDIO }

enum class RouteNotice { CAR_LOST, CAR_BACK, LINK_FAILED, CAR_MIC_UNAVAILABLE, CAR_OUTPUT_UNAVAILABLE }

sealed class RouteAction {
    object ConnectLink : RouteAction() { override fun toString() = "ConnectLink" }
    object DisconnectLink : RouteAction() { override fun toString() = "DisconnectLink" }
    object CloseMic : RouteAction() { override fun toString() = "CloseMic" }
    data class OpenMic(val plan: RoutePlan) : RouteAction()
    data class Tell(val notice: RouteNotice) : RouteAction()
}

/**
 * Decides when to connect to the car, when listening may start and what happens
 * when the car disappears or the phone rings. Every call returns the steps to
 * carry out, in order. Not thread safe, use from one thread.
 */
class RouteSession(private var mic: DeviceChoice, private var output: DeviceChoice, private var car: CarAudio) {
    private enum class Link { OFF, CONNECTING, CONNECTED }

    private var link = Link.OFF
    private var linkFailed = false
    private var started = false
    private var fellBack = false
    private val suspensions = LinkedHashSet<Suspension>()
    private val actions = ArrayList<RouteAction>()

    /** The route the microphone is open with, or null while not listening. */
    var openPlan: RoutePlan? = null
        private set

    val connecting: Boolean get() = link == Link.CONNECTING
    val suspendedBy: Suspension? get() = suspensions.firstOrNull()

    fun start(): List<RouteAction> = step { started = true; tellIfUnavailable() }

    fun stop(): List<RouteAction> = step { started = false; suspensions.clear(); linkFailed = false; fellBack = false }

    fun choose(mic: DeviceChoice, output: DeviceChoice): List<RouteAction> = step {
        this.mic = mic; this.output = output
        linkFailed = false; fellBack = false
        if (started) tellIfUnavailable()
    }

    fun carChanged(now: CarAudio): List<RouteAction> = step {
        val before = plan()
        val handsFreeReturned = now.handsFree && !car.handsFree
        car = now
        if (handsFreeReturned) linkFailed = false
        if (!now.handsFree && link != Link.OFF) dropLink()
        noteChange(before)
    }

    fun linkConnected(): List<RouteAction> = step { if (link == Link.CONNECTING) link = Link.CONNECTED }

    /** The established connection broke although the car may still be paired. */
    fun linkLost(): List<RouteAction> = step { if (link != Link.OFF) { val b = plan(); linkFailed = true; dropLink(); noteChange(b) } }

    /** The connection was never established in time. */
    fun linkTimedOut(): List<RouteAction> = step {
        if (link == Link.CONNECTING) {
            linkFailed = true
            fellBack = true
            dropLink()
            actions.add(RouteAction.Tell(RouteNotice.LINK_FAILED))
        }
    }

    fun suspend(reason: Suspension): List<RouteAction> = step { suspensions.add(reason) }

    /** Android does not restore the hands-free link after a call, so it is set up again. */
    fun resume(reason: Suspension): List<RouteAction> = step {
        if (suspensions.remove(reason) && suspensions.isEmpty()) linkFailed = false
    }

    private fun plan() = RoutePlanner.plan(mic, output, car, linkUsable = !linkFailed)

    private fun step(change: () -> Unit): List<RouteAction> {
        actions.clear()
        change()
        settle()
        return actions.toList()
    }

    private fun settle() {
        if (!started || suspensions.isNotEmpty()) {
            closeMic()
            if (link != Link.OFF) dropLink()
            return
        }
        val plan = plan()
        if (!plan.needsHandsFreeLink && link != Link.OFF) { closeMic(); dropLink() }
        if (plan.needsHandsFreeLink && link == Link.OFF) {
            closeMic()
            link = Link.CONNECTING
            actions.add(RouteAction.ConnectLink)
        }
        if (link == Link.CONNECTING) { closeMic(); return }
        if (openPlan != plan) {
            closeMic()
            openPlan = plan
            actions.add(RouteAction.OpenMic(plan))
        }
    }

    private fun closeMic() {
        if (openPlan != null) { openPlan = null; actions.add(RouteAction.CloseMic) }
    }

    private fun dropLink() {
        closeMic()
        link = Link.OFF
        actions.add(RouteAction.DisconnectLink)
    }

    private fun noteChange(before: RoutePlan) {
        if (!started || suspensions.isNotEmpty()) return
        val after = plan()
        val lostMic = before.microphone == Microphone.CAR && after.microphone == Microphone.PHONE
        val lostOutput = before.output != Output.PHONE && after.output == Output.PHONE
        if (lostMic || lostOutput) {
            fellBack = true
            actions.add(RouteAction.Tell(RouteNotice.CAR_LOST))
        } else if (fellBack && before != after) {
            fellBack = false
            actions.add(RouteAction.Tell(RouteNotice.CAR_BACK))
        }
    }

    private fun tellIfUnavailable() {
        val plan = plan()
        if (mic == DeviceChoice.CAR && plan.microphone == Microphone.PHONE) {
            fellBack = true
            actions.add(RouteAction.Tell(RouteNotice.CAR_MIC_UNAVAILABLE))
        }
        if (output == DeviceChoice.CAR && plan.output == Output.PHONE) {
            fellBack = true
            actions.add(RouteAction.Tell(RouteNotice.CAR_OUTPUT_UNAVAILABLE))
        }
    }
}
