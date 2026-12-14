package im.ixz.mirecorderextender.compat

import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.ServiceObservation
import im.ixz.mirecorderextender.core.Decision
import im.ixz.mirecorderextender.core.SessionGate
import im.ixz.mirecorderextender.core.VoipEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class MonitorServiceTest {
    private val service = Any()
    private val gate = SessionGate()
    private val start = VoipEvent(0, "example.chat", 41, 7, true)
    private val stop = start.copy(starting = false)
    private val observation = ServiceObservation { pkg, direct ->
        gate.serviceResult(pkg, "example.chat", direct)
    }

    private fun overlap() {
        assertEquals(Decision.ACCEPT, gate.decide(start, true))
        assertEquals(Decision.NATIVE, gate.decide(start.copy(sessionId = 42, native = true), false))
    }

    @Test fun samePackageRejectionKeepsTheOriginalStop() {
        overlap()
        var calls = 0
        val result = observation.command(service, "example.chat", 7, 3) {
            ++calls
            observation.allowed(service, "example.chat", 7, 3, false)
            2
        }
        assertEquals(1, calls)
        assertEquals(2, result)
        assertEquals(Decision.ACCEPT, gate.decide(stop, false))
    }

    @Test fun acceptedSamePackageCommandRejectsOldStop() {
        overlap()
        observation.command(service, "example.chat", 7, 3) {
            observation.allowed(service, "example.chat", 7, 3, true)
        }
        assertEquals(Decision.IGNORE, gate.decide(stop, false))
    }

    @Test fun unrelatedAndMissingResultsCannotClaimOwnership() {
        overlap()
        observation.allowed(service, "example.chat", 7, 3, true)
        observation.command(service, "example.chat", 7, 3) {
            observation.allowed(Any(), "example.chat", 7, 3, true)
            observation.allowed(service, "example.chat", 6, 3, true)
            observation.allowed(service, "other.chat", 7, 3, true)
            observation.allowed(service, "example.chat", 7, 6, true)
        }
        observation.allowed(service, "example.chat", 7, 3, true)
        assertEquals(Decision.ACCEPT, gate.decide(stop, false))
    }

    @Test fun hostExceptionIsNotRetriedAndNestedFramesAreRestored() {
        overlap()
        var calls = 0
        val failure = IllegalStateException("service failed")
        val thrown = assertThrows(IllegalStateException::class.java) {
            observation.command(service, "example.chat", 7, 3) {
                ++calls
                observation.allowed(service, "example.chat", 7, 3, true)
                throw failure
            }
        }
        assertSame(failure, thrown)
        assertEquals(1, calls)
        observation.command(service, "example.chat", 7, 3) {
            observation.command(Any(), "other.chat", 7, 3) {
                observation.allowed(service, "example.chat", 7, 3, true)
            }
            observation.allowed(service, "example.chat", 7, 3, false)
        }
        assertEquals(Decision.ACCEPT, gate.decide(stop, false))
    }
}
