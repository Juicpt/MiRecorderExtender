package im.ixz.mirecorderextender.compat

import android.content.SharedPreferences
import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.InstalledRow
import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.Verified
import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.reconcile
import im.ixz.mirecorderextender.config.SelectionStore
import im.ixz.mirecorderextender.core.AppIdentity
import im.ixz.mirecorderextender.core.NativeEntry
import im.ixz.mirecorderextender.core.Snapshot
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Test

class MonitorSwitchTest {
    private val pkg = "com.larksuite.suite"
    private val marker = "im.ixz.mirecorderextender/switch/$pkg"
    private val app = AppIdentity(pkg, 12345, 1, "a".repeat(64))
    private val selected = Snapshot.EMPTY.add(app)
    private val candidate = selected.entries.single()
    private val enabled = mapOf(pkg to "true", marker to candidate.token)
    private val values = enabled.toMutableMap()

    // 仅代替 Android 偏好存储，实际清理规则和写入的键值均由生产代码决定。
    private val data = Proxy.newProxyInstance(
        javaClass.classLoader, arrayOf(SharedPreferences::class.java, SharedPreferences.Editor::class.java),
    ) { proxy, method, args ->
        when (method.name) {
            "getAll" -> values.toMap()
            "getString" -> values[args[0]] ?: args[1]
            "edit" -> proxy
            "putString" -> proxy.also { values[args[0] as String] = args[1] as String }
            "remove" -> proxy.also { values.remove(args[0]) }
            "commit" -> true
            else -> error(method.name)
        }
    } as SharedPreferences

    @Test fun ordinarySystemEntryCannotGainAModuleRowOrTakeOverTheNativeRow() {
        val row = InstalledRow(candidate, NativeEntry(pkg, "Lark", "key", emptyList()), 8)
        val verified = Verified(selected, mapOf(pkg to row))
        val system = setOf(pkg)
        assertEquals(emptyMap<String, InstalledRow>(), verified.extensions(system, emptySet()) { true })
        assertEquals(emptyMap<String, InstalledRow>(), verified.extensions(system, setOf(pkg)) { true })
        assertEquals(mapOf(pkg to row), verified.extensions(emptySet(), emptySet()) { true })
    }

    @Test fun upgradeBetweenBackgroundVerificationAndRenderingKeepsConsent() {
        val previous = InstalledRow(candidate, NativeEntry(pkg, "Lark", "key", emptyList()), 8)
        val verified = Verified(selected, mapOf(pkg to previous))
        val installed = verified.extensions(emptySet(), emptySet()) { it.updated == 9L }
        assertEquals(emptyMap<String, InstalledRow>(), installed)
        reconcile(data, selected, installed, emptySet())
        assertEquals(enabled, values)
        val newer = InstalledRow(candidate, NativeEntry(pkg, "Lark", "key", emptyList()), 9)
        reconcile(data, selected, mapOf(pkg to newer), emptySet())
        assertEquals(enabled, values)
    }

    @Test fun invalidSnapshotCannotMasqueradeAsConfirmedRemoval() {
        for (broken in listOf(null, "{")) {
            val store = SelectionStore()
            store.accept(selected)
            store.load(broken)
            reconcile(data, store.current(), emptyMap(), emptySet())
            assertEquals(enabled, values)
        }
    }

    @Test fun confirmedRemovalResetsOnlyExtensionSwitch() {
        val removed = selected.remove(candidate)
        reconcile(data, removed, emptyMap(), setOf(pkg))
        assertEquals(mapOf(pkg to "true"), values)
        values.putAll(enabled)
        reconcile(data, removed, emptyMap(), emptySet())
        assertEquals(mapOf(pkg to "false"), values)
    }

    @Test fun reinstallWithNewTokenCannotUseOldConsent() {
        val readded = selected.remove(candidate).add(app.copy(firstInstallTime = 11))
        val row = InstalledRow(readded.entries.single(), NativeEntry(pkg, "Lark", "key", emptyList()), 12)
        reconcile(data, readded, mapOf(pkg to row), emptySet())
        assertEquals(mapOf(pkg to "false"), values)
    }
}
