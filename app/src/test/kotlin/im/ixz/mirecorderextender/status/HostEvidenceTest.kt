package im.ixz.mirecorderextender.status

import im.ixz.mirecorderextender.core.AppIdentity
import im.ixz.mirecorderextender.core.Snapshot
import im.ixz.mirecorderextender.hook.Readiness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HostEvidenceTest {
    private val all128 = (0..127).fold(Snapshot.EMPTY) { snapshot, index ->
        snapshot.add(AppIdentity("example.app$index", 10000 + index, 1, "a".repeat(64)))
    }

    @Test fun lastCandidate() {
        val last = maskOf(all128, all128.entries.takeLast(1))
        assertEquals(Mask(0, Long.MIN_VALUE), last)
        val odds = maskOf(all128, all128.entries.filterIndexed { i, _ -> i % 2 == 1 })
        assertEquals(last, last.intersect(odds))
        assertEquals(Mask.EMPTY, last.intersect(maskOf(all128, all128.entries.dropLast(1))))
    }

    @Test fun boundariesAndOverflow() {
        assertTrue(Mask.EMPTY.validFor(0))
        assertFalse(Mask.EMPTY.validFor(-1))
        assertFalse(Mask.EMPTY.validFor(129))
        for ((index, expected) in mapOf(
            0 to Mask(1, 0), 63 to Mask(Long.MIN_VALUE, 0),
            64 to Mask(0, 1), 127 to Mask(0, Long.MIN_VALUE),
        )) {
            assertEquals(expected, maskOf(all128, listOf(all128.entries[index])))
            assertFalse(expected.validFor(index))
            assertTrue(expected.validFor(index + 1))
        }
        val overflow = all128.copy(entries = all128.entries + all128.entries.first())
        assertThrows(IllegalArgumentException::class.java) { maskOf(overflow, overflow.entries) }
    }

    @Test fun sameNameCannotSubstituteForTheFullCandidate() {
        val candidate = all128.entries.first()
        val changed = candidate.copy(identity = candidate.identity.copy(firstInstallTime = 2))
        val readded = Snapshot.EMPTY.add(candidate.identity).entries.single()
        assertEquals(Mask.EMPTY, maskOf(all128, listOf(changed, readded)))
    }

    @Test fun onlyReadyMayIncludeCandidates() {
        val tag = requireNotNull(Readiness.tag(all128))
        for (state in listOf(HostState.NOT_READY, HostState.LIST_UNKNOWN)) {
            assertThrows(IllegalArgumentException::class.java) { HostEvidence(tag, state, Mask(1, 0)) }
        }
    }
}
