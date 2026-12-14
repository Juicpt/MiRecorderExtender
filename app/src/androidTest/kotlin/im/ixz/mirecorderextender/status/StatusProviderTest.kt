package im.ixz.mirecorderextender.status

import android.database.ContentObserver
import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import im.ixz.mirecorderextender.core.AppIdentity
import im.ixz.mirecorderextender.core.Snapshot
import im.ixz.mirecorderextender.hook.Readiness
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StatusProviderTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val snapshot = Snapshot.EMPTY.add(AppIdentity("example.chat", 10101, 1, "a".repeat(64)))
    private val evidence = HostEvidence(checkNotNull(Readiness.tag(snapshot)), HostState.READY, Mask(1, 0))
    private val id = "0a".repeat(16)
    private val report = StatusReport(id, HostRole.FRAMEWORK, evidence)

    @Test fun privateEndpoint() {
        val info = checkNotNull(context.packageManager.resolveContentProvider(StatusWire.AUTHORITY, 0))
        assertEquals("im.ixz.mirecorderextender.status", info.authority)
        assertEquals("im.ixz.mirecorderextender.status.StatusProvider", info.name)
        assertEquals(context.packageName, info.processName)
        assertFalse(info.exported)
        assertFalse(info.grantUriPermissions)
        assertTrue(StatusWire.matches(info))
        info.exported = true
        assertFalse(StatusWire.matches(info))
        info.exported = false
        info.grantUriPermissions = true
        assertFalse(StatusWire.matches(info))
        info.grantUriPermissions = false
        info.enabled = false
        assertFalse(StatusWire.matches(info))
        info.enabled = true
        info.processName += ":other"
        assertFalse(StatusWire.matches(info))
        info.processName = context.packageName
        info.name += "Other"
        assertFalse(StatusWire.matches(info))
    }

    @Test fun exactRequestPath() {
        val uri = "content://im.ixz.mirecorderextender.status/check/$id"
        assertEquals(id, StatusWire.requestId(Uri.parse(uri)))
        for (bad in listOf(
            uri.uppercase(), uri.dropLast(1), uri + "0", uri + "/", uri + "?", uri + "#",
            uri.replace("check", "other"), uri.replace("/check/", "/check//"),
            uri.replace(id, id.uppercase()), uri.replace("0a", "%30a"), uri.replace("status", "status2"),
        )) assertNull(StatusWire.requestId(Uri.parse(bad)))
    }

    @Test fun bundleRoundTripAndMalformedScalars() {
        val parcel = Parcel.obtain()
        val data = try {
            parcel.writeBundle(StatusWire.bundle(report))
            parcel.setDataPosition(0)
            checkNotNull(parcel.readBundle(Bundle::class.java.classLoader))
        } finally {
            parcel.recycle()
        }
        assertEquals(report, StatusWire.parse(data))
        assertEquals(setOf("id", "role", "version", "type", "build", "protocol", "revision",
            "digest", "state", "low", "high"), data.keySet())
        for (key in data.keySet()) assertNull(StatusWire.parse(Bundle(data).apply { remove(key) }))
        fun reject(mutate: Bundle.() -> Unit) = assertNull(StatusWire.parse(Bundle(data).apply(mutate)))
        reject { putBundle("extra", Bundle()) }
        reject { putInt("low", 0) }
        reject { putLong("version", 1) }
        reject { putInt("version", 2) }
        reject { putString("id", id.uppercase()) }
        reject { putString("role", "OTHER") }
        reject { putString("state", "OTHER") }
        reject { putString("state", "NOT_READY") }
        reject { putString("build", "x".repeat(2000)) }
        reject { putString("digest", "x".repeat(64)) }
        reject { putString("type", "report") }
        reject { putInt("protocol", 0) }
        reject { putLong("revision", -1) }
    }

    @Test fun localNotificationReachesTheRegisteredParentAfterRoundOpens() = runBlocking {
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                val request = StatusWire.requestId(uri) ?: return
                for (role in HostRole.entries) StatusClient.receive(role, report.copy(role = role, id = request))
            }
        }
        context.contentResolver.registerContentObserver(Uri.parse(StatusWire.PARENT), true, observer)
        try {
            assertTrue(StatusClient.check(context, snapshot).complete)
        } finally {
            context.contentResolver.unregisterContentObserver(observer)
        }
    }

    @Test fun remainingBudgetRetainsOnlyTimelyReplies() = runBlocking {
        val now = SystemClock.elapsedRealtime()
        assertEquals(Failure.ABSENT, StatusClient.check(snapshot, now) { error("已过期") }.audio.failure)
        var late = report
        val result = withTimeout(1500) {
            StatusClient.check(snapshot, SystemClock.elapsedRealtime() + 500) { id ->
                late = report.copy(id = id)
                StatusClient.receive(HostRole.AUDIO, late.copy(role = HostRole.AUDIO))
            }
        }
        assertEquals(evidence, result.audio.evidence)
        assertEquals(Failure.ABSENT, result.framework.failure)
        assertFalse(StatusClient.receive(HostRole.FRAMEWORK, late))
    }

    @Test fun notificationFailureKeepsConfirmedEvidence() = runBlocking {
        val result = StatusClient.check(snapshot) { request ->
            StatusClient.receive(HostRole.FRAMEWORK, report.copy(id = request))
            error("模拟通知失败")
        }
        assertEquals(evidence, result.framework.evidence)
        assertEquals(Failure.ERROR, result.audio.failure)
    }

    @Test fun nonSystemCallerCannotReportAndBlockedNotifyTimesOut() = runBlocking {
        val entered = CompletableDeferred<String>()
        val release = CountDownLatch(1)
        try {
            val start = SystemClock.elapsedRealtime()
            val wait = async {
                StatusClient.check(snapshot) {
                    entered.complete(it)
                    release.await(12, TimeUnit.SECONDS)
                }
            }
            val request = withTimeout(2000) { entered.await() }
            val data = StatusWire.bundle(report.copy(id = request))
            assertNull(context.contentResolver.call(StatusWire.AUTHORITY, "report", null, data))
            assertNull(context.contentResolver.call(StatusWire.AUTHORITY, "other", null, data))
            assertTrue(StatusClient.receive(HostRole.AUDIO, report.copy(id = request, role = HostRole.AUDIO)))
            val result = withTimeout(5000) { wait.await() }
            assertEquals(Failure.ABSENT, result.framework.failure)
            assertEquals(evidence, result.audio.evidence)
            assertTrue(SystemClock.elapsedRealtime() - start in 2850L..5000L)
            assertFalse(StatusClient.receive(HostRole.FRAMEWORK, report.copy(id = request)))
        } finally {
            release.countDown()
        }
    }

    @Test fun cancelledOrSupersededChecksCannotStealTheNextReply() = runBlocking {
        val first = CompletableDeferred<String>()
        val next = CompletableDeferred<String>()
        val release = CountDownLatch(1)
        try {
            withTimeout(2000) {
                val old = async { StatusClient.check(snapshot) { first.complete(it) } }
                val oldId = first.await()
                val current = async {
                    StatusClient.check(snapshot) {
                        next.complete(it)
                        release.await(12, TimeUnit.SECONDS)
                    }
                }
                val newId = next.await()
                assertFalse(oldId == newId)
                assertFalse(old.await().complete)
                assertFalse(StatusClient.receive(HostRole.FRAMEWORK, report.copy(id = oldId)))
                assertTrue(StatusClient.receive(HostRole.FRAMEWORK, report.copy(id = newId)))
                current.cancel()
                assertFalse(StatusClient.receive(HostRole.AUDIO, report.copy(role = HostRole.AUDIO, id = newId)))
                current.join()
            }
        } finally {
            release.countDown()
        }
    }
}
