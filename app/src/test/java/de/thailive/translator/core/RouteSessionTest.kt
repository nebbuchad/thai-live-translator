package de.thailive.translator.core

import de.thailive.translator.core.DeviceChoice.*
import de.thailive.translator.core.RouteAction.*
import org.junit.Assert.*
import org.junit.Test

class RouteSessionTest {
    private val full = CarAudio(media = true, handsFree = true)
    private val none = CarAudio(media = false, handsFree = false)
    private val phoneOnly = RoutePlan(Microphone.PHONE, Output.PHONE)
    private val carBoth = RoutePlan(Microphone.CAR, Output.CAR_HANDS_FREE)
    private val phoneMicCarMusic = RoutePlan(Microphone.PHONE, Output.CAR_MEDIA)

    @Test fun planTable() {
        assertEquals(carBoth, RoutePlanner.plan(AUTO, AUTO, full))
        assertEquals(phoneOnly, RoutePlanner.plan(AUTO, AUTO, none))
        assertEquals(phoneMicCarMusic, RoutePlanner.plan(PHONE, AUTO, full))
        assertEquals(phoneMicCarMusic, RoutePlanner.plan(PHONE, CAR, full))
        assertEquals(RoutePlan(Microphone.CAR, Output.PHONE), RoutePlanner.plan(CAR, PHONE, full))
        assertEquals(phoneOnly, RoutePlanner.plan(PHONE, PHONE, full))
        // Music only: speakers yes, microphone no.
        assertEquals(phoneMicCarMusic, RoutePlanner.plan(CAR, CAR, CarAudio(true, false)))
        // Telephone only: even the output needs the hands-free link.
        val p = RoutePlanner.plan(PHONE, CAR, CarAudio(false, true))
        assertEquals(RoutePlan(Microphone.PHONE, Output.CAR_HANDS_FREE), p)
        assertTrue(p.needsHandsFreeLink)
        assertFalse(phoneMicCarMusic.needsHandsFreeLink)
        assertEquals(phoneMicCarMusic, RoutePlanner.plan(AUTO, AUTO, full, linkUsable = false))
    }

    @Test fun listeningStartsOnlyAfterTheCarIsConnected() {
        val s = RouteSession(AUTO, AUTO, full)
        assertEquals(listOf(ConnectLink), s.start())
        assertTrue(s.connecting); assertNull(s.openPlan)
        assertEquals(listOf(OpenMic(carBoth)), s.linkConnected())
        assertEquals(listOf(CloseMic, DisconnectLink), s.stop())
    }

    @Test fun phoneMicWithCarSpeakersNeedsNoLink() =
        assertEquals(listOf(OpenMic(phoneMicCarMusic)), RouteSession(PHONE, CAR, full).start())

    @Test fun lostLinkFallsBackAndSaysSoOnce() {
        val s = RouteSession(CAR, CAR, full); s.start(); s.linkConnected()
        assertEquals(listOf(CloseMic, DisconnectLink, Tell(RouteNotice.CAR_LOST), OpenMic(phoneMicCarMusic)), s.linkLost())
        assertEquals(emptyList<RouteAction>(), s.linkLost())
    }

    @Test fun carGoneThenBack() {
        val s = RouteSession(AUTO, AUTO, full); s.start(); s.linkConnected()
        assertEquals(listOf(CloseMic, DisconnectLink, Tell(RouteNotice.CAR_LOST), OpenMic(phoneOnly)), s.carChanged(none))
        assertEquals(listOf(Tell(RouteNotice.CAR_BACK), CloseMic, ConnectLink), s.carChanged(full))
        assertEquals(listOf(OpenMic(carBoth)), s.linkConnected())
    }

    @Test fun timeoutFallsBack() {
        val s = RouteSession(CAR, AUTO, full); s.start()
        assertEquals(listOf(DisconnectLink, Tell(RouteNotice.LINK_FAILED), OpenMic(phoneMicCarMusic)), s.linkTimedOut())
        assertEquals(emptyList<RouteAction>(), s.linkTimedOut())
        // Choosing again tries again.
        assertEquals(listOf(CloseMic, ConnectLink), s.choose(CAR, AUTO))
    }

    @Test fun callPausesAndTheLinkIsRebuiltAfterwards() {
        val s = RouteSession(AUTO, AUTO, full); s.start(); s.linkConnected()
        s.linkLost() // Android takes the link away just before the call is noticed
        assertEquals(listOf(CloseMic), s.suspend(Suspension.PHONE_CALL))
        assertEquals(Suspension.PHONE_CALL, s.suspendedBy)
        s.suspend(Suspension.APP_HIDDEN)
        assertEquals(emptyList<RouteAction>(), s.resume(Suspension.PHONE_CALL))
        assertEquals(listOf(ConnectLink), s.resume(Suspension.APP_HIDDEN))
        assertEquals(listOf(OpenMic(carBoth)), s.linkConnected())
    }

    @Test fun switchingWhileRunning() {
        val s = RouteSession(AUTO, AUTO, full); s.start(); s.linkConnected()
        assertEquals(listOf(CloseMic, DisconnectLink, OpenMic(phoneMicCarMusic)), s.choose(PHONE, AUTO))
        assertEquals(listOf(CloseMic, OpenMic(phoneOnly)), s.choose(PHONE, PHONE))
    }

    @Test fun explicitCarWithoutCarIsReported() {
        assertEquals(
            listOf(Tell(RouteNotice.CAR_MIC_UNAVAILABLE), Tell(RouteNotice.CAR_OUTPUT_UNAVAILABLE), OpenMic(phoneOnly)),
            RouteSession(CAR, CAR, none).start(),
        )
        assertEquals(listOf(OpenMic(phoneOnly)), RouteSession(AUTO, AUTO, none).start())
    }

    @Test fun nothingHappensWhileStopped() {
        val s = RouteSession(AUTO, AUTO, full)
        assertEquals(emptyList<RouteAction>(), s.carChanged(none))
        assertEquals(emptyList<RouteAction>(), s.carChanged(full))
        assertEquals(emptyList<RouteAction>(), s.linkConnected())
    }

    @Test fun prefersTheCarOverAWatch() {
        assertEquals(1, RoutePlanner.pickHandsFree(listOf("Watch", "Auto"), "Auto"))
        assertEquals(0, RoutePlanner.pickHandsFree(listOf("Watch"), null))
        assertEquals(-1, RoutePlanner.pickHandsFree(emptyList(), "Auto"))
    }
}
