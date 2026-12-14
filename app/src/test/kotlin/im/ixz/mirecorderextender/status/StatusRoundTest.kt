package im.ixz.mirecorderextender.status

import im.ixz.mirecorderextender.core.AppIdentity
import im.ixz.mirecorderextender.core.Snapshot
import im.ixz.mirecorderextender.hook.Readiness
import im.ixz.mirecorderextender.status.HostRole.AUDIO
import im.ixz.mirecorderextender.status.HostRole.FRAMEWORK
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusRoundTest {
    private val snapshot = Snapshot.EMPTY.add(AppIdentity("example.chat", 10101, 1, "a".repeat(64)))
    private val tag = checkNotNull(Readiness.tag(snapshot))
    private val evidence = HostEvidence(tag, HostState.READY, Mask(1, 0))
    private val framework = StatusReport("a".repeat(32), FRAMEWORK, evidence)
    private val audio = framework.copy(role = AUDIO)
    private var now = 500L
    private fun start(id: String = framework.id) = StatusRound(id, tag, 1, now) { now }
    private val round = start()

    @Test fun sharedUidWrongPackage() {
        assertNull(StatusWire.roleFor(1000, "other"))
        assertNull(StatusWire.roleFor(1000, null))
        assertNull(StatusWire.roleFor(1000, ""))
        assertNull(StatusWire.roleFor(101000, "android"))
        assertNull(StatusWire.roleFor(11000, "com.miui.audiomonitor"))
        assertEquals(FRAMEWORK, StatusWire.roleFor(1000, "android"))
        assertEquals(AUDIO, StatusWire.roleFor(1000, "com.miui.audiomonitor"))
        assertFalse(round.accept(FRAMEWORK, audio))
        assertFalse(round.accept(AUDIO, framework))
        assertEquals(Failure.ABSENT, round.result().audio.failure)
        assertEquals(Failure.ABSENT, round.result().framework.failure)
    }

    @Test fun eitherOrderAndOneReportPerRole() {
        for (reports in listOf(listOf(audio, framework), listOf(framework, audio))) {
            val request = start()
            assertTrue(request.accept(reports.first().role, reports.first()))
            assertFalse(request.result().complete)
            assertTrue(request.accept(reports.last().role, reports.last()))
            assertTrue(request.result().complete)
            assertFalse(request.accept(AUDIO, audio))
        }
    }

    @Test fun duplicateOrConflictCannotTurnGreen() {
        for (repeat in listOf(audio, audio.copy(evidence = HostEvidence(tag, HostState.NOT_READY)))) {
            val request = start()
            assertTrue(request.accept(AUDIO, audio))
            assertFalse(request.accept(AUDIO, repeat))
            assertTrue(request.accept(FRAMEWORK, framework))
            assertFalse(request.result().complete)
            assertEquals(Failure.ERROR, request.result().audio.failure)
            assertEquals(evidence, request.result().framework.evidence)
        }
    }

    @Test fun lateOrCancelled() {
        assertTrue(round.accept(AUDIO, audio))
        now += 3001
        assertFalse(round.accept(FRAMEWORK, framework))
        assertEquals(evidence, round.result().audio.evidence)
        assertEquals(Failure.ABSENT, round.result().framework.failure)
        val next = start("b".repeat(32))
        assertFalse(next.accept(AUDIO, audio))
        next.close()
        assertFalse(next.accept(AUDIO, audio.copy(id = next.id)))
    }

    @Test fun localRefreshConsumesMostOfTheBudget() {
        val request = StatusRound(framework.id, tag, 1, now, now + 20) { now }
        now += 19
        assertTrue(request.accept(AUDIO, audio))
        now++
        assertFalse(request.accept(FRAMEWORK, framework))
        assertEquals(evidence, request.result().audio.evidence)
        assertEquals(Failure.ABSENT, request.result().framework.failure)
    }

    @Test fun wrongBuildOrDigest() {
        for ((other, failure) in listOf(
            tag.copy(build = "release/1/" + "1".repeat(64)) to Failure.BUILD_MISMATCH,
            tag.copy(digest = "0".repeat(64)) to Failure.CONFIG_MISMATCH,
            tag.copy(revision = 2) to Failure.CONFIG_MISMATCH,
            tag.copy(type = "report") to Failure.ERROR,
            tag.copy(protocol = 1) to Failure.ERROR,
        )) {
            val request = start()
            assertFalse(request.accept(AUDIO, audio.copy(evidence = evidence.copy(tag = other))))
            assertTrue(request.accept(FRAMEWORK, framework))
            assertFalse(request.result().complete)
            assertEquals(failure, request.result().audio.failure)
            assertNull(request.result().audio.evidence)
        }
    }

    @Test fun invalidMaskAndState() {
        for (bad in listOf(
            evidence.copy(mask = Mask(2, 0)), evidence.copy(mask = Mask(0, Long.MIN_VALUE)),
            evidence.copy(mask = Mask.EMPTY), HostEvidence(tag, HostState.LIST_UNKNOWN),
        )) {
            val request = start()
            assertFalse(request.accept(FRAMEWORK, framework.copy(evidence = bad)))
            assertEquals(Failure.ERROR, request.result().framework.failure)
        }
        assertTrue(round.accept(AUDIO, audio.copy(evidence = evidence.copy(mask = Mask.EMPTY))))
        assertTrue(round.accept(FRAMEWORK, framework.copy(evidence = HostEvidence(tag, HostState.NOT_READY))))
        assertTrue(round.result().complete)
        assertEquals(Mask.EMPTY, round.result().audio.evidence?.mask)
    }
}
