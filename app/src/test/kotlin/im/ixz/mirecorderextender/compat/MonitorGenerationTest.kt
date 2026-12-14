package im.ixz.mirecorderextender.compat

import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.MonitorGeneration
import im.ixz.mirecorderextender.core.AppIdentity
import im.ixz.mirecorderextender.core.Snapshot
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MonitorGenerationTest {
    private val app = AppIdentity("example.chat", 12345, 1, "a".repeat(64))
    private val first = Snapshot.EMPTY.add(app)
    private val second = first.remove(first.entries.single()).add(app)

    @Test fun failedAuthorizationDropsThePreviousAcknowledgement() {
        val state = MonitorGeneration()
        state.publish(first)
        assertTrue(state.arm(first))
        assertFalse(state.arm(second))
        assertFalse(state.ready(first))
        assertTrue(state.arm(first))
    }

    @Test fun onlyCurrentVerifiedGenerationCanStart() {
        val state = MonitorGeneration()
        assertFalse(state.ready(first))
        state.publish(first)
        assertFalse(state.ready(first))
        assertTrue(state.arm(first))
        assertTrue(state.ready(first))
        assertFalse(state.ready(second))
        state.publish(second)
        assertFalse(state.arm(first))
        assertFalse(state.ready(second))
        assertTrue(state.arm(second))
        state.revoke()
        assertFalse(state.ready(second))
        assertFalse(state.arm(second))
    }
}
