package im.ixz.mirecorderextender.compat

import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.os.UserHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import im.ixz.mirecorderextender.compat.recorder.RecorderProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    private fun entry() = ResolveInfo().apply {
        activityInfo = ActivityInfo().apply {
            packageName = "com.miui.audiomonitor"
            name = "com.miui.audiomonitor.VoipRecordSettingsActivity"
            applicationInfo = ApplicationInfo().also { it.packageName = packageName }
            enabled = true
            exported = true
        }
    }

    @Test
    fun secondaryUserCannotLaunchBeforeCatalogIsReady() {
        var queries = 0
        var launches = 0
        val intent = RecorderProbe.settingsIntent(
            query = { _, _ ->
                queries++
                listOf(entry())
            },
            granted = { true },
            processUser = UserHandle.getUserHandleForUid(1_010_001),
        )
        intent?.let { launches++ }
        assertEquals(0, launches)
        assertEquals(0, queries)
        assertNull(intent)
    }

    @Test
    fun targetChanged() {
        val target = entry()
        var launches = 0
        fun attempt(activities: List<ResolveInfo>, allowed: Boolean = true): Intent? =
            RecorderProbe.settingsIntent({ _, _ -> activities }, { allowed })?.also { launches++ }

        val intent = checkNotNull(attempt(listOf(target)))
        assertEquals(ComponentName(target.activityInfo.packageName, target.activityInfo.name), intent.component)
        assertEquals("miui.intent.action.VOIPRECORD_SETTINGS", intent.action)
        assertEquals(0, intent.flags)
        launches = 0
        assertNull(attempt(emptyList()))
        assertNull(attempt(listOf(target, target)))
        assertNull(attempt(listOf(entry().apply { activityInfo.enabled = false })))
        assertNull(attempt(listOf(entry().apply { activityInfo.applicationInfo.enabled = false })))
        assertNull(attempt(listOf(entry().apply { activityInfo.exported = false })))
        assertNull(attempt(listOf(entry().apply { activityInfo.packageName = "org.example.other" })))
        assertNull(attempt(listOf(entry().apply { activityInfo.applicationInfo.packageName = "org.example.other" })))
        assertNull(attempt(listOf(entry().apply { activityInfo.name = "org.example.other.Settings" })))
        assertNull(attempt(listOf(entry().apply { activityInfo.targetActivity = "com.miui.audiomonitor.Other" })))
        target.activityInfo.permission = "org.example.access"
        assertNull(attempt(listOf(target), allowed = false))
        assertNull(RecorderProbe.settingsIntent({ _, _ -> throw SecurityException() }, { true }))
        assertEquals(0, launches)
    }
}
