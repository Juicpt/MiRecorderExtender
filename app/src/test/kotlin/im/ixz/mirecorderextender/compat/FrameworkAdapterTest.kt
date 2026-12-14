package im.ixz.mirecorderextender.compat

import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.MonitorGeneration
import im.ixz.mirecorderextender.compat.framework.hyperos4.AudioEvents
import im.ixz.mirecorderextender.compat.framework.hyperos4.CallingIdentity
import im.ixz.mirecorderextender.compat.framework.hyperos4.FrameworkProfile
import im.ixz.mirecorderextender.compat.framework.hyperos4.HyperOsContracts
import im.ixz.mirecorderextender.compat.framework.verifiedInstallations
import im.ixz.mirecorderextender.compat.framework.hyperos4.mappedState
import im.ixz.mirecorderextender.config.SelectionStore
import im.ixz.mirecorderextender.core.AppIdentity
import im.ixz.mirecorderextender.core.Decision
import im.ixz.mirecorderextender.core.EventContext
import im.ixz.mirecorderextender.core.SessionGate
import im.ixz.mirecorderextender.core.Snapshot
import im.ixz.mirecorderextender.core.VoipEvent
import im.ixz.mirecorderextender.hook.Readiness
import im.ixz.mirecorderextender.hook.sessionsAbsent
import im.ixz.mirecorderextender.status.HostEvidence
import im.ixz.mirecorderextender.status.HostState
import im.ixz.mirecorderextender.status.Mask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameworkAdapterTest {
    private val app = AppIdentity("example.chat", 12345, 1, "a".repeat(64))
    private val selected = Snapshot.EMPTY.add(app)
    private val ready = HostEvidence(checkNotNull(Readiness.tag(selected)), HostState.READY, Mask(1, 0))
    private val paused = HostEvidence(ready.tag, HostState.NOT_READY)
    private var framework = selected
    private var hits = 0
    private var failures = 0
    private val caller = object : CallingIdentity {
        var token = 42L
        var captures = 0
        var failNextRestore = false
        override fun clear(): Long {
            captures++
            return token.also { token = 0 }
        }

        override fun restore(saved: Long) {
            if (failNextRestore) {
                failNextRestore = false
                error("restore")
            }
            token = saved
        }
    }
    private val checks = ArrayDeque<Pair<Set<Int>, (Boolean) -> Unit>>()
    private val events = AudioEvents({ framework }, { hits++ }, { failures++ }, caller) { ids, done ->
        checks += ids to done
    }
    private val start = EventContext(3, app.packageName, app.uid, 21, 7, false, false, false, true, true)
    private val stop = start.copy(state = 1)

    private fun send(event: EventContext, native: Boolean = false): Boolean =
        events.broadcast({ event }) {
            events.support(event.packageName) { native } == true && events.support(event.packageName) { native } == true
        }

    @Test fun requiresVerifiedBuildActionAndPermissionEvenWhenSignaturesMatch() {
        val profile = FrameworkProfile(
            "shennong", "OS4.0.2.0.XNBCNXM", 37,
            "miui.media.AUDIO_VOIP_RECORD_STATE_CHANGED_ACTION",
            "com.miui.permission.AUDIO_VOIP_RECORD_STATE_CHANGED_ACTION",
        )
        assertTrue(profile.supported())
        assertFalse(profile.copy(device = "other").supported())
        assertFalse(profile.copy(incremental = "OS4.0.2.1.XNBCNXM").supported())
        assertFalse(profile.copy(sdk = 36).supported())
        assertFalse(profile.copy(action = "different").supported())
        assertFalse(profile.copy(permission = "").supported())
        assertEquals(listOf(3, 1, 3, 1, null, null), listOf(0, 1, 2, 3, -1, 4).map(::mappedState))
    }

    class Recording(val clientPackageName: String, val clientUid: Int)

    class Injector {
        companion object {
            @JvmStatic fun broadcastRecorderState(state: Int, recording: Recording) = Unit
            @JvmStatic fun supportVoipMode(name: String) = name in sVoipAppList
            @JvmStatic fun supportKaraokeMode(name: String) = name in sAppList
            @JvmField val sVoipAppList = hashMapOf("example.native" to 3)
            @JvmField val sAppList = hashMapOf("example.karaoke" to 2)
            const val VOIP_ACTION = "miui.media.AUDIO_VOIP_RECORD_STATE_CHANGED_ACTION"
            const val RECEIVER_PERMISSION_VOIP = "com.miui.permission.AUDIO_VOIP_RECORD_STATE_CHANGED_ACTION"
        }
    }

    class Ordinary {
        companion object { const val ENTERPRISE_ACTIVATED = false }
    }

    class Enterprise {
        companion object { const val ENTERPRISE_ACTIVATED = true }
    }

    @Test fun actualFieldsDisambiguateOrdinaryMissKaraokeAndEnterprise() {
        val host = HyperOsContracts(Injector::class.java, Recording::class.java, Ordinary::class.java)
        assertTrue(host.profile("shennong", "OS4.0.2.0.XNBCNXM", 37).supported())
        val record = Recording("example.chat", 12345)
        assertEquals(app.packageName, host.packageName(record))
        assertEquals(12345, host.uid(record))
        assertTrue(host.ordinaryMiss("example.chat"))
        assertFalse(host.ordinaryMiss("example.native"))
        assertFalse(host.ordinaryMiss("example.karaoke"))
        val enterprise = HyperOsContracts(Injector::class.java, Recording::class.java, Enterprise::class.java)
        assertFalse(enterprise.ordinaryMiss("example.chat"))
        assertThrows(ReflectiveOperationException::class.java) {
            HyperOsContracts(Injector::class.java, Recording::class.java, String::class.java)
        }
    }

    @Test fun backgroundVerificationDropsReinstallUnknownAndAmbiguousUid() {
        val another = app.copy(packageName = "example.other", uid = 12346)
        val both = selected.add(another)
        val verified = verifiedInstallations(both, { if (it == app.packageName) app else another.copy(firstInstallTime = 7) },
            { if (it == app.uid) arrayOf(app.packageName) else arrayOf(another.packageName) })
        assertEquals(selected.entries, verified.entries)
        assertEquals(both.revision, verified.revision)
        assertTrue(verifiedInstallations(selected, { null }, { arrayOf(app.packageName) }).entries.isEmpty())
        assertTrue(verifiedInstallations(selected, { app }, { null }).entries.isEmpty())
        assertTrue(verifiedInstallations(selected, { app }, { arrayOf("example.other") }).entries.isEmpty())
        assertTrue(verifiedInstallations(selected, { app }, { arrayOf("example.other", app.packageName) }).entries.isEmpty())
    }

    @Test fun nestedCallsRestoreContext() {
        events.broadcast({ start }) {
            events.broadcast({ null }) {
                assertEquals(false, events.support(app.packageName) { false })
            }
            events.broadcast({ start.copy(enterprise = true) }) {
                assertEquals(false, events.support(app.packageName) { false })
            }
            assertEquals(false, events.support("different.app") { false })
            assertEquals(true, events.support(app.packageName) {
                assertEquals(false, events.support(app.packageName) { false })
                false
            })
            framework = Snapshot.EMPTY
            assertEquals(true, events.support(app.packageName) { false })
            assertEquals(false, events.support(app.packageName) { false })
        }
        assertEquals(false, events.support(app.packageName) { false })
        assertEquals(1, hits)
        assertTrue(send(stop))
    }

    @Test fun restoresCallingIdentityWhenSecondLookupIsInlined() {
        events.broadcast({ start }) {
            assertEquals(true, events.support(app.packageName) { false })
            assertEquals(42L, caller.token)
            // 宿主自行清除后，内联查询返回原表结果，两个恢复分支都没进入。
            caller.token = 0
        }
        assertEquals(42L, caller.token)
        assertEquals(0, hits)
    }

    @Test fun restoresCallingIdentityWhenSecondLookupThrowsAndWhenStopIsInterrupted() {
        val original = IllegalStateException("host")
        assertSame(original, assertThrows(IllegalStateException::class.java) {
            events.broadcast({ start }) {
                assertEquals(true, events.support(app.packageName) { false })
                assertEquals(42L, caller.token)
                caller.token = 0
                events.support(app.packageName) { throw original }
            }
        })
        assertEquals(42L, caller.token)
        assertTrue(send(start.copy(sessionId = 22)))
        caller.token = 99
        events.broadcast({ stop.copy(sessionId = 22) }) {
            assertEquals(true, events.support(app.packageName) { false })
            assertEquals(99L, caller.token)
            caller.token = 0
        }
        assertEquals(99L, caller.token)
        assertTrue(send(stop.copy(sessionId = 22)))
    }

    @Test fun nativeAndDeniedLookupsNeverTouchCallingIdentity() {
        assertTrue(send(start, native = true))
        assertFalse(send(start.copy(clientUid = 12346)))
        assertFalse(send(stop))
        assertEquals(0, caller.captures)
    }

    @Test fun identityFailureNeverLeaksIntoTheHostOrMasksItsException() {
        caller.failNextRestore = true
        events.broadcast({ start }) {
            assertEquals(false, events.support(app.packageName) { false })
            assertEquals(42L, caller.token)
            assertEquals(false, events.support(app.packageName) { false })
        }
        assertFalse(send(stop))
    }

    @Test fun finalRestoreFailureDoesNotReplaceTheOriginalError() {
        val original = IllegalArgumentException("host")
        assertSame(original, assertThrows(IllegalArgumentException::class.java) {
            events.broadcast({ start }) {
                assertEquals(true, events.support(app.packageName) { false })
                caller.token = 0
                caller.failNextRestore = true
                throw original
            }
        })
        assertEquals(42L, caller.token)
    }

    @Test fun nestedStopAfterSecondLookupReleasesOnlyItsStart() {
        events.broadcast({ start }) {
            assertEquals(true, events.support(app.packageName) { false })
            caller.token = 0
            assertEquals(true, events.support(app.packageName) { false })
            framework = Snapshot.EMPTY
            assertTrue(send(stop))
            assertEquals(0L, caller.token)
            assertFalse(send(stop))
        }
        assertEquals(42L, caller.token)
        framework = selected
        assertTrue(send(start.copy(sessionId = 22)))
        assertFalse(send(stop))
        assertTrue(send(stop.copy(sessionId = 22)))
    }

    @Test fun delayedFailedStartCannotRetireNewOwnerAfterNestedStop() {
        assertThrows(IllegalStateException::class.java) {
            events.broadcast({ start }) {
                repeat(2) { assertEquals(true, events.support(app.packageName) { false }) }
                assertTrue(send(stop))
                assertTrue(send(start.copy(sessionId = 22)))
                error("delayed failure")
            }
        }
        assertFalse(send(stop))
        assertTrue(send(stop.copy(sessionId = 22)))
    }

    @Test fun nativeFailureProceedsOnce() {
        var calls = 0
        val marker = IllegalStateException("native")
        assertSame(marker, assertThrows(IllegalStateException::class.java) {
            events.broadcast({ start }) {
                calls++
                events.support(app.packageName) { throw marker }
            }
        })
        assertEquals(1, calls)
        assertEquals(false, events.support(app.packageName) { false })
        assertThrows(IllegalStateException::class.java) {
            events.broadcast({ start }) {
                calls++
                assertEquals(true, events.support(app.packageName) { false })
                throw marker
            }
        }
        assertEquals(2, calls)
        assertEquals(0, hits)
        assertFalse(send(stop))
        assertTrue(send(start.copy(sessionId = 22)))
    }

    @Test fun unavailableClientUidStillRunsHostWithNoStaleContext() {
        var calls = 0
        events.broadcast({ start }) {
            events.broadcast({ error("getClientUid") }) {
                calls++
                assertEquals(false, events.support(app.packageName) { false })
            }
            assertEquals(true, events.support(app.packageName) { false })
            assertEquals(true, events.support(app.packageName) { false })
        }
        assertEquals(1, calls)
        assertEquals(1, failures)
    }

    @Test fun unselectedNativeAppUnchanged() {
        val native = start.copy(packageName = "native.chat", ordinaryMiss = false)
        assertTrue(send(native, true))
        assertFalse(send(native))
        assertTrue(send(start, true))
        assertFalse(send(start.copy(karaoke = true)))
        assertFalse(send(start.copy(ordinaryMiss = false)))
        assertFalse(send(start.copy(enterprise = null)))
        assertEquals(0, hits)
        assertFalse(send(stop))
    }

    @Test fun missingLookupNeverConfirmsAnExtension() {
        events.broadcast({ start }) { Unit }
        assertEquals(ready, events.status(ready))
        events.broadcast({ start }) { events.support(app.packageName) { false } }
        assertEquals(paused, events.status(ready))
        assertEquals(0, hits)
        assertFalse(send(stop))
        assertFalse(send(start.copy(sessionId = 30)))
    }

    @Test fun unexpectedProbeFailuresSuspendStartsButKeepStopping() {
        assertTrue(send(start))
        repeat(6) { index ->
            events.broadcast({ error("no uid") }) { Unit }
            assertEquals(if (index < 2) ready else paused, events.status(ready))
        }
        assertEquals(3, failures)
        assertTrue(send(stop))
        assertFalse(send(start.copy(sessionId = 22)))
        assertTrue(send(start.copy(sessionId = 22), native = true))
    }

    @Test fun unknownOrMatchingSessionInActiveRecordingListPreventsRelease() {
        val ids = setOf(21, 23)
        assertFalse(sessionsAbsent(ids, sequenceOf(22, 23)))
        assertFalse(sessionsAbsent(ids, sequenceOf(22, 0)))
        assertFalse(sessionsAbsent(ids, sequenceOf(-1)))
        assertFalse(sessionsAbsent(setOf(-1), emptySequence()))
        assertTrue(sessionsAbsent(ids, sequenceOf(22)))
        assertTrue(sessionsAbsent(ids, emptySequence()))
    }

    @Test fun onlyConfirmedAbsenceAfterAConflictReleasesTheLostStop() {
        assertTrue(send(start))
        assertFalse(send(start))
        assertFalse(send(start.copy(clientUid = 12346, sessionId = 22)))
        assertTrue(checks.isEmpty())
        assertFalse(send(start.copy(sessionId = 23)))
        assertFalse(send(start.copy(sessionId = 24)))
        assertEquals(setOf(21), checks.singleOrNull()?.first)
        checks.removeFirst().second(false)
        assertTrue(events.owns(app.packageName))
        assertFalse(send(start.copy(sessionId = 25)))
        checks.removeFirst().second(true)
        assertFalse(events.owns(app.packageName))
        assertFalse(send(start.copy(sessionId = 25))) // 不补发发生过冲突的请求
        assertTrue(send(start.copy(sessionId = 26)))
        assertFalse(send(stop))
        assertTrue(send(stop.copy(sessionId = 26)))
    }

    @Test fun oldAbsenceCannotDisplaceANewSessionOrAnInFlightStop() {
        assertTrue(send(start))
        assertFalse(send(start.copy(sessionId = 22)))
        assertEquals(1, checks.size)
        val previous = checks.removeFirst().second
        assertTrue(send(stop))
        assertTrue(send(start.copy(sessionId = 23)))
        previous(true)
        assertFalse(send(start.copy(sessionId = 24)))
        val current = checks.removeFirst().second
        assertThrows(IllegalStateException::class.java) {
            events.broadcast({ stop.copy(sessionId = 23) }) {
                assertEquals(true, events.support(app.packageName) { false })
                current(true)
                error("stop failed")
            }
        }
        assertTrue(send(stop.copy(sessionId = 23)))
    }

    @Test fun removedSessionStillEnds() {
        assertTrue(send(start))
        assertFalse(send(start))
        assertFalse(send(start.copy(sessionId = 22)))
        framework = Snapshot.EMPTY
        assertFalse(send(start.copy(sessionId = 23)))
        assertFalse(send(stop.copy(sessionId = 22)))
        assertFalse(send(stop.copy(clientUid = 12346)))
        assertFalse(send(stop.copy(source = 1)))
        assertFalse(send(stop.copy(enterprise = true)))
        assertTrue(send(stop))
        assertFalse(send(stop))
        framework = selected
        assertFalse(send(start))
        assertFalse(send(stop.copy(sessionId = 28)))
        assertFalse(send(start.copy(sessionId = 28)))
        assertTrue(send(start.copy(sessionId = 29)))
    }

    @Test fun failedStopDoesNotConsumeThePairing() {
        assertTrue(send(start))
        assertThrows(IllegalStateException::class.java) {
            events.broadcast({ stop }) {
                assertEquals(true, events.support(app.packageName) { false })
                assertEquals(true, events.support(app.packageName) { false })
                error("host failed")
            }
        }
        assertTrue(send(stop))
    }

    @Test fun mixedAdaptersAndLateRemoval() {
        val monitor = MonitorGeneration()
        val receiver = SessionGate()
        val voice = VoipEvent(0, app.packageName, 21, 7, starting = true)
        monitor.publish(selected)
        assertTrue(monitor.arm(selected))
        val writer = SelectionStore { true }
        assertTrue(writer.accept(selected))
        val removed = selected.remove(selected.entries.single())
        assertTrue(writer.save(removed).isSuccess)
        // 写入与两侧确认独立。双侧迟到时旧值仍可能生效。
        assertTrue(send(start))
        assertEquals(Decision.ACCEPT, receiver.decide(voice, monitor.ready(selected)))
        framework = removed
        assertTrue(send(stop))
        assertEquals(Decision.ACCEPT, receiver.decide(voice.copy(starting = false), false))
        assertFalse(send(start.copy(sessionId = 22)))
        assertTrue(monitor.ready(selected))

        // 接收端先更新，不允许旧凭据启动下一条。
        framework = selected
        monitor.publish(removed)
        assertTrue(send(start.copy(sessionId = 23)))
        assertEquals(Decision.IGNORE, receiver.decide(voice.copy(sessionId = 23), monitor.ready(selected)))
        assertFalse(monitor.arm(selected))
        val tag = checkNotNull(Readiness.tag(selected))
        assertFalse(tag.acceptedBy(tag.copy(protocol = 1), true, 1000, "android", true))
        assertNull(Readiness.tag(removed))
    }
}
