package im.ixz.mirecorderextender.compat

import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.StartChecks
import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.switchState
import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.privacyAgreed
import im.ixz.mirecorderextender.core.AppIdentity
import im.ixz.mirecorderextender.core.NativeEntry
import im.ixz.mirecorderextender.core.NativeList
import im.ixz.mirecorderextender.core.Snapshot
import im.ixz.mirecorderextender.core.mergeNative
import im.ixz.mirecorderextender.hook.HookGroup
import im.ixz.mirecorderextender.hook.HookLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MonitorAdapterTest {
    private val base = NativeList(
        listOf("native.app"), listOf("会议"), listOf("Meet"), listOf("native"),
        listOf("native.app"), listOf("SharedScreen"),
    )
    private val app = AppIdentity("example.chat", 10011, 4, "a".repeat(64))
    private val candidate = Snapshot.EMPTY.add(app).entries.single()
    private val extra = NativeEntry(app.packageName, "Chat", "extension", listOf("SharedScreen", "Call"))
    private val additions = listOf(extra)

    @Test fun mergeTwiceIsStable() {
        val once = mergeNative(base, additions)
        assertEquals(listOf("native.app", "example.chat"), once.packages)
        assertEquals(once.packages, once.voipPackages)
        assertEquals(listOf("会议", "Chat"), once.titles)
        assertEquals(listOf("Meet", "Chat"), once.titlesEn)
        assertEquals(listOf("native", "extension"), once.keys)
        assertEquals(listOf("SharedScreen", "Call"), once.activities)
        assertEquals(once, mergeNative(once, additions))
        assertEquals(listOf("native.app"), base.packages)
    }

    @Test fun mismatchedArraysLeaveHostIntact() {
        for (misaligned in listOf(base.copy(keys = emptyList()), base.copy(titlesEn = listOf("")),
            base.copy(voipPackages = listOf("wrong.app")))) {
            assertSame(misaligned, mergeNative(misaligned, additions))
        }
        assertSame(base, mergeNative(base, listOf(extra.copy(key = "native"))))
    }

    @Test fun vendorTakeoverPreservesToggle() {
        val vendor = base.copy(
            packages = listOf(app.packageName), voipPackages = listOf(app.packageName),
        )
        assertSame(vendor, mergeNative(vendor, additions))
        val state = switchState(candidate, "true", candidate.token, vendor = true)
        assertFalse(state.resetNative)
        assertTrue(state.isEnabledForCurrentToken)
    }

    @Test fun nativeEntryWinsWithoutOldConsent() {
        val old = switchState(candidate, "true", null, vendor = true)
        assertFalse(old.resetNative)
        assertFalse(old.isEnabledForCurrentToken)
        assertFalse(switchState(candidate, "false", candidate.token, vendor = false).isEnabledForCurrentToken)
    }

    @Test fun readdStartsOff() {
        val addedAgain = Snapshot.EMPTY.add(app).entries.single()
        val readded = switchState(addedAgain, "true", candidate.token, vendor = false)
        assertTrue(readded.resetNative)
        assertFalse(readded.isEnabledForCurrentToken)
        assertTrue(switchState(candidate, "true", null, vendor = false).resetNative)
    }

    @Test fun currentHostPrivacyBranchWinsOverStaleAgreement() {
        val plainOnly = mapOf(
            "persist.sys.voip_record_ai.privacy" to "reject", "persist.sys.voip_record.privacy" to "accept",
        )
        val aiOnly = mapOf(
            "persist.sys.voip_record_ai.privacy" to "accept", "persist.sys.voip_record.privacy" to "reject",
        )
        assertTrue(privacyAgreed("CN", false, plainOnly::get))
        assertFalse(privacyAgreed("CN", true, plainOnly::get))
        assertTrue(privacyAgreed("CN", true, aiOnly::get))
        assertFalse(privacyAgreed("CN", false, aiOnly::get))
        assertFalse(privacyAgreed("CN", true) { null })
    }

    @Test fun unknownCapabilityDoesNotFallBackToConsentAndCanRecover() {
        val values = mapOf("persist.sys.voip_record_ai.privacy" to "accept")
        assertFalse(privacyAgreed("CN", null, values::get))
        assertTrue(privacyAgreed("CN", true, values::get))
        assertFalse(privacyAgreed("CN", false, values::get))
        assertFalse(privacyAgreed("", true, values::get))
    }

    @Test fun blockedOrDisabledNeverStarts() {
        val allowed = StartChecks(candidate, app, true, false, true, true, true, true, true)
        assertTrue(allowed.permitsStart())
        for (denied in listOf(
            allowed.copy(installed = app.copy(firstInstallTime = 12)),
            allowed.copy(installed = null), allowed.copy(ready = false), allowed.copy(blocked = true),
            allowed.copy(globalEnabled = false), allowed.copy(privacyAgreed = false),
            allowed.copy(enabledForToken = false), allowed.copy(serviceIdle = false),
            allowed.copy(structureReady = false),
        )) assertFalse(denied.permitsStart())
    }

    @Test fun failedRollbackMustNeverAllowPartialHooksToActivate() {
        val group = HookGroup()
        group.install(listOf({ { error("no rollback") } }, { error("binding failed") }))
        assertFalse(group.install(listOf({ {} })))
        assertFalse(group.enabled)
    }

    @Test fun repeatedStatusIsThrottledWithoutHidingOtherStages() {
        var now = 0L
        val emitted = mutableListOf<Pair<Int, String>>()
        val log = HookLog({ now }) { priority, message -> emitted.add(priority to message) }
        repeat(10) { log.info("已装载") }
        log.info("已核验")
        log.warn("核验失败")
        assertEquals(listOf(4 to "已装载", 4 to "已核验", 5 to "核验失败"), emitted)
        now = 60_001L
        log.info("已装载")
        assertEquals(4, emitted.size)
    }

    @Test fun installFailureLeavesGroupOff() {
        val group = HookGroup()
        var attached = 0
        group.install(listOf({
            attached++
            val rollback = { attached -= 1 }
            rollback
        }, { error("second hook unavailable") }))
        assertFalse(group.enabled)
        assertEquals(0, attached)
        val complete = HookGroup()
        complete.install(listOf({ {} }))
        assertTrue(complete.enabled)
    }
}
