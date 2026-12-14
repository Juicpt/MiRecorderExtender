package im.ixz.mirecorderextender.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import im.ixz.mirecorderextender.config.ConnectionState
import im.ixz.mirecorderextender.config.SelectionStore
import im.ixz.mirecorderextender.core.AppIdentity
import im.ixz.mirecorderextender.core.Snapshot
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class AppsScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val lark = AppIdentity("com.larksuite.suite", 10001, 123L, "a".repeat(64))
    private val row = AppRow("Lark", lark.packageName, identity = lark)
    private val connection = MutableStateFlow(ConnectionState(
        connected = true, apiVersion = 102, system = true, remote = true, writable = true,
    ))

    private val ready = Health(
        Summary.READY, LsposedStatus.PASSED, null, HostStatus.READY, HostStatus.READY,
        checkedAtMillis = 1_700_000_000_000L,
    )

    @Test
    fun compactHome() {
        val state = AppsState(
            connection = connection.value.copy(snapshot = Snapshot.EMPTY.add(lark)),
            catalog = Catalog(listOf(row)), health = ready,
        )
        compose.setContent { AppsScreen(state, {}) { true } }
        compose.onNodeWithText("扩展已就绪").assertIsDisplayed()
        compose.onNodeWithText("检查详情").assertIsDisplayed()
        compose.onNodeWithText("系统框架").assertDoesNotExist()
        compose.onNodeWithText("待验证").assertDoesNotExist()
        compose.onNodeWithText("待实测").assertDoesNotExist()
        compose.onNodeWithText(lark.packageName).assertDoesNotExist()
        click("Lark")
        compose.onNodeWithText(lark.packageName).assertIsDisplayed()
    }

    @Test
    fun expandAndRetry() {
        var retries = 0
        val result = mutableStateOf(ready)
        compose.setContent {
            AppsScreen(AppsState(health = result.value), {
                if (it == AppsAction.Recheck) retries++
            }) { true }
        }
        click("检查详情")
        for (title in listOf("LSPosed", "录音机", "系统框架", "应用通话录音", "检查通过")) {
            compose.onNodeWithText(title).performScrollTo().assertIsDisplayed()
        }
        compose.onAllNodesWithText("已就绪").assertCountEquals(2)
        compose.onNodeWithText("检查时间", substring = true).performScrollTo().assertIsDisplayed()
        click("重新检查")
        assertEquals(1, retries)
        click("检查详情")
        compose.onNodeWithText("系统框架").assertDoesNotExist()
        compose.runOnIdle { result.value = ready.copy(summary = Summary.HISTORY, stale = true, remedy = Remedy.RECHECK) }
        compose.onNodeWithText("扩展已就绪").assertDoesNotExist()
        compose.onNodeWithText("上次检查已就绪").assertIsDisplayed()
        click("重新检查")
        assertEquals(2, retries)
    }

    @Test
    fun recheckDisabledUntilSavingFinishes() {
        var retries = 0
        val saving = mutableStateOf(true)
        compose.setContent {
            AppsScreen(AppsState(health = ready, saving = saving.value), {
                if (it == AppsAction.Recheck) retries++
            }) { true }
        }
        click("检查详情")
        compose.onNodeWithText("重新检查").performScrollTo().assertIsNotEnabled()
        compose.runOnIdle { saving.value = false }
        click("重新检查")
        assertEquals(1, retries)
    }

    @Test
    fun actionVisibleInDarkWithLargeFont() {
        val status = Health(Summary.SETUP, LsposedStatus.AUDIO_SCOPE, null, remedy = Remedy.AUDIO_SCOPE)
        var attempts = 0
        compose.setContent {
            val night = Configuration(LocalConfiguration.current).apply { uiMode = Configuration.UI_MODE_NIGHT_YES }
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f),
                LocalConfiguration provides night,
            ) {
                AppsScreen(AppsState(health = status), {}) {
                    attempts++
                    throw SecurityException()
                }
            }
        }
        compose.onNodeWithText("请在 LSPosed 中勾选「应用通话录音」。").assertIsDisplayed()
        click("检查详情")
        compose.onNodeWithText("未勾选").performScrollTo().assertIsDisplayed()
        click("重新检查")
        click("打开 AI 录音纪要")
        assertEquals(1, attempts)
        compose.onNodeWithText("请从录音机设置进入「AI 录音纪要」。").assertIsDisplayed()
    }

    @Test
    fun noResponseShowsWhichHostAndAllowsImmediateRetry() {
        val status = ready.copy(summary = Summary.UNCONFIRMED, audio = HostStatus.ABSENT, remedy = Remedy.RECHECK)
        var retries = 0
        var launches = 0
        compose.setContent {
            AppsScreen(AppsState(health = status), { if (it == AppsAction.Recheck) retries++ }) {
                ++launches > 1
            }
        }
        compose.onNodeWithText("应用通话录音未响应", substring = true).assertIsDisplayed()
        click("重新检查")
        assertEquals(1, retries)
        click("打开 AI 录音纪要")
        compose.onNodeWithText("请从录音机设置进入「AI 录音纪要」。").assertIsDisplayed()
        click("打开 AI 录音纪要")
        assertEquals(2, launches)
        compose.onNodeWithText("请从录音机设置进入「AI 录音纪要」。").assertDoesNotExist()
    }

    @Test
    fun showRemedyWhenNativeListUnknownAndNeverMarkInvalidConfigEmpty() {
        val status = ready.copy(
            summary = Summary.UNCONFIRMED, audio = HostStatus.LIST_UNKNOWN, remedy = Remedy.OPEN_SETTINGS,
        )
        val view = mutableStateOf(AppsState(health = status, catalog = Catalog(listOf(row))))
        compose.setContent { AppsScreen(view.value, {}) { true } }
        compose.onNodeWithText("请打开「AI 录音纪要」后重新检查。").assertIsDisplayed()
        compose.runOnIdle {
            view.value = view.value.copy(
                connection = connection.value.copy(writable = false),
                health = Health(Summary.SETUP, LsposedStatus.CONFIG, null, remedy = Remedy.CONFIG),
            )
        }
        compose.onNodeWithText("暂时无法读取已添加的应用").assertIsDisplayed()
        compose.onNodeWithText("还没有添加应用").assertDoesNotExist()
        compose.onNodeWithText("扩展已就绪").assertDoesNotExist()
    }

    @Test
    fun removedIcon() {
        val current = mutableStateOf(row)
        val first = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        val second = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        val third = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        val icon = mutableStateOf<Bitmap?>(null)
        compose.setContent {
            val app = current.value
            icon.value = rememberAppIcon(app, 1) { name, _ ->
                assertEquals(row.packageName, name)
                when {
                    app.identity != lark -> third
                    app.updatedAt != 0L -> second
                    else -> first
                }
            }
        }
        compose.waitUntil(5000) { icon.value === first }
        compose.runOnIdle { current.value = row.copy(updatedAt = 1234L) }
        compose.waitUntil(5000) { icon.value === second }
        compose.runOnIdle { current.value = current.value.copy(identity = lark.copy(firstInstallTime = 951L)) }
        compose.waitUntil(5000) { icon.value === third }
        compose.runOnIdle { current.value = row.copy(installed = false) }
        compose.runOnIdle { assertNull(icon.value) }
    }

    @Test
    fun sameNameSearchAndSystemBack() {
        val other = lark.copy(packageName = "org.example.other")
        show(rows = listOf(row, AppRow("Lark", other.packageName, other)))
        click("添加应用")
        compose.onNodeWithText("搜索应用名称或包名").performTextInput("lark")
        compose.onAllNodesWithText("Lark").assertCountEquals(2)
        click(other.packageName)
        compose.onNodeWithText("确认添加").assertIsDisplayed()
        compose.onAllNodesWithText(other.packageName).assertCountEquals(2)
        compose.onNodeWithText("取消").performClick()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("已添加").assertIsDisplayed()
    }

    private fun show(
        selected: Boolean = false,
        writeSucceeds: Boolean = true,
        stillEligible: Boolean = true,
        rows: List<AppRow> = listOf(row, AppRow("会议", "org.example.other")),
    ) {
        val store = SelectionStore { writeSucceeds }
        if (selected) {
            check(store.accept(Snapshot.EMPTY.add(lark)))
            connection.value = connection.value.copy(snapshot = store.current())
        }
        val factory = viewModelFactory {
            initializer {
                AppsViewModel(
                    connection,
                    read = { Catalog(rows) },
                    verify = { stillEligible },
                    save = { next ->
                        store.save(next).also {
                            connection.value = connection.value.copy(snapshot = store.current())
                        }
                    },
                )
            }
        }
        val model = compose.runOnIdle {
            ViewModelProvider(compose.activity, factory)[AppsViewModel::class.java].also { it.refresh() }
        }
        compose.setContent { AppsScreen(model.state.collectAsState().value, model::onAction) { true } }
        compose.waitUntil(5000) { model.state.value.catalog != null }
    }

    private fun click(text: String) = compose.onNodeWithText(text).performScrollTo().performClick()

    private fun chooseLark() {
        click("添加应用")
        compose.onNodeWithText("搜索应用名称或包名").performTextInput("LARKSUITE")
        compose.onNodeWithText("会议").assertDoesNotExist()
        click(lark.packageName)
        compose.onNodeWithText("LARKSUITE").assertIsNotFocused()
        compose.onNodeWithText("确认添加").assertIsDisplayed()
        compose.onNodeWithText("添加后，请在「AI 录音纪要」中开启此应用。").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun seesTestPackageWithoutLauncherAndExcludesModule() {
        val context = compose.activity.applicationContext
        val testPackage = "im.ixz.mirecorderextender.test"
        assertNull(context.packageManager.getLaunchIntentForPackage(testPackage))
        val available = AppsState(catalog = AppCatalog.read(context)).available()
        assertEquals(testPackage, available.single { it.packageName == testPackage }.identity?.packageName)
        assertEquals(false, available.any { it.packageName == context.packageName })
    }

    @Test
    fun saveFailureDoesNotAddRow() {
        show(writeSucceeds = false)
        chooseLark()
        compose.onNodeWithText("开启后，语音聊天也可能触发录音。是否自动录音取决于录音机设置。")
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("确认添加").performClick()
        compose.onNodeWithText("保存失败，已保留原配置。请检查 LSPosed 连接后重试。").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(lark.packageName).assertDoesNotExist()
        compose.onNodeWithText("还没有添加应用").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun removeExplainsEffectAndShowsBriefSuccess() {
        show(selected = true)
        click("移除")
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("Lark").assertExists()
        click("移除")
        compose.onNodeWithText("已有录音、转写和纪要会保留。重新添加后需再次开启。").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("如需立即停用，请先关闭录音机中的应用开关。").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("确认移除").performClick()
        compose.onNodeWithText("已移除").assertIsDisplayed()
        compose.onNodeWithText("Lark").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(6000L)
        compose.onNodeWithText("已移除").assertDoesNotExist()
    }

    @Test
    fun failedRemovalKeepsOriginalCandidate() {
        show(selected = true, writeSucceeds = false)
        click("移除")
        compose.onNodeWithText("确认移除").performClick()
        compose.onNodeWithText("保存失败，已保留原配置。请检查 LSPosed 连接后重试。").performScrollTo().assertIsDisplayed()
        click("Lark")
        compose.onNodeWithText(lark.packageName).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun browsableWhenDisconnectedButCannotWrite() {
        connection.value = ConnectionState()
        show()
        compose.onNodeWithText("LSPosed 未连接，请在 LSPosed 中启用模块。").assertIsDisplayed()
        click("添加应用")
        compose.onNodeWithText(lark.packageName).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("LSPosed 未连接，请在 LSPosed 中启用模块。").assertIsDisplayed()
    }

    @Test
    fun canSaveWithoutScopeButCannotClaimActive() {
        show()
        chooseLark()
        compose.onNodeWithText("确认添加").performClick()
        compose.onNodeWithText("已添加，请在 AI 录音纪要中开启").assertIsDisplayed()
        click("Lark")
        compose.onNodeWithText(lark.packageName).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("扩展已就绪").assertDoesNotExist()
        assertEquals(lark, connection.value.snapshot.entries.single().identity)
    }

    @Test
    fun identityOrNativeChangeDuringConfirmationPreventsSaving() {
        show(stillEligible = false)
        chooseLark()
        compose.onNodeWithText("确认添加").performClick()
        compose.onNodeWithText("应用或原生列表已变化，请重新选择").performScrollTo().assertIsDisplayed()
        assertEquals(Snapshot.EMPTY, connection.value.snapshot)
    }
}

class CatalogRefreshTest {
    private val row = AppRow("会议", "org.example.meeting", AppIdentity("org.example.meeting", 10001, 123L, "a".repeat(64)))
    private val visible = Catalog(listOf(row))
    private val hidden = Catalog(emptyList(), visible = false)
    private val writes = mutableListOf<Snapshot>()

    private fun exercise(
        snapshot: Snapshot = Snapshot.EMPTY,
        read: () -> Catalog,
        verify: (AppIdentity) -> Boolean = { true },
        actions: suspend AppsViewModel.() -> Unit,
    ) = runBlocking(Dispatchers.Main) {
        val store = ViewModelStore()
        try {
            val service = MutableStateFlow(ConnectionState(connected = true, writable = true, snapshot = snapshot))
            val factory = viewModelFactory {
                initializer {
                    AppsViewModel(service, read, verify) { next ->
                        writes.add(next)
                        service.value = service.value.copy(snapshot = next)
                        Result.success(next)
                    }
                }
            }
            val model = ViewModelProvider.create(store, factory)[AppsViewModel::class.java]
            withTimeout(10_000) {
                model.refresh()
                model.state.first { it.catalog != null }
                model.actions()
            }
        } finally {
            store.clear()
        }
    }

    @Test
    fun visibilityLostWhileConfirmingRejectsEvenValidPackage() {
        var catalog = visible
        exercise(read = { catalog }) {
            onAction(AppsAction.Add(row))
            assertEquals(row, state.value.edit?.row)
            catalog = hidden
            refresh()
            val refreshed = state.first { it.catalog == hidden }
            onAction(AppsAction.Confirm)
            state.first { !it.saving }
            assertEquals(0, writes.size)
            assertNull(refreshed.edit)
        }
    }

    @Test
    fun refreshInFlightRejectsStaleAdd() {
        val release = CountDownLatch(1)
        var block = false
        exercise(read = {
            if (block) check(release.await(5, TimeUnit.SECONDS))
            visible
        }) {
            try {
                onAction(AppsAction.Add(row))
                block = true
                refresh()
                onAction(AppsAction.Confirm)
                onAction(AppsAction.Add(row))
                onAction(AppsAction.Confirm)
                state.first { !it.saving }
                assertEquals(0, writes.size)
            } finally {
                release.countDown()
            }
        }
    }

    @Test
    fun nativeTakeoverWhileVerifyingPreventsCommit() {
        var catalog = visible
        val release = CountDownLatch(1)
        exercise(read = { catalog }, verify = { release.await(5, TimeUnit.SECONDS) }) {
            onAction(AppsAction.Add(row))
            onAction(AppsAction.Confirm)
            assertEquals(true, state.value.saving)
            catalog = Catalog(listOf(row.copy(native = true)))
            refresh()
            state.first { it.catalog == catalog }
            release.countDown()
            state.first { !it.saving }
            assertEquals(0, writes.size)
        }
    }

    @Test
    fun lateSuccessDismissalKeepsNewerError() {
        exercise(read = { visible }, verify = { false }) {
            onAction(AppsAction.Add(row))
            onAction(AppsAction.Confirm)
            state.first { !it.saving }
            onAction(AppsAction.DismissNotice)
            assertEquals(Notice.CHANGED, state.value.notice)
        }
    }

    @Test
    fun invisibleCatalogStillAllowsRemovingSavedCandidate() {
        val snapshot = Snapshot.EMPTY.add(checkNotNull(row.identity))
        exercise(snapshot, read = { hidden }) {
            onAction(AppsAction.Remove(hidden.selected(snapshot).single()))
            onAction(AppsAction.Confirm)
            state.first { !it.saving }
            assertEquals(listOf(Snapshot(2, emptyList())), writes)
        }
    }
}
