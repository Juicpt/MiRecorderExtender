package im.ixz.mirecorderextender.compat

import android.os.IBinder
import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.MonitorGeneration
import im.ixz.mirecorderextender.compat.framework.MonitorConnection
import im.ixz.mirecorderextender.compat.framework.MonitorProof
import im.ixz.mirecorderextender.core.AppIdentity
import im.ixz.mirecorderextender.core.Snapshot
import im.ixz.mirecorderextender.hook.HookLog
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
            "unlinkToDeath" -> active.remove(listener)
            "isBinderAlive" -> true
            else -> error(method.name)
        }
    } as IBinder
    private var prove: (Snapshot) -> MonitorProof? = { MonitorProof(it, binder) }
    private val monitor = MonitorGeneration()
    private val invalidations = mutableListOf<() -> Unit>()
    private var onProbe: ((() -> Unit) -> Unit)? = null
    private var duringRead: (() -> Unit)? = null
    private val connection = MonitorConnection(
        current = {
            val action = duringRead
            duringRead = null
            action?.invoke()
            current
        },
        probe = { snapshot, revoke ->
            checks++
            invalidations += revoke
            onProbe?.invoke(revoke)
            prove(snapshot)
        },
        schedule = { delay, run -> pending.add { now += delay; run() } },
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
