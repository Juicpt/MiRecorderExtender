package im.ixz.mirecorderextender.ui

import im.ixz.mirecorderextender.compat.recorder.RecorderIssue
import im.ixz.mirecorderextender.config.ConnectionState
import im.ixz.mirecorderextender.core.AppIdentity
import im.ixz.mirecorderextender.core.Snapshot
import im.ixz.mirecorderextender.hook.Readiness
import im.ixz.mirecorderextender.status.Failure
import im.ixz.mirecorderextender.status.HostEvidence
import im.ixz.mirecorderextender.status.HostState
import im.ixz.mirecorderextender.status.Mask
import im.ixz.mirecorderextender.status.Reply
import im.ixz.mirecorderextender.status.RoundResult
import org.junit.Assert.assertEquals
import org.junit.Test

class HealthCheckTest {
    private val apps = (1..128).map { AppIdentity("org.example.app$it", 10000 + it, 1, "a".repeat(64)) }
    private val snapshot = apps.fold(Snapshot.EMPTY, Snapshot::add)
    private val tag = checkNotNull(Readiness.tag(snapshot))
    private val connection = ConnectionState(
        connected = true, apiVersion = 102, system = true, remote = true, writable = true,
        systemScope = true, audioScope = true, snapshot = snapshot,
    )
    private val catalog = Catalog(
        apps.map { AppRow(it.packageName, it.packageName, it) }, knownBuild = true, recorderIssue = null,
    )
    private val first = Mask(1, 0)
    private val last = Mask(0, Long.MIN_VALUE)
    private fun ready(mask: Mask) = Reply(HostEvidence(tag, HostState.READY, mask), null)
    private val success = RoundResult(ready(first), ready(first))
    private fun check(
        service: ConnectionState = connection, local: Catalog? = catalog, reports: RoundResult? = success,
    ) = HealthCheck.evaluate(service, local, reports)

    @Test fun disjoint() = assertEquals(Summary.NO_COMMON, check(reports = success.copy(audio = ready(last))).summary)
    @Test fun lastBitMatches() = assertEquals(Summary.READY, check(reports = RoundResult(ready(last), ready(last))).summary)
    @Test fun unknownLocalVendorListUsesHostEvidence() = assertEquals(Summary.READY, check().summary)
    @Test fun verifiedEmptyAudioList() =
        assertEquals(Summary.NO_COMMON, check(reports = success.copy(audio = ready(Mask.EMPTY))).summary)

    @Test fun invalidIdentityExcludedFromIntersection() {
        val row = catalog.rows.first().copy(identity = apps.first().copy(firstInstallTime = 2))
        assertEquals(Summary.NO_COMMON, check(local = catalog.copy(rows = catalog.rows.drop(1) + row)).summary)
    }

    @Test fun allInvalid() = assertEquals(Summary.INVALID_APPS, check(local = catalog.copy(rows = emptyList())).summary)
    @Test fun hidden() = assertEquals(Summary.UNCONFIRMED, check(local = catalog.copy(visible = false)).summary)
    @Test fun empty() = assertEquals(Summary.EMPTY, check(connection.copy(snapshot = Snapshot.EMPTY)).summary)
    @Test fun loading() = assertEquals(Summary.CHECKING, check(local = null).summary)
    @Test fun checking() = assertEquals(Summary.CHECKING, check(reports = null).summary)
    @Test fun missingScope() = assertEquals(Remedy.AUDIO_SCOPE, check(connection.copy(audioScope = false)).remedy)
    @Test fun unsupported() = assertEquals(Summary.UNSUPPORTED, check(local = catalog.copy(knownBuild = false)).summary)
    @Test fun nonOwner() = assertEquals(Remedy.PRIMARY_USER, check(local = catalog.copy(primaryUser = false)).remedy)
    @Test fun corruptConfig() = assertEquals(Remedy.CONFIG, check(connection.copy(writable = false)).remedy)
    @Test fun missing() =
        assertEquals(Remedy.INSTALL_RECORDER, check(local = catalog.copy(recorderIssue = RecorderIssue.MISSING)).remedy)
    @Test fun disabled() =
        assertEquals(Remedy.ENABLE_RECORDER, check(local = catalog.copy(recorderIssue = RecorderIssue.DISABLED)).remedy)

    @Test fun absentKeepsOtherEvidence() {
        val result = check(reports = success.copy(audio = Reply(null, Failure.ABSENT)))
        assertEquals(Summary.UNCONFIRMED, result.summary)
        assertEquals(HostStatus.READY, result.framework)
        assertEquals(HostStatus.ABSENT, result.audio)
    }

    @Test fun waitingForInitialization() = assertEquals(Summary.UNCONFIRMED,
        check(reports = success.copy(framework = Reply(HostEvidence(tag, HostState.NOT_READY), null))).summary)

    @Test fun waitingForNativeList() = assertEquals(Remedy.OPEN_SETTINGS,
        check(reports = success.copy(audio = Reply(HostEvidence(tag, HostState.LIST_UNKNOWN), null))).remedy)

    @Test fun olderBuild() = assertEquals(Remedy.RESTART,
        check(reports = success.copy(framework = Reply(null, Failure.BUILD_MISMATCH))).remedy)

    @Test fun oldProcess() = assertEquals(Remedy.RESTART, check(connection.copy(audioOutdated = true)).remedy)
}
