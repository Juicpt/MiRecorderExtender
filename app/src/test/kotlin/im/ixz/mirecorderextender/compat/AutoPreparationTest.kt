package im.ixz.mirecorderextender.compat

import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.InstalledRow
import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.MonitorListPublication
import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.MonitorListSnapshot
import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.Verified
import im.ixz.mirecorderextender.core.AppIdentity
import im.ixz.mirecorderextender.core.NativeEntry
import im.ixz.mirecorderextender.core.Snapshot
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class AutoPreparationTest {
    private val publication = MonitorListPublication()
    private val identity = AppIdentity("example.chat", 12345, 1, "a".repeat(64))
    private val selection = Snapshot.EMPTY.add(identity)
    private val candidate = selection.entries.single()
    private val entry = NativeEntry(identity.packageName, identity.packageName, candidate.token)
    private val row = InstalledRow(candidate, entry, 1)
    private val verified = Verified(selection, mapOf(entry.packageName to row))
    private val prepared = MonitorListSnapshot(verified, listOf(row), emptySet(), emptySet())
    private var calls = 0

    private fun attempt(
        eligible: Boolean = true,
        initialized: Boolean = false,
        target: MonitorListPublication = publication,
        prepare: () -> Boolean = {
            target.publish(target.invalidate(), prepared)
            target.snapshot === prepared
        },
    ) = target.prepareOnce({ eligible }, { initialized }) {
        calls++
        prepare()
    }

    @Test fun coldOnce() {
        assertEquals(true, attempt())
        assertSame(prepared, publication.snapshot)
        assertNull(attempt())
        assertEquals(1, calls)
    }

    @Test fun skippedThenEligible() {
        assertNull(attempt(eligible = false))
        assertNull(attempt(initialized = true))
        assertEquals(0, calls)
        assertEquals(true, attempt())
        assertEquals(1, calls)
    }

    @Test fun nativeInFlight() {
        publication.initialize({ assertNull(attempt()) }, {})
        assertEquals(0, calls)
        assertEquals(true, attempt())
    }

    @Test fun reentrant() {
        assertEquals(true, attempt {
            assertNull(attempt { error("重复回调") })
            publication.initialize({ Unit }) {
                publication.publish(publication.invalidate(), prepared)
            }
            publication.snapshot === prepared
        })
        assertNull(attempt())
        assertEquals(1, calls)
    }

    @Test fun failedThenNativeRecovery() {
        assertEquals(false, attempt { error("故障") })
        assertNull(publication.snapshot)
        assertNull(attempt())
        publication.initialize({ Unit }) {
            publication.publish(publication.invalidate(), prepared)
        }
        assertSame(prepared, publication.snapshot)
        assertEquals(1, calls)
    }

    @Test fun freshProcess() {
        assertEquals(true, attempt())
        val fresh = MonitorListPublication()
        assertEquals(true, attempt(target = fresh))
        assertSame(prepared, fresh.snapshot)
        assertEquals(2, calls)
    }

    @Test fun nativeInitializationCanPublishWhilePreparationRuns() {
        val native = MonitorListSnapshot(verified, emptyList(), emptySet(), emptySet())
        var completedDuringPreparation = false
        assertEquals(false, attempt {
            val previous = publication.invalidate()
            val initialize = FutureTask {
                publication.initialize({ Unit }) {
                    publication.publish(publication.invalidate(), native)
                }
            }
            thread(isDaemon = true) { initialize.run() }
            initialize.get(5, TimeUnit.SECONDS)
            completedDuringPreparation = true
            publication.publish(previous, prepared)
            publication.snapshot === prepared
        })
        assertEquals(true, completedDuringPreparation)
        assertSame(native, publication.snapshot)
        assertNull(attempt())
    }
}
