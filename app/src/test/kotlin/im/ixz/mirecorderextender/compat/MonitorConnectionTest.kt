package im.ixz.mirecorderextender.compat

import android.os.IBinder
import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.MonitorGeneration
import im.ixz.mirecorderextender.compat.framework.MonitorConnection
import im.ixz.mirecorderextender.compat.framework.MonitorProof
import im.ixz.mirecorderextender.compat.framework.verifiedInstallations
import im.ixz.mirecorderextender.core.AppIdentity
import im.ixz.mirecorderextender.core.Snapshot
import im.ixz.mirecorderextender.hook.HookLog
import im.ixz.mirecorderextender.hook.Readiness
import im.ixz.mirecorderextender.status.HostState
import im.ixz.mirecorderextender.status.Mask
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MonitorConnectionTest {
    private val app = AppIdentity("example.chat", 12345, 1, "a".repeat(64))
    private var current = Snapshot.EMPTY.add(app)
    private var now = 0L
    private var checks = 0
    private val pending = ArrayDeque<() -> Unit>()
    private val deaths = mutableListOf<IBinder.DeathRecipient>()
    private val active = mutableSetOf<IBinder.DeathRecipient>()
    private var dieOnLink = false
    private var alive = true
    private var onAlive: (() -> Unit)? = null
    private var onUnlink: (() -> Unit)? = null
    private val binder = Proxy.newProxyInstance(
        javaClass.classLoader, arrayOf(IBinder::class.java),
    ) { _, method, args ->
        val listener = args?.firstOrNull() as? IBinder.DeathRecipient
        when (method.name) {
            "linkToDeath" -> {
                deaths.add(checkNotNull(listener))
                active.add(listener)
                if (dieOnLink) listener.binderDied()
                null
            }
            "unlinkToDeath" -> {
                onUnlink?.invoke()
                active.remove(listener)
            }
            "isBinderAlive" -> {
                onAlive?.invoke()
                alive
            }
            else -> error(method.name)
        }
    } as IBinder
    private var prove: (Snapshot) -> MonitorProof? = { MonitorProof(it, binder) }
    private val monitor = MonitorGeneration()
    private val invalidations = mutableListOf<() -> Unit>()
    private var onProbe: ((() -> Unit) -> Unit)? = null
    private var beforeRestriction: (((Snapshot) -> Unit) -> Unit)? = null
    private var beforeProviderReply: (() -> Unit)? = null
    private var duringRead: (() -> Unit)? = null
    private var afterEnqueue: (() -> Unit)? = null
    private val connection = MonitorConnection(
        current = {
            val action = duringRead
            duringRead = null
            action?.invoke()
            current
        },
        probe = { snapshot, revoke, restrict ->
            checks++
            invalidations += revoke
            onProbe?.invoke(revoke)
            prove(snapshot)?.also {
                beforeRestriction?.invoke(restrict)
                restrict(it.verified)
                beforeProviderReply?.invoke()
            }
        },
        schedule = { delay, run ->
            pending.add { now += delay; run() }
            val action = afterEnqueue
            afterEnqueue = null
            action?.invoke()
        },
        now = { now },
        log = HookLog({ now }) { _, _ -> },
    )

    private fun drain() {
        var iterations = 0
        while (pending.isNotEmpty()) {
            check(iterations++ < 20) { "unbounded polling" }
            pending.removeFirst()()
        }
    }

    private fun dueForRefresh() {
        connection.changed()
        drain()
        now = 10_000
        afterEnqueue = ::drain
    }

    @Test fun peekAfterTenSeconds() {
        assertNull(connection.peek())
        connection.changed()
        assertEquals(HostState.NOT_READY, connection.peek()?.state)
        drain()
        now = 10_001
        val before = checks
        val peek = requireNotNull(connection.peek())
        assertEquals(Readiness.tag(current), peek.tag)
        assertEquals(HostState.READY, peek.state)
        assertEquals(Mask(1, 0), peek.mask)
        assertEquals(before, checks)
        assertEquals(0, pending.size)
        alive = false
        assertNotEquals(HostState.READY, connection.peek()?.state)
        assertEquals(0, pending.size)
        alive = true
        assertEquals(current, connection.ready(app.packageName))
        assertEquals(1, pending.size)
    }

    @Test fun restrictedOrRevoked() {
        current = current.add(app.copy(packageName = "other.chat", uid = 12346))
        dueForRefresh()
        prove = { MonitorProof(it.copy(entries = it.entries.takeLast(1)), binder) }
        val onlyB = Mask(2, 0)
        var sampled = false
        beforeProviderReply = {
            val peek = requireNotNull(connection.peek())
            assertEquals(onlyB, peek.mask)
            assertEquals(Readiness.tag(current), peek.tag)
            sampled = true
        }
        connection.ready(app.packageName)
        assertTrue(sampled)
        assertEquals(onlyB, connection.peek()?.mask)
        invalidations.first().invoke()
        assertEquals(HostState.READY, connection.peek()?.state)
        invalidations.last().invoke()
        val revoked = connection.peek()
        assertNotEquals(HostState.READY, revoked?.state)
    }

    @Test fun lastBinderCheckCannotMaskAGenerationChangeOrRevokeOnError() {
        connection.changed()
        drain()
        onAlive = { error("diagnostic failure") }
        assertNull(connection.peek())
        assertEquals(current, connection.ready(app.packageName))
        assertTrue(pending.isEmpty())
        var samples = 0
        onAlive = { if (++samples == 2) connection.changed() }
        assertNotEquals(HostState.READY, connection.peek()?.state)
        assertEquals(2, samples)
    }

    @Test fun sameLinkCanLoseAllCandidatesDuringSampling() {
        dueForRefresh()
        var sampled = false
        beforeRestriction = { restrict ->
            var samples = 0
            onAlive = { if (++samples == 2) restrict(current.copy(entries = emptyList())) }
            assertNotEquals(HostState.READY, connection.peek()?.state)
            onAlive = null
            assertEquals(HostState.NOT_READY, connection.peek()?.state)
            sampled = true
        }
        connection.ready(app.packageName)
        assertTrue(sampled)
        assertEquals(HostState.READY, connection.peek()?.state)
    }

    @Test fun peekCannotKeepTheOldSubsetAcrossHandoffOrRevocation() {
        current = current.add(app.copy(packageName = "other.chat", uid = 12346))
        connection.changed()
        drain()
        now = 10_000
        prove = { MonitorProof(it.copy(entries = it.entries.takeLast(1)), binder) }
        connection.ready(app.packageName)
        duringRead = { duringRead = ::drain }
        assertNotEquals(Mask(3, 0), connection.peek()?.mask)
        assertEquals(Mask(2, 0), connection.peek()?.mask)
        duringRead = { duringRead = { active.single().binderDied() } }
        assertNotEquals(HostState.READY, connection.peek()?.state)
        drain()
        current = current.copy()
        assertNull(connection.peek())
    }

    @Test fun healthyRefreshCompletingBeforeTheFirstRequestReturnsKeepsItReady() {
        monitor.publish(current)
        onProbe = { revoke -> check(monitor.arm(current, revoke)) }
        dueForRefresh()
        assertEquals(current, connection.ready(app.packageName))
        assertTrue(monitor.ready(current))
        assertEquals(2, checks)
        deaths.first().binderDied()
        invalidations.first().invoke()
        assertEquals(current, connection.ready(app.packageName))
        assertEquals(1, active.size)
        assertTrue(pending.isEmpty())
        monitor.revoke()
        assertEquals(Snapshot.EMPTY, connection.ready(app.packageName))
    }

    @Test fun concurrentRequestsStayReadyDuringAHealthyProbeWithoutStartingAnother() {
        dueForRefresh()
        var observed: Snapshot? = null
        onProbe = { observed = connection.ready(app.packageName) }
        val first = connection.ready(app.packageName)
        assertEquals(current, observed)
        assertEquals(current, first)
        assertEquals(2, checks)
    }

    @Test fun delayedOldCallbackAfterHandoffCannotRejectAnOverlappingRead() {
        connection.changed()
        drain()
        now = 10_000
        assertEquals(current, connection.ready(app.packageName))
        duringRead = {
            drain()
            invalidations.first().invoke()
        }
        assertEquals(current, connection.ready(app.packageName))
        assertTrue(pending.isEmpty())
    }

    @Test fun completedRefreshOnlyReturnsTheNewlyVerifiedSubset() {
        current = current.add(app.copy(packageName = "other.chat", uid = 12346))
        dueForRefresh()
        val remaining = current.copy(entries = current.entries.filter { it.identity.packageName == "other.chat" })
        prove = { MonitorProof(remaining, binder) }
        assertEquals(remaining, connection.ready(app.packageName))
        assertEquals(remaining, connection.ready("other.chat"))
    }

    @Test fun sharedUidIsExcludedBeforeProviderReplyWhileOtherVerifiedAppsStayReady() {
        val other = app.copy(packageName = "other.chat", uid = 12346)
        current = current.add(other)
        dueForRefresh()
        prove = { snapshot ->
            val verified = verifiedInstallations(snapshot, { if (it == app.packageName) app else other }) {
                if (it == app.uid) arrayOf(app.packageName, "shared.chat") else arrayOf(other.packageName)
            }
            MonitorProof(verified, binder)
        }
        var removed: Snapshot? = null
        var retained: Snapshot? = null
        beforeProviderReply = {
            removed = connection.ready(app.packageName)
            retained = connection.ready(other.packageName)
        }
        val after = connection.ready(app.packageName)
        assertNull(removed?.find(app))
        assertEquals(current.find(other), retained?.find(other))
        assertNull(after.find(app))
        assertEquals(current.find(other), after.find(other))
        assertEquals(2, checks)
    }

    @Test fun newlyQualifiedAppWaitsForTheProviderReply() {
        val other = app.copy(packageName = "other.chat", uid = 12346)
        val initial = current
        current = current.add(other)
        prove = { MonitorProof(it.copy(entries = initial.entries), binder) }
        dueForRefresh()
        prove = { MonitorProof(it, binder) }
        var observed: Snapshot? = null
        beforeProviderReply = { observed = connection.ready(other.packageName) }
        val after = connection.ready(other.packageName)
        assertEquals(initial.entries, observed?.entries)
        assertEquals(current, after)
    }

    @Test fun failedBinderCheckBlocksRequestsBeforeUnlinking() {
        dueForRefresh()
        alive = false
        var observed: Snapshot? = null
        onUnlink = {
            onUnlink = null
            observed = connection.ready(app.packageName)
        }
        assertEquals(Snapshot.EMPTY, connection.ready(app.packageName))
        assertEquals(Snapshot.EMPTY, observed)
        assertTrue(active.isEmpty())
    }

    @Test fun oldBinderDeathDuringRefreshCannotBeMaskedByAFastReconnect() {
        dueForRefresh()
        onProbe = {
            onProbe = null
            deaths.first().binderDied()
        }
        assertEquals(Snapshot.EMPTY, connection.ready(app.packageName))
        drain()
        assertEquals(current, connection.ready(app.packageName))
        assertEquals(1, active.size)
    }

    @Test fun newRevocationBeforeTheRefreshReplyImmediatelyBlocksConcurrentRequests() {
        dueForRefresh()
        var observed: Snapshot? = null
        onProbe = { revoke ->
            revoke()
            observed = connection.ready(app.packageName)
        }
        assertEquals(Snapshot.EMPTY, connection.ready(app.packageName))
        assertEquals(Snapshot.EMPTY, observed)
        assertTrue(checks in 2..5)
        assertTrue(active.isEmpty())
    }

    @Test fun sameSelectionIdentityChangeDuringRefreshInvalidatesTheFirstRequest() {
        dueForRefresh()
        onProbe = {
            onProbe = null
            connection.packageChanged("other.shared", app.uid)
        }
        assertEquals(Snapshot.EMPTY, connection.ready(app.packageName))
        assertEquals(current, connection.ready(app.packageName))
        assertEquals(1, active.size)
    }

    @Test fun expiredDemandReplyDropsThePreviousProofAndBoundsRetries() {
        dueForRefresh()
        prove = { now += 5_001; MonitorProof(it, binder) }
        assertEquals(Snapshot.EMPTY, connection.ready(app.packageName))
        assertTrue(active.isEmpty())
        assertTrue(checks in 2..5)
        assertEquals(Snapshot.EMPTY, connection.ready(app.packageName))
    }

    @Test fun failedDemandRefreshRevokesBeforeTheFirstRetry() {
        dueForRefresh()
        prove = { null }
        afterEnqueue = { pending.removeFirst()() }
        assertEquals(Snapshot.EMPTY, connection.ready(app.packageName))
        drain()
        assertTrue(active.isEmpty())
        assertTrue(checks in 2..5)
    }

    @Test fun liveBinderRevocationImmediatelyBlocksThenRearmsTheSameSelection() {
        monitor.publish(current)
        onProbe = { revoke -> check(monitor.arm(current, revoke)) }
        connection.changed()
        drain()
        assertTrue(monitor.ready(current))
        monitor.revoke()
        assertFalse(monitor.ready(current))
        assertEquals(Snapshot.EMPTY, connection.ready(app.packageName))
        monitor.publish(current)
        assertFalse(monitor.ready(current))
        drain()
        assertTrue(monitor.ready(current))
        assertEquals(current, connection.ready(app.packageName))
        assertEquals(2, checks)
    }

    @Test fun revocationBeforeReplyAndOldCallbacksCannotQualifyOrRevokeNewerProof() {
        onProbe = { it() }
        connection.changed()
        drain()
        assertEquals(Snapshot.EMPTY, connection.ready(app.packageName))
        assertTrue(checks in 2..5)
        onProbe = null
        val old = invalidations.toList()
        current = current.remove(current.entries.single()).add(app)
        connection.changed()
        drain()
        old.forEach { it() }
        assertEquals(current, connection.ready(app.packageName))
        assertTrue(pending.isEmpty())
    }

    @Test fun lostNoticeAllowsOnlyDemandDrivenBackgroundReprobe() {
        connection.changed()
        drain()
        now += 60_000
        connection.ready("other.app")
        assertTrue(pending.isEmpty())
        repeat(50) { connection.ready(app.packageName) }
        assertEquals(1, checks)
        drain()
        assertEquals(2, checks)
        assertEquals(current, connection.ready(app.packageName))
        invalidations.first().invoke()
        assertTrue(pending.isEmpty())
        connection.close()
        drain()
        invalidations.last().invoke()
        assertTrue(pending.isEmpty())
        assertEquals(Snapshot.EMPTY, connection.ready(app.packageName))
    }

    @Test fun repeatedRevocationsHaveTheSameBoundAsRepeatedDeaths() {
        connection.changed()
        drain()
        repeat(15) { invalidations.last().invoke(); drain() }
        assertTrue(checks in 2..5)
        assertEquals(Snapshot.EMPTY, connection.ready(app.packageName))
        assertTrue(active.isEmpty())
    }

    @Test fun noCheckOnEmptyOrAudioPathAndOnlyBoundedRetryOnDemand() {
        val valid = current
        current = Snapshot.EMPTY
        connection.changed()
        drain()
        assertEquals(0, checks)
        current = valid
        prove = { error("unavailable") }
        connection.changed()
        repeat(50) { assertEquals(Snapshot.EMPTY, connection.ready(app.packageName)) }
        assertEquals(0, checks)
        drain()
        assertTrue(checks in 2..6)
        val failed = checks
        now += 60_000
        connection.ready("other.app")
        drain()
        assertEquals(failed, checks)
        prove = { MonitorProof(it, binder) }
        repeat(50) { assertEquals(Snapshot.EMPTY, connection.ready(app.packageName)) }
        assertEquals(failed, checks)
        drain()
        assertEquals(failed + 1, checks)
        assertEquals(current, connection.ready(app.packageName))
    }

    @Test fun lateReplyAndOldDeathNeverReplaceANewerGeneration() {
        val old = current
        prove = {
            if (it === old) {
                current = old.remove(old.entries.single()).add(app)
                connection.changed()
            }
            MonitorProof(it, binder)
        }
        connection.changed()
        pending.removeFirst()()
        assertEquals(Snapshot.EMPTY, connection.ready(app.packageName))
        drain()
        assertEquals(current, connection.ready(app.packageName))
        val previous = deaths.last()
        current = current.copy(revision = 9)
        assertEquals(Snapshot.EMPTY, connection.ready(app.packageName))
        connection.changed()
        drain()
        previous.binderDied()
        assertEquals(current, connection.ready(app.packageName))
        assertEquals(1, active.size)
        active.single().binderDied()
        assertEquals(Snapshot.EMPTY, connection.ready(app.packageName))
        drain()
        assertEquals(current, connection.ready(app.packageName))
        assertEquals(1, active.size)
    }

    @Test fun sharedUidPackageAdditionAndRemovalInvalidateTheWholeProof() {
        connection.changed()
        drain()
        val initial = checks
        connection.packageChanged("other.unrelated", 15000)
        drain()
        assertEquals(initial, checks)
        prove = { null }
        connection.packageChanged("other.shared", 12345)
        assertEquals(Snapshot.EMPTY, connection.ready(app.packageName))
        drain()
        assertTrue(active.isEmpty())
        prove = { MonitorProof(it, binder) }
        connection.packageChanged("other.shared", 12345)
        drain()
        assertEquals(current, connection.ready(app.packageName))
        connection.packageChanged(app.packageName, -1)
        assertEquals(Snapshot.EMPTY, connection.ready(app.packageName))
        drain()
        assertEquals(current, connection.ready(app.packageName))
    }

    @Test fun repeatedlyDyingReceiverCannotStartAnUnboundedChainOfProbes() {
        connection.changed()
        drain()
        repeat(12) {
            active.singleOrNull()?.binderDied()
            drain()
        }
        assertTrue(checks in 2..5)
        assertTrue(active.isEmpty())
        val exhausted = checks
        now += 60_000
        assertEquals(Snapshot.EMPTY, connection.ready("other.app"))
        drain()
        assertEquals(exhausted, checks)
        assertEquals(Snapshot.EMPTY, connection.ready(app.packageName))
        drain()
        assertEquals(exhausted + 1, checks)
        assertEquals(current, connection.ready(app.packageName))
        active.single().binderDied()
        drain()
        assertEquals(current, connection.ready(app.packageName))
    }

    @Test fun deathDuringQualificationCannotReturnRevokedProof() {
        connection.changed()
        drain()
        duringRead = { active.single().binderDied() }
        assertEquals(Snapshot.EMPTY, connection.ready(app.packageName))
        drain()
        assertEquals(current, connection.ready(app.packageName))
    }

    @Test fun deathRevokesProofBeforeReadingTheNextConfiguration() {
        connection.changed()
        drain()
        var observed: Snapshot? = null
        duringRead = { observed = connection.ready(app.packageName) }
        active.single().binderDied()
        assertEquals(Snapshot.EMPTY, observed)
        drain()
        assertEquals(current, connection.ready(app.packageName))
    }

    @Test fun staleOrUnselectedIdentityCannotBePublishedAsVerified() {
        prove = { MonitorProof(Snapshot.EMPTY.add(app.copy(uid = 12346)), binder) }
        connection.changed()
        drain()
        assertEquals(Snapshot.EMPTY, connection.ready(app.packageName))
        assertTrue(active.isEmpty())
    }

    @Test fun deathWhileLinkingAndExpiredRepliesAreNotReady() {
        dieOnLink = true
        connection.changed()
        drain()
        assertEquals(Snapshot.EMPTY, connection.ready(app.packageName))
        assertTrue(active.isEmpty())
        dieOnLink = false
        prove = { now += 60_000; MonitorProof(it, binder) }
        connection.changed()
        drain()
        assertEquals(Snapshot.EMPTY, connection.ready(app.packageName))
        assertTrue(active.isEmpty())
    }

    @Test fun refreshFailureImmediatelyRevokesEvenWithoutANewRevision() {
        connection.changed()
        drain()
        assertEquals(current, connection.ready(app.packageName))
        prove = { null }
        connection.changed()
        assertEquals(Snapshot.EMPTY, connection.ready(app.packageName))
        drain()
        assertTrue(active.isEmpty())
        assertEquals(Snapshot.EMPTY, connection.ready(app.packageName))
        prove = { MonitorProof(it, binder) }
        connection.changed()
        drain()
        assertEquals(current, connection.ready(app.packageName))
        current = current.remove(current.entries.single())
        connection.changed()
        drain()
        assertTrue(active.isEmpty())
        assertEquals(Snapshot.EMPTY, connection.ready(app.packageName))
    }

    @Test fun closingDuringProbeOrAfterSuccessCannotRearm() {
        connection.changed()
        drain()
        assertFalse(active.isEmpty())
        prove = { connection.close(); MonitorProof(it, binder) }
        connection.changed()
        drain()
        assertTrue(active.isEmpty())
        assertNull(connection.ready(app.packageName).find(app))
        connection.changed()
        drain()
        assertEquals(2, checks)
    }
}
