package im.ixz.mirecorderextender.compat

import im.ixz.mirecorderextender.compat.recorder.AiCapability
import im.ixz.mirecorderextender.compat.recorder.RecorderComponent
import im.ixz.mirecorderextender.compat.recorder.RecorderFacts
import im.ixz.mirecorderextender.compat.recorder.RecorderProbe
import im.ixz.mirecorderextender.core.Check
import im.ixz.mirecorderextender.core.selectUnique
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecorderProbeTest {
    @Test
    fun versionIsDiagnosticOnly() {
        val expected = RecorderProbe.check(known)
        assertTrue(expected.isReady)
        assertEquals("recorder/ai_v1", expected.adapterId)
        assertEquals(expected, RecorderProbe.check(known.copy(version = "unknown", versionCode = 900000)))
    }

    @Test
    fun missingServiceBlocks() {
        val result = RecorderProbe.check(known.copy(service = null))

        assertEquals(Check.Status.UNSUPPORTED, result.status)
        assertNull(result.adapterId)
    }

    @Test
    fun timeoutCanRecover() {
        val timedOut = known.copy(aiCapability = AiCapability.TIMED_OUT)
        val result = RecorderProbe.check(timedOut)

        assertEquals(Check.Status.PENDING, result.status)
        assertEquals("recorder/ai_v1", result.adapterId)
        assertTrue(RecorderProbe.checkStructure(timedOut).isReady)
        assertTrue(RecorderProbe.check(timedOut.copy(aiCapability = AiCapability.AVAILABLE)).isReady)
    }

    @Test
    fun ambiguousMatchIsRejected() {
        assertFalse(selectUnique(listOf("v1", "v2")).isReady)
        assertFalse(selectUnique(emptyList()).isReady)
        assertFalse(selectUnique(listOf("v1", "v1")).isReady)
        assertNull(selectUnique(listOf("v1", "v2")).adapterId)
        assertEquals("v1", selectUnique(listOf("v1")).adapterId)
        assertTrue(selectUnique(listOf("v1")).isReady)
    }

    @Test
    fun foreignProviderCannotSubstituteForRecorderProvider() {
        val facts = known.copy(provider = provider.copy(packageName = "example.other"))

        assertEquals(Check.Status.UNSUPPORTED, RecorderProbe.check(facts).status)
    }

    @Test
    fun serviceMustMatchTheObservedRemoteComponent() {
        val moved = known.copy(service = service.copy(processName = "com.android.soundrecorder"))
        val private = known.copy(service = service.copy(exported = false))

        assertEquals(Check.Status.UNSUPPORTED, RecorderProbe.check(moved).status)
        assertEquals(Check.Status.UNSUPPORTED, RecorderProbe.check(private).status)
    }

    @Test
    fun aiObservationsDoNotChangeStructuralReadiness() {
        val unchecked = known.copy(aiCapability = AiCapability.NOT_OBSERVED)
        val unavailable = known.copy(aiCapability = AiCapability.UNAVAILABLE)
        val permissionRequired = known.copy(aiCapability = AiCapability.PERMISSION_REQUIRED)

        assertTrue(RecorderProbe.checkStructure(unchecked).isReady)
        assertTrue(RecorderProbe.checkStructure(unavailable).isReady)
        assertTrue(RecorderProbe.checkStructure(permissionRequired).isReady)
        assertEquals(Check.Status.PENDING, RecorderProbe.check(unchecked).status)
        assertEquals(Check.Status.UNSUPPORTED, RecorderProbe.check(unavailable).status)
        assertEquals(Check.Status.PENDING, RecorderProbe.check(permissionRequired).status)
        assertNotEquals(RecorderProbe.check(unchecked).reason, RecorderProbe.check(permissionRequired).reason)
    }

    @Test
    fun deniedVisibilityRemainsPending() {
        val unknownRecorder = known.copy(packagePresent = null)
        val unknownEntry = known.copy(settingsEntry = null, settingsVisibilityKnown = false)

        assertEquals(Check.Status.PENDING, RecorderProbe.check(unknownRecorder).status)
        assertEquals(Check.Status.PENDING, RecorderProbe.check(unknownEntry).status)
    }

    @Test
    fun explicitSettingsEntryWorksWithoutDefaultCategory() {
        val entry = RecorderProbe.querySettingsEntry { action, owner, activity, flags ->
            if (action == "miui.intent.action.VOIPRECORD_SETTINGS" &&
                owner == "com.miui.audiomonitor" &&
                activity == "com.miui.audiomonitor.VoipRecordSettingsActivity" &&
                flags == 0L
            ) {
                settingsEntry
            } else {
                null
            }
        }

        val result = RecorderProbe.checkStructure(known.copy(settingsEntry = entry))
        assertEquals(Check.Status.READY, result.status)
    }

    @Test
    fun disabledOrMissingRecorderBlocks() {
        val disabled = RecorderProbe.check(known.copy(recorderEnabled = false))
        val missing = RecorderProbe.check(known.copy(packagePresent = false))

        assertEquals(Check.Status.UNSUPPORTED, disabled.status)
        assertEquals(Check.Status.UNSUPPORTED, missing.status)
        assertNotEquals(disabled.reason, missing.reason)
    }

    @Test
    fun upgradeAndDowngradeRechecksFacts() {
        val old = known.copy(version = "8.1.0", versionCode = 801000)
        val upgraded = known.copy(version = "new", versionCode = 900000)

        assertEquals("recorder/ai_v1", RecorderProbe.check(old).adapterId)
        assertEquals("recorder/ai_v1", RecorderProbe.check(upgraded).adapterId)
        assertEquals("recorder/ai_v1", RecorderProbe.check(old).adapterId)

        val invalidEntry = old.copy(settingsEntry = settingsEntry.copy(className = "example.NewSettings"))
        assertEquals(Check.Status.UNSUPPORTED, RecorderProbe.check(invalidEntry).status)
        assertEquals(Check.Status.UNSUPPORTED, RecorderProbe.check(upgraded.copy(provider = null)).status)
        assertTrue(RecorderProbe.check(old).isReady)
    }

    private val settingsEntry = RecorderComponent(
        packageName = "com.miui.audiomonitor",
        className = "com.miui.audiomonitor.VoipRecordSettingsActivity",
        exported = true,
    )
    private val service = RecorderComponent(
        packageName = "com.android.soundrecorder",
        className = "com.android.soundrecorder.ai.airecorder.AIRecordService",
        exported = true,
        processName = "com.android.soundrecorder:remote",
    )
    private val provider = RecorderComponent(
        packageName = "com.android.soundrecorder",
        className = "com.android.soundrecorder.ai.airecorder.provider.AIRecordProvider",
        exported = true,
    )
    private val known = RecorderFacts(
        packagePresent = true,
        recorderEnabled = true,
        settingsEntry = settingsEntry,
        service = service,
        provider = provider,
        aiCapability = AiCapability.AVAILABLE,
        version = "8.2.0-99d630057",
        versionCode = 802000,
    )
}
