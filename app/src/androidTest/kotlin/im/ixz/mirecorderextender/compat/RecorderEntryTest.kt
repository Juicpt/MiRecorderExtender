package im.ixz.mirecorderextender.compat

import android.content.ComponentName
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import im.ixz.mirecorderextender.compat.recorder.RecorderProbe
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RecorderEntryTest {
    @Test
    fun queryUsesExplicitNativeSettingsActivityAndNoFlags() {
        val requests = mutableListOf<Pair<Intent, Long>>()

        RecorderProbe.querySettingsEntry { intent, flags ->
            requests += intent to flags.value
            emptyList()
        }

        assertEquals(1, requests.size)
        val (intent, flags) = requests.single()
        assertEquals("miui.intent.action.VOIPRECORD_SETTINGS", intent.action)
        assertEquals(
            ComponentName("com.miui.audiomonitor", "com.miui.audiomonitor.VoipRecordSettingsActivity"),
            intent.component,
        )
        assertEquals(0L, flags)
    }
}
