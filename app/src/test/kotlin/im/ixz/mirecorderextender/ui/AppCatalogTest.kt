package im.ixz.mirecorderextender.ui

import im.ixz.mirecorderextender.config.ConnectionState
import im.ixz.mirecorderextender.core.AppIdentity
import im.ixz.mirecorderextender.core.Snapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppCatalogTest {
    private val lark = AppIdentity("com.larksuite.suite", 10001, 123L, "a".repeat(64))
    private val app = AppRow("会议", lark.packageName, identity = lark)

    @Test
    fun sameLabelKeepsBothPackages() {
        val sameLabel = listOf(app, AppRow("会议", "org.example.conference"))
        assertEquals(listOf("com.larksuite.suite"), AppCatalog.filter(sameLabel, "LARKSUITE").map { it.packageName })
        assertEquals(2, AppCatalog.filter(sameLabel, "会议").size)
    }

    @Test
    fun excludeIneligibleApps() {
        val hidden = AppRow("无桌面入口", "org.example.hidden")
        val rows = listOf(
            hidden, hidden,
            AppRow("系统", "org.example.system", system = true),
            AppRow("卸载", "org.example.removed", installed = false),
            AppRow("停用", "org.example.disabled", enabled = false),
            AppRow("模块", "im.ixz.mirecorderextender"),
            AppRow("原生", "org.example.native", native = true),
        )
        assertEquals(listOf(hidden), AppCatalog.filter(rows, "  "))
    }

    @Test
    fun oldSelectionCannotRepresentNewInstallOrNativeSwitch() {
        val snapshot = Snapshot.EMPTY.add(lark)
        fun status(row: AppRow?) = Catalog(listOfNotNull(row)).selected(snapshot).single().status
        assertEquals(AppStatus.REINSTALLED, status(app.copy(identity = lark.copy(firstInstallTime = 500))))
        assertEquals(AppStatus.NATIVE, status(app.copy(native = true)))
        assertEquals(AppStatus.MISSING, status(null))
        assertEquals(AppStatus.DISABLED, status(app.copy(enabled = false)))
        assertEquals(AppStatus.UNVERIFIED, status(app.copy(identity = null)))
        assertEquals(AppStatus.PENDING, status(app))
    }

    @Test
    fun staleSelectionStaysRemovableButCannotBeAddedTwice() {
        val snapshot = Snapshot.EMPTY.add(lark)
        val state = AppsState(
            connection = ConnectionState(connected = true, writable = true, snapshot = snapshot),
            catalog = Catalog(listOf(app.copy(identity = lark.copy(firstInstallTime = 900)))),
        )
        assertEquals(emptyList<AppRow>(), state.available())
        assertEquals(true, state.writable)
        assertEquals(false, state.copy(catalog = Catalog(emptyList(), primaryUser = false)).writable)
        assertEquals(false, state.copy(connection = state.connection.copy(needsRebind = true)).writable)
    }

    @Test
    fun missingVisibilityNeverMeansUninstalledOrAddable() {
        val catalog = Catalog(listOf(app), visible = false)
        val state = AppsState(catalog = catalog)
        assertEquals(emptyList<AppRow>(), state.available())
        assertEquals(AppStatus.UNVERIFIED, catalog.selected(Snapshot.EMPTY.add(lark)).single().status)
    }

    @Test
    fun fullSnapshotStillAllowsRemoval() {
        val snapshot = (1..128).fold(Snapshot.EMPTY) { value, i ->
            value.add(lark.copy(packageName = "org.example.app$i"))
        }
        val state = AppsState(
            connection = ConnectionState(connected = true, writable = true, snapshot = snapshot),
            catalog = Catalog(listOf(app)),
        )
        assertEquals(true, state.full)
        assertEquals(true, state.writable)
        val reduced = snapshot.remove(snapshot.entries.first())
        assertEquals(false, state.copy(connection = state.connection.copy(snapshot = reduced)).full)
    }

    @Test fun mixedVendorRows() {
        val valid = """{"PkgName":"org.example.native","TitleName":"会议","TitleName_en":"Meeting","KAY_VOIP_APPS":"key","AvtivityList":""}"""
        val mixed = """[{"PkgName":"org.example.missing"},$valid]"""
        assertNull(AppCatalog.nativePackages(mixed))
        assertEquals(setOf("org.example.native"), AppCatalog.nativeList(mixed).known)
        assertNull(AppCatalog.nativePackages("[$valid,null]"))
    }

    @Test
    fun unknownNativeConfigIsDifferentFromConfirmedMembership() {
        val entry = """{"PkgName":"org.example.native","TitleName":"会议","TitleName_en":"Meeting","KAY_VOIP_APPS":"key","AvtivityList":""}"""
        assertEquals(setOf("org.example.native"), AppCatalog.nativePackages("[$entry]"))
        for (value in listOf(null, "[]", "broken", """[{"PkgName":"org.example.native"}]""")) {
            assertNull(AppCatalog.nativePackages(value))
        }
    }
}
