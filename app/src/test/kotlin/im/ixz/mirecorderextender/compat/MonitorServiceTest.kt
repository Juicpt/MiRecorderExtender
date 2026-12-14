package im.ixz.mirecorderextender.compat

import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.ServiceObservation
import im.ixz.mirecorderextender.core.AppIdentity
import im.ixz.mirecorderextender.core.Decision
import im.ixz.mirecorderextender.core.SessionGate
import im.ixz.mirecorderextender.core.Snapshot
import im.ixz.mirecorderextender.core.VoipEvent
import im.ixz.mirecorderextender.hook.Readiness
import im.ixz.mirecorderextender.status.HostEvidence
import im.ixz.mirecorderextender.status.HostState
import im.ixz.mirecorderextender.status.Mask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class MonitorServiceTest {
    private val service = Any()
    private val gate = SessionGate()
    private val start = VoipEvent(0, "example.chat", 41, 7, true)
    private val stop = start.copy(starting = false)
    private val snapshot = Snapshot.EMPTY.add(AppIdentity(start.packageName, 12345, 1, "a".repeat(64)))
    private val ready = HostEvidence(checkNotNull(Readiness.tag(snapshot)), HostState.READY, Mask(1, 0))
    private val paused = HostEvidence(ready.tag, HostState.NOT_READY)
    private var active: String? = "example.chat"
    private val observation = ServiceObservation(gate) { active }
    private val checks = ArrayDeque<Pair<Set<Int>, (Boolean) -> Unit>>()

    private fun tryStart(id: Int) = observation.decide(start.copy(sessionId = id), true) { ids, done ->
        checks += ids to done
    }

    @Test fun lateNativeStopsNeverReachTheServiceDuringTheNextExtension() {
        val native = start.copy(native = true, packageName = "native.chat")
        forward(native)
        active = native.packageName
        observation.command(service, native.packageName, 7, 3) {
            observation.allowed(service, native.packageName, 7, 3, true)
        }
        active = ""
        assertEquals(Decision.IGNORE, tryStart(42))
        assertEquals(setOf(41), checks.single().first)
        checks.removeFirst().second(true)
        forward(start.copy(sessionId = 43))
        active = start.packageName
        command(true)

        val forwarded = mutableListOf<String>()
        fun receiveStop(event: VoipEvent) {
            val decision = gate.decide(event, false)
            if (decision != Decision.IGNORE) observation.forward(event, decision) {
                forwarded += event.packageName
            }
        }
        repeat(2) { receiveStop(native.copy(starting = false)) }
        receiveStop(stop.copy(sessionId = 43))
        assertEquals(listOf("example.chat"), forwarded)
    }

    @Test fun missingNativeStopCanBeReleasedOnlyWhenHostAndSourceAreIdle() {
        val native = start.copy(native = true)
        forward(native)
        command(true)
        assertEquals(Decision.IGNORE, tryStart(42))
        assertEquals(0, checks.size)
        active = ""
        assertEquals(Decision.IGNORE, tryStart(43))
        assertEquals(setOf(41), checks.singleOrNull()?.first)
        checks.removeFirst().second(false)
        assertEquals(Decision.IGNORE, tryStart(44))
        checks.removeFirst().second(true)
        assertEquals(Decision.ACCEPT, tryStart(45))
    }

    @Test fun pendingCommandAndResumedServiceProtectPreviousStop() {
        active = ""
        forward(start)
        assertEquals(Decision.IGNORE, tryStart(42))
        assertEquals(0, checks.size)
        command(true)
        assertEquals(Decision.IGNORE, tryStart(43))
        assertEquals(1, checks.size)
        active = "example.chat"
        checks.removeFirst().second(true)
        assertEquals(Decision.ACCEPT, gate.decide(stop, false))
    }

    @Test fun nativeReentryWhileReadingInvalidatesIdleResult() {
        active = ""
        forward(start.copy(native = true))
        command(true)
        assertEquals(Decision.IGNORE, tryStart(42))
        assertEquals(1, checks.size)
        forward(start.copy(native = true))
        command(true)
        checks.removeFirst().second(true)
        assertEquals(Decision.IGNORE, tryStart(43))
        assertEquals(Decision.NATIVE, gate.decide(stop, false))
    }

    private fun forward(event: VoipEvent) {
        val decision = gate.decide(event, true)
        assertEquals(if (event.native) Decision.NATIVE else Decision.ACCEPT, decision)
        observation.forward(event, decision) { Unit }
    }

    private fun command(allowed: Boolean, target: Any = service) {
        observation.command(target, "example.chat", 7, 3) {
            observation.allowed(target, "example.chat", 7, 3, allowed)
        }
    }

    private fun overlap() {
        forward(start)
        forward(start.copy(sessionId = 42, native = true))
    }

    @Test fun twoReceivesBeforeEitherCommandKeepTheExtensionWhenNativeIsRejected() {
        overlap()
        command(true)
        command(false)
        assertEquals(Decision.ACCEPT, gate.decide(stop, false))
    }

    @Test fun acceptedLaterNativeCommandTakesOverTheStop() {
        overlap()
        command(true)
        command(true)
        assertEquals(Decision.IGNORE, gate.decide(stop, false))
    }

    @Test fun failedReceiverIsNotQueuedAndRejectionConsumesExactlyOneRecord() {
        forward(start)
        command(true)
        val other = start.copy(native = true, packageName = "other.chat", sessionId = 44)
        assertEquals(Decision.NATIVE, gate.decide(other, false))
        assertThrows(IllegalStateException::class.java) {
            observation.forward(other, Decision.NATIVE) { error("startService failed") }
        }
        forward(start.copy(sessionId = 42, native = true))
        forward(start.copy(sessionId = 43, native = true))
        command(false)
        command(true)
        assertEquals(Decision.IGNORE, gate.decide(stop, false))
        assertEquals(true, observation.accepting)
    }

    @Test fun failedExtensionDispatchHasNoStopAndCanBeFollowedByAnotherStart() {
        assertEquals(Decision.ACCEPT, gate.decide(start, true))
        assertThrows(IllegalStateException::class.java) {
            observation.forward(start, Decision.ACCEPT) { error("receiver failed") }
        }
        assertEquals(Decision.IGNORE, gate.decide(stop, false))
        forward(start.copy(sessionId = 99))
        command(true)
        assertEquals(Decision.ACCEPT, gate.decide(stop.copy(sessionId = 99), false))
    }

    private fun acceptedThenMismatch(target: Any = service) {
        forward(start)
        command(true, target)
        observation.command(target, "other.chat", 7, 3) {
            observation.allowed(target, "other.chat", 7, 3, true)
        }
        assertEquals(false, observation.accepting)
    }

    private fun acceptedThenOverflow() {
        forward(start)
        command(true)
        val native = start.copy(sessionId = 42, native = true)
        repeat(150) { forward(native) }
        assertEquals(false, observation.accepting)
    }

    private fun overflowWithExtensionPending() {
        forward(start)
        repeat(128) {
            forward(start.copy(packageName = "other.chat", sessionId = 42 + it, native = true))
        }
        assertEquals(false, observation.accepting)
    }

    @Test fun mismatchAlonePreservesTheOriginalStopAndSuspendsNewExtensions() {
        assertEquals(ready, observation.status(ready))
        acceptedThenMismatch()
        assertEquals(paused, observation.status(ready))
        assertEquals(Decision.ACCEPT, gate.decide(stop, false))
        observation.destroyed(service)
        assertEquals(true, observation.accepting)
        assertEquals(ready, observation.status(ready))
    }

    @Test fun acceptedSamePackageTakeoverAfterMismatchCancelsTheOriginalStop() {
        acceptedThenMismatch()
        forward(start.copy(sessionId = 43, native = true))
        command(true)
        assertEquals(false, observation.accepting)
        assertEquals(Decision.IGNORE, gate.decide(stop, false))
    }

    @Test fun rejectedSamePackageTakeoverAfterMismatchKeepsTheOriginalStop() {
        acceptedThenMismatch()
        forward(start.copy(sessionId = 43, native = true))
        command(false)
        assertEquals(Decision.ACCEPT, gate.decide(stop, false))
    }

    @Test fun overflowAlonePreservesStopUntilAnAcceptedCommand() {
        assertEquals(ready, observation.status(ready))
        acceptedThenOverflow()
        assertEquals(paused, observation.status(ready))
        assertEquals(Decision.ACCEPT, gate.decide(stop, false))
        observation.destroyed(service)
        assertEquals(true, observation.accepting)
        assertEquals(ready, observation.status(ready))
    }

    @Test fun nativeSessionOverflowSurvivesServiceRecreation() {
        repeat(128) { gate.decide(start.copy(sessionId = 100 + it, native = true), false) }
        assertEquals(ready, observation.status(ready))
        gate.decide(start.copy(sessionId = 300, native = true), false)
        assertEquals(paused, observation.status(ready))
        observation.destroyed(service)
        assertEquals(paused, observation.status(ready))
    }

    @Test fun nativeHistoryOverflowSurvivesServiceRecreation() {
        repeat(128) { gate.decide(start.copy(sessionId = 100 + it, native = true), false) }
        gate.ended(checkNotNull(gate.conflict(start)))
        assertEquals(ready, observation.status(ready))
        gate.decide(start.copy(sessionId = 300, native = true), false)
        gate.ended(checkNotNull(gate.conflict(start)))
        assertEquals(paused, observation.status(ready))
        observation.destroyed(service)
        assertEquals(paused, observation.status(ready))
        assertEquals(Decision.IGNORE, tryStart(301))
    }

    @Test fun overflowKeepsTheStopWhenThePendingExtensionIsAccepted() {
        overflowWithExtensionPending()
        command(true)
        assertEquals(Decision.ACCEPT, gate.decide(stop, false))
        assertEquals(false, observation.accepting)
    }

    @Test fun overflowDropsTheStopWhenThePendingExtensionIsRejected() {
        overflowWithExtensionPending()
        command(false)
        assertEquals(Decision.IGNORE, gate.decide(stop, false))
    }

    @Test fun overflowPreservesTheExtensionAtTheEndOfTheKnownPrefix() {
        repeat(127) {
            val native = start.copy(sessionId = 42 + it, native = true)
            forward(native)
            forward(native.copy(starting = false))
        }
        forward(start)
        forward(start.copy(sessionId = 169, native = true))
        assertEquals(false, observation.accepting)
        repeat(127) { command(false) }
        command(true)
        assertEquals(Decision.ACCEPT, gate.decide(stop, false))
    }

    @Test fun acceptedMismatchWithinOverflowPrefixCancelsTheOriginalStop() {
        overflowWithExtensionPending()
        command(true)
        command(true) // 队首应为 other.chat，此时同包命令已无法配对。
        assertEquals(Decision.IGNORE, gate.decide(stop, false))
    }

    @Test fun acceptedTakeoverAfterOverflowPrefixIsExhaustedCancelsTheOriginalStop() {
        acceptedThenOverflow()
        repeat(128) { command(false) }
        command(true)
        assertEquals(Decision.IGNORE, gate.decide(stop, false))
        assertEquals(false, observation.accepting)
    }

    @Test fun acceptedSamePackageTakeoverAfterOverflowCancelsTheOriginalStop() {
        acceptedThenOverflow()
        forward(start.copy(sessionId = 43, native = true))
        command(true)
        assertEquals(false, observation.accepting)
        assertEquals(Decision.IGNORE, gate.decide(stop, false))
    }

    @Test fun rejectedSamePackageTakeoverAfterOverflowKeepsTheOriginalStop() {
        acceptedThenOverflow()
        command(false)
        assertEquals(Decision.ACCEPT, gate.decide(stop, false))
    }

    @Test fun unpairedAcceptedCommandCannotBeAssumedToBelongToTheOriginalStart() {
        forward(start)
        command(true)
        command(true)
        assertEquals(false, observation.accepting)
        assertEquals(Decision.IGNORE, gate.decide(stop, false))
    }

    @Test fun oldInstanceCannotCancelTheReplacementStopWhileMatchingIsSuspended() {
        observation.destroyed(service)
        val replacement = Any()
        acceptedThenMismatch(replacement)
        command(true, service)
        assertEquals(Decision.ACCEPT, gate.decide(stop, false))
    }

    @Test fun lateDestroyCannotClearTheNewOwnerOrRecoverMatching() {
        observation.destroyed(service)
        val replacement = Any()
        acceptedThenMismatch(replacement)
        observation.destroyed(service)
        assertEquals(false, observation.accepting)
        assertEquals(Decision.ACCEPT, gate.decide(stop, false))
    }

    @Test fun destroyedServiceCannotConsumeNewReceiversOrTransferTheirStops() {
        forward(start)
        observation.destroyed(service)
        assertEquals(Decision.IGNORE, gate.decide(stop, false))
        val replacement = Any()
        forward(start.copy(sessionId = 43))
        command(false, service)
        command(true, replacement)
        assertEquals(true, observation.accepting)
        assertEquals(Decision.ACCEPT, gate.decide(stop.copy(sessionId = 43), false))
    }

    @Test fun samePackageRejectionKeepsTheOriginalStop() {
        forward(start)
        command(true)
        forward(start.copy(sessionId = 42, native = true))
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
        forward(start)
        command(true)
        forward(start.copy(sessionId = 42, native = true))
        observation.command(service, "example.chat", 7, 3) {
            observation.allowed(service, "example.chat", 7, 3, true)
        }
        assertEquals(Decision.IGNORE, gate.decide(stop, false))
    }

    @Test fun unrelatedAndMissingResultsCannotClaimOwnership() {
        forward(start)
        command(true)
        forward(start.copy(sessionId = 42, native = true))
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
        forward(start)
        command(true)
        forward(start.copy(sessionId = 42, native = true))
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
