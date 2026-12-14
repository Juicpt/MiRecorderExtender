package im.ixz.mirecorderextender.compat

import im.ixz.mirecorderextender.core.AppIdentity
import im.ixz.mirecorderextender.core.Snapshot
import im.ixz.mirecorderextender.hook.Readiness
import im.ixz.mirecorderextender.hook.routeReadiness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MonitorReadinessTest {
    private val app = AppIdentity("example.chat", 12345, 1, "a".repeat(64))
    private val current = Snapshot.EMPTY.add(app)
    private val request = checkNotNull(Readiness.tag(current))

    @Test fun ordinaryProviderCallsAreAlwaysPassedThroughOnce() {
        var calls = 0
        val result = routeReadiness("native", { ++calls }, { error("inspected native arguments") })
        assertEquals(1, result)
        assertEquals(1, calls)
        assertThrows(IllegalStateException::class.java) {
            routeReadiness<Unit>(null, { ++calls; error("host failed") }, { error("not a request") })
        }
        assertEquals(2, calls)
        assertEquals("proof", routeReadiness(Readiness.METHOD, { error("native called") }, { "proof" }))
    }

    @Test fun onlyVerifiedAndroidSystemCallerCanObtainProof() {
        assertTrue(request.acceptedBy(request, true, 1000, "android", true))
        assertFalse(request.acceptedBy(request, false, 1000, "android", true))
        assertFalse(request.acceptedBy(request, true, 1000, "other.package", true))
        assertFalse(request.acceptedBy(request, true, 10001, "android", true))
        assertFalse(request.acceptedBy(request, true, 101000, "android", true))
        assertFalse(request.acceptedBy(request, true, 1000, "android", false))
    }

    @Test fun buildProtocolRevisionAndExactCandidateGenerationMustMatch() {
        val another = checkNotNull(Readiness.tag(Snapshot.EMPTY.add(app)))
        assertNotEquals(request.digest, another.digest)
        assertFalse(request.toString().contains(app.packageName))
        assertFalse(request.toString().contains(current.entries.single().token))
        for (stale in listOf(
            another, request.copy(revision = 2), request.copy(protocol = -1),
            request.copy(build = "old"), request.copy(type = "native"), null,
        )) assertFalse(request.acceptedBy(stale, true, 1000, "android", true))
        assertNull(Readiness.tag(Snapshot.EMPTY))
        assertNull(Readiness.tag(Snapshot(3, emptyList())))
        assertNull(Readiness.tag(current.copy(revision = -1)))
    }
}
