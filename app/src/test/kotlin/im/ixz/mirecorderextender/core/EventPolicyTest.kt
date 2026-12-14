package im.ixz.mirecorderextender.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EventPolicyTest {
    private val policy = EventPolicy()
    private val app = AppIdentity("example.chat", 12345, 1, "a".repeat(64))
    private val snapshot = Snapshot.EMPTY.add(app)
    private val selectedVoice = EventContext(
        state = 3, packageName = app.packageName, clientUid = app.uid, sessionId = 21, source = 7,
        native = false, enterprise = false, karaoke = false, inBroadcast = true, ordinaryMiss = true,
    )

    @Test fun onlyQualifiedSourceSeven() {
        assertTrue(policy.allowExtension(selectedVoice, snapshot))
        for (other in listOf(
            selectedVoice.copy(source = 1), selectedVoice.copy(state = 1), selectedVoice.copy(state = 4),
            selectedVoice.copy(sessionId = 0), selectedVoice.copy(packageName = "different.app"),
            selectedVoice.copy(clientUid = 112345), selectedVoice.copy(clientUid = 12346),
            selectedVoice.copy(clientUid = -1), selectedVoice.copy(karaoke = true),
            selectedVoice.copy(native = true), selectedVoice.copy(ordinaryMiss = false),
        )) assertFalse(policy.allowExtension(other, snapshot))
        assertFalse(policy.allowExtension(selectedVoice, Snapshot.EMPTY))
        assertFalse(policy.allowExtension(selectedVoice, snapshot.copy(revision = 0)))
        assertFalse(policy.allowExtension(selectedVoice, snapshot.copy(entries = snapshot.entries + snapshot.entries)))
    }

    @Test fun unknownEnterpriseBranchKeepsResult() {
        val enterpriseUnknown = selectedVoice.copy(enterprise = null)
        val outsideBroadcast = selectedVoice.copy(inBroadcast = false)
        assertFalse(policy.allowExtension(enterpriseUnknown, snapshot))
        assertFalse(policy.allowExtension(selectedVoice.copy(enterprise = true), snapshot))
        assertFalse(policy.allowExtension(outsideBroadcast, snapshot))
    }
}
