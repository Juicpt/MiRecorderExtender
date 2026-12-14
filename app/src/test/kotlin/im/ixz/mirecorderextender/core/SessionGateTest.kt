package im.ixz.mirecorderextender.core

import org.junit.Assert.assertEquals
import org.junit.Test

class SessionGateTest {
    private val gate = SessionGate()
    private val start = VoipEvent(0, "example.chat", 11, 7, starting = true)
    private val stop = start.copy(starting = false)

    @Test fun lateStopCannotEndNewSession() {
        assertEquals(Decision.ACCEPT, gate.decide(start, true))
        assertEquals(Decision.ACCEPT, gate.decide(stop, false))
        assertEquals(Decision.ACCEPT, gate.decide(start.copy(sessionId = 12), true))
        assertEquals(Decision.IGNORE, gate.decide(stop, false))
        assertEquals(Decision.ACCEPT, gate.decide(stop.copy(sessionId = 12), false))
    }

    @Test fun rejectedOverlapCannotStopTheAcceptedSession() {
        assertEquals(Decision.ACCEPT, gate.decide(start, true))
        assertEquals(Decision.IGNORE, gate.decide(start, true))
        assertEquals(Decision.IGNORE, gate.decide(start.copy(sessionId = 12), true))
        assertEquals(Decision.IGNORE, gate.decide(stop.copy(sessionId = 12), true))
        assertEquals(Decision.IGNORE, gate.decide(stop.copy(packageName = "other.chat"), true))
        assertEquals(Decision.IGNORE, gate.decide(stop.copy(source = 6), true))
        assertEquals(Decision.ACCEPT, gate.decide(stop, false))
        assertEquals(Decision.IGNORE, gate.decide(stop, false))
    }

    @Test fun samePackageNativeRequestDoesNotMakeOurOwnCommandNative() {
        assertEquals(Decision.ACCEPT, gate.decide(start, true))
        assertEquals(Decision.NATIVE, gate.decide(start.copy(sessionId = 12, native = true), false))
        gate.serviceResult(gate.dispatch(native = false), accepted = true, "example.chat", "example.chat")
        assertEquals(Decision.ACCEPT, gate.decide(stop, false))
    }

    @Test fun lateCommandCannotRevokeANewerSessionOfTheSamePackage() {
        assertEquals(Decision.ACCEPT, gate.decide(start, true))
        val previous = gate.dispatch(native = true)
        assertEquals(Decision.ACCEPT, gate.decide(stop, false))
        assertEquals(Decision.ACCEPT, gate.decide(start.copy(sessionId = 23), true))
        gate.serviceResult(previous, true, "example.chat", "example.chat")
        assertEquals(Decision.ACCEPT, gate.decide(stop.copy(sessionId = 23), false))
    }

    @Test fun rejectedExtensionDoesNotOwnAStop() {
        assertEquals(Decision.ACCEPT, gate.decide(start, true))
        gate.serviceResult(gate.dispatch(native = false), false, "example.chat", "")
        assertEquals(Decision.IGNORE, gate.decide(stop, false))
    }

    @Test fun rejectedNativeCommandLeavesExtensionStopOwned() {
        assertEquals(Decision.ACCEPT, gate.decide(start, true))
        val other = start.copy(native = true, packageName = "native.chat", sessionId = 12)
        assertEquals(Decision.NATIVE, gate.decide(other, false))
        gate.serviceResult(gate.dispatch(native = true), accepted = false, "native.chat", "example.chat")
        assertEquals(Decision.ACCEPT, gate.decide(stop, false))
        assertEquals(Decision.NATIVE, gate.decide(other.copy(starting = false), false))
    }

    @Test fun nativeBroadcastAloneCannotRetireExtensionBeforeHostAcceptance() {
        assertEquals(Decision.ACCEPT, gate.decide(start, true))
        assertEquals(Decision.NATIVE, gate.decide(start.copy(native = true, packageName = "native.chat"), false))
        assertEquals(Decision.ACCEPT, gate.decide(stop, false))
    }

    @Test fun nativeSessionsAlwaysPassAndDisplaceExtensions() {
        val native = start.copy(native = true, packageName = "native.chat")
        assertEquals(Decision.ACCEPT, gate.decide(start, true))
        assertEquals(Decision.NATIVE, gate.decide(native, false))
        gate.serviceResult(gate.dispatch(native = true), accepted = true, "native.chat", "native.chat")
        assertEquals(Decision.NATIVE, gate.decide(native.copy(sessionId = 12), false))
        assertEquals(Decision.IGNORE, gate.decide(stop, false))
        assertEquals(Decision.NATIVE, gate.decide(native.copy(starting = false), false))
        assertEquals(Decision.IGNORE, gate.decide(start.copy(sessionId = 13), true))
        assertEquals(Decision.NATIVE, gate.decide(native.copy(sessionId = 12, starting = false), false))
        assertEquals(Decision.ACCEPT, gate.decide(start.copy(sessionId = 14), true))
    }

    @Test fun samePackageToolboxTakesOwnershipWithoutConsumingNativeStop() {
        assertEquals(Decision.ACCEPT, gate.decide(start, true))
        gate.serviceResult(gate.dispatch(native = true), accepted = true, "example.chat", "example.chat")
        assertEquals(Decision.IGNORE, gate.decide(stop, false))
        assertEquals(Decision.NATIVE, gate.decide(stop.copy(native = true), false))
    }

    @Test fun ignoredAndOutOfOrderStartsCannotBeReplayedAsNew() {
        assertEquals(Decision.IGNORE, gate.decide(stop, false))
        assertEquals(Decision.IGNORE, gate.decide(start, true))
        assertEquals(Decision.IGNORE, gate.decide(start.copy(sessionId = 13), false))
        assertEquals(Decision.IGNORE, gate.decide(start.copy(sessionId = 13), true))
        assertEquals(Decision.IGNORE, gate.decide(stop.copy(sessionId = 13), false))
    }

    @Test fun rejectedStartKeepsItsClassificationAfterCloudTakeoverOrRemoval() {
        assertEquals(Decision.IGNORE, gate.decide(start, false))
        assertEquals(true, gate.wasExtension(stop))
        assertEquals(Decision.IGNORE, gate.decide(stop, false))
        assertEquals(Decision.NATIVE, gate.decide(start.copy(native = true), false))
        assertEquals(false, gate.wasExtension(stop))
        assertEquals(Decision.NATIVE, gate.decide(stop.copy(native = true), false))
    }

    @Test fun aNativeStartRemainsNativeAfterSelectionChanges() {
        assertEquals(Decision.NATIVE, gate.decide(start.copy(native = true), false))
        assertEquals(Decision.NATIVE, gate.decide(stop, false))
        assertEquals(Decision.ACCEPT, gate.decide(start.copy(sessionId = 22), true))
    }

    @Test fun invalidExtensionIdentityOrSourceNeverOpensGate() {
        for (event in listOf(start.copy(sessionId = 0), start.copy(source = 1),
            start.copy(userId = 1), start.copy(packageName = ""))) {
            assertEquals(Decision.IGNORE, gate.decide(event, true))
        }
        assertEquals(Decision.ACCEPT, gate.decide(start, true))
    }
}
