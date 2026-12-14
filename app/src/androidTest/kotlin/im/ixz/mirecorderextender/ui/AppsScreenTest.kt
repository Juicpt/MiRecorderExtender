package im.ixz.mirecorderextender.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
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

    private fun show(
        selected: Boolean = false,
        writeSucceeds: Boolean = true,
        stillEligible: Boolean = true,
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
                    read = { Catalog(listOf(row, AppRow("会议", "org.example.other"))) },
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
        compose.setContent { AppsScreen(model.state.collectAsState().value, model::onAction) }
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
        compose.onNodeWithText("开启后，使用通话音源的语音聊天等场景也可能触发录音。是否自动开始取决于原生设置。")
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("确认添加").performClick()
        compose.onNodeWithText("保存失败，已保留原配置").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(lark.packageName).assertDoesNotExist()
        compose.onNodeWithText("还没有添加应用").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun removeShowsPending() {
        show(selected = true)
        click("移除")
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText(lark.packageName).assertExists()
        click("移除")
        compose.onNodeWithText("确认移除").performClick()
        compose.onNodeWithText("移除已保存，生效待确认").assertIsDisplayed()
        compose.onNodeWithText(lark.packageName).assertDoesNotExist()
    }

    @Test
    fun failedRemovalKeepsOriginalCandidate() {
        show(selected = true, writeSucceeds = false)
        click("移除")
        compose.onNodeWithText("确认移除").performClick()
        compose.onNodeWithText("保存失败，已保留原配置").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(lark.packageName).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun browsableWhenDisconnectedButCannotWrite() {
        connection.value = ConnectionState()
        show()
        compose.onNodeWithText("LSPosed 未连接").assertIsDisplayed()
        click("添加应用")
        compose.onNodeWithText(lark.packageName).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("LSPosed 未连接").assertIsDisplayed()
    }

    @Test
    fun canSaveWithoutScopeButCannotClaimActive() {
        show()
        chooseLark()
        compose.onNodeWithText("确认添加").performClick()
        compose.onNodeWithText("添加已保存，生效待确认").assertIsDisplayed()
        compose.onNodeWithText(lark.packageName).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("运行正常").assertDoesNotExist()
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
