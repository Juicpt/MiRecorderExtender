package im.ixz.mirecorderextender.compat

import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.InstalledRow
import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.MonitorGeneration
import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.MonitorListPublication
import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.MonitorListSnapshot
import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.Verified
import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.peekAudio
import im.ixz.mirecorderextender.core.AppIdentity
import im.ixz.mirecorderextender.core.NativeEntry
import im.ixz.mirecorderextender.core.Snapshot
import im.ixz.mirecorderextender.hook.Readiness
import im.ixz.mirecorderextender.status.HostState
import im.ixz.mirecorderextender.status.Mask
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MonitorGenerationTest {
    private val app = AppIdentity("example.chat", 12345, 1, "a".repeat(64))
    private val first = Snapshot.EMPTY.add(app)
    private val second = first.remove(first.entries.single()).add(app)

    private val generation = MonitorGeneration()
    private val selection = first.add(app.copy(packageName = "other.chat", uid = 12346))
    private val rows = selection.entries.associate { candidate ->
        val pkg = candidate.identity.packageName
        pkg to InstalledRow(candidate, NativeEntry(pkg, pkg, candidate.token), 1)
    }
    private var verified = Verified(selection, rows)
    private var list: MonitorListSnapshot? = null

    private fun arm() {
        generation.publish(selection)
        assertTrue(generation.arm(selection))
    }

    private fun peek() = peekAudio({ selection }, { verified }, generation) { list }

    @Test fun hostInitializationHidesTheOldListUntilSuccessfulPublication() {
        arm()
        val publication = MonitorListPublication()
        fun read() = peekAudio({ selection }, { verified }, generation) { publication.snapshot }
        publication.publish(publication.invalidate(), MonitorListSnapshot(verified, rows.values, emptySet(), emptySet()))
        assertEquals(Mask(3, 0), read()?.mask)
        val vendor = mutableSetOf<String>()
        val result = Any()
        var calls = 0
        val actual = publication.initialize({
            calls++
            vendor.add(app.packageName)
            assertEquals(HostState.LIST_UNKNOWN, read()?.state)
            result
        }) {
            assertEquals(HostState.LIST_UNKNOWN, read()?.state)
            publication.publish(publication.invalidate(), MonitorListSnapshot(verified, rows.values, emptySet(), vendor))
        }
        assertSame(result, actual)
        assertEquals(1, calls)
        assertEquals(Mask(2, 0), read()?.mask)

        val failure = IllegalStateException("host failure")
        val thrown = assertThrows(IllegalStateException::class.java) {
            publication.initialize({
                calls++
                assertEquals(HostState.LIST_UNKNOWN, read()?.state)
                publication.initialize({ Unit }) {
                    val update = publication.invalidate()
                    publication.publish(update, MonitorListSnapshot(verified, rows.values, emptySet(), vendor))
                }
                assertEquals(HostState.LIST_UNKNOWN, read()?.state)
                throw failure
            }) { error("unexpected refresh") }
        }
        assertSame(failure, thrown)
        assertEquals(2, calls)
        assertEquals(HostState.LIST_UNKNOWN, read()?.state)
        assertTrue(generation.ready(selection))
    }

    @Test fun earlierUpdateCannotRepublishAfterAnotherThreadFailedInitialization() {
        arm()
        val publication = MonitorListPublication()
        fun read() = peekAudio({ selection }, { verified }, generation) { publication.snapshot }
        val vendor = mutableSetOf<String>()
        val previous = publication.invalidate()
        val previousVendor = vendor.toSet()
        val failure = IllegalStateException("host failure")
        val rejected = FutureTask {
            assertThrows(IllegalStateException::class.java) {
                publication.initialize({
                    vendor.add(app.packageName)
                    throw failure
                }) { error("unexpected refresh") }
            }
        }
        thread { rejected.run() }
        assertSame(failure, rejected.get(5, TimeUnit.SECONDS))
        publication.publish(previous, MonitorListSnapshot(verified, rows.values, emptySet(), previousVendor))
        assertEquals(HostState.LIST_UNKNOWN, read()?.state)
        publication.publish(publication.invalidate(), MonitorListSnapshot(verified, rows.values, emptySet(), vendor))
        assertEquals(Mask(2, 0), read()?.mask)
    }

    @Test fun concurrentUpdateStartedDuringInitializationCannotOutliveItOrReplaceNewerRows() {
        arm()
        val publication = MonitorListPublication()
        fun read() = peekAudio({ selection }, { verified }, generation) { publication.snapshot }
        val stale = MonitorListSnapshot(verified, rows.values, emptySet(), emptySet())
        val delayed = publication.initialize({
            val reentrant = FutureTask {
                publication.initialize({ Unit }) {
                    publication.publish(publication.invalidate(), stale)
                    assertEquals(HostState.LIST_UNKNOWN, read()?.state)
                }
                publication.invalidate()
            }
            thread { reentrant.run() }
            reentrant.get(5, TimeUnit.SECONDS)
        }) {}
        publication.publish(delayed, stale)
        assertEquals(HostState.LIST_UNKNOWN, read()?.state)
        val earlier = publication.invalidate()
        val latest = publication.invalidate()
        publication.publish(latest, MonitorListSnapshot(verified, rows.values, emptySet(), setOf(app.packageName)))
        publication.publish(earlier, stale)
        assertEquals(Mask(2, 0), read()?.mask)
    }

    @Test fun listLost() {
        arm()
        assertEquals(HostState.LIST_UNKNOWN, peek()?.state)
        val vendor = mutableSetOf<String>()
        list = MonitorListSnapshot(verified, rows.values, emptySet(), vendor)
        vendor.add(app.packageName)
        assertEquals(Mask(3, 0), peek()?.mask)
        list = null
        val unknown = peek()
        assertEquals(HostState.LIST_UNKNOWN, unknown?.state)
        assertEquals(Mask.EMPTY, unknown?.mask)
        list = MonitorListSnapshot(verified, rows.values, emptySet(), vendor)
        assertEquals(Mask(2, 0), peek()?.mask)
        list = MonitorListSnapshot(verified, rows.values, setOf("other.chat"), vendor)
        val taken = requireNotNull(peek())
        assertEquals(HostState.READY, taken.state)
        assertEquals(Mask.EMPTY, taken.mask)
        assertEquals(Readiness.tag(selection), taken.tag)
    }

    @Test fun evidenceRequiresTheAcknowledgedInstallationAndMergedRows() {
        assertNull(peekAudio({ Snapshot.EMPTY }, { null }, generation) { null })
        list = MonitorListSnapshot(verified, rows.values.take(1), emptySet(), emptySet())
        assertEquals(HostState.NOT_READY, peek()?.state)
        arm()
        assertEquals(Mask(1, 0), peek()?.mask)
        verified = verified.copy()
        assertNotEquals(HostState.READY, peek()?.state)
        list = MonitorListSnapshot(verified, rows.values, emptySet(), emptySet())
        assertEquals(Mask(3, 0), peek()?.mask)
        generation.revoke()
        assertEquals(HostState.NOT_READY, peek()?.state)
        arm()
        verified = Verified(selection, emptyMap())
        list = MonitorListSnapshot(verified, emptyList(), emptySet(), emptySet())
        assertEquals(HostState.NOT_READY, peek()?.state)
    }

    @Test fun rebuildOrRevocationWhileReadingCannotReturnOldEvidence() {
        arm()
        list = MonitorListSnapshot(verified, rows.values, emptySet(), emptySet())
        val rebuilt = peekAudio({ selection }, { verified }, generation) {
            list.also { list = null }
        }
        assertNotEquals(HostState.READY, rebuilt?.state)
        list = MonitorListSnapshot(verified, rows.values, emptySet(), emptySet())
        val revoked = peekAudio({ selection }, { verified }, generation) {
            list.also { generation.revoke() }
        }
        assertNotEquals(HostState.READY, revoked?.state)
        arm()
        assertNull(peekAudio({ selection }, { verified }, generation) { error("read failure") })
        assertTrue(generation.ready(selection))
    }

    @Test fun staleRequestCannotRevokeNewerAuthorization() {
        val state = MonitorGeneration()
        state.publish(first)
        state.publish(second)
        assertTrue(state.arm(second))
        assertFalse(state.arm(first))
        assertTrue(state.ready(second))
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
