package im.ixz.mirecorderextender.ui

import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import im.ixz.mirecorderextender.compat.recorder.RecorderIssue
import im.ixz.mirecorderextender.config.ConnectionState
import im.ixz.mirecorderextender.core.AppIdentity
import im.ixz.mirecorderextender.core.Snapshot
import im.ixz.mirecorderextender.hook.Readiness
import im.ixz.mirecorderextender.status.HostEvidence
import im.ixz.mirecorderextender.status.HostState
import im.ixz.mirecorderextender.status.Mask
import im.ixz.mirecorderextender.status.Reply
import im.ixz.mirecorderextender.status.RoundResult
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckRefreshTest {
    private val app = AppIdentity("org.example.chat", 10111, 100, "a".repeat(64))
    private val row = AppRow("会议", app.packageName, app)
    private val extra = app.copy(packageName = "org.example.extra")
    private val another = AppRow("另一应用", extra.packageName, extra)
    private val snapshot = Snapshot.EMPTY.add(app)
    private val connection = MutableStateFlow(ConnectionState(
        connected = true, apiVersion = 102, system = true, remote = true, writable = true,
        systemScope = true, audioScope = true, snapshot = snapshot,
    ))
    private val catalog = Catalog(listOf(row), knownBuild = true, recorderIssue = null)
    private val ready = Reply(HostEvidence(checkNotNull(Readiness.tag(snapshot)), HostState.READY, Mask(1, 0)), null)
    private var requests = 0
    private val reply = RoundResult(ready, ready)

    private fun exercise(
        read: () -> Catalog = { catalog },
        refreshConnection: suspend () -> ConnectionState = { connection.value },
        inspect: suspend (ConnectionState) -> ConnectionState = { it },
        respond: suspend () -> RoundResult = { reply },
        now: () -> Long = SystemClock::elapsedRealtime,
        waitExpiry: suspend (Long) -> Unit = { delay(it) },
        actions: suspend AppsViewModel.() -> Unit,
    ) = runBlocking(Dispatchers.Main) {
        val store = ViewModelStore()
        try {
            val factory = viewModelFactory {
                initializer {
                    AppsViewModel(connection, read, { true },
                        refreshConnection = refreshConnection, inspectTargets = inspect, now = now, waitExpiry = waitExpiry,
                        diagnose = { _, _ -> requests++; respond() },
                        save = {
                            connection.value = connection.value.copy(snapshot = it)
                            Result.success(it)
                        },
                    )
                }
            }
            val model = ViewModelProvider.create(store, factory)[AppsViewModel::class.java]
            withTimeout(8000) {
                model.resume()
                model.actions()
            }
        } finally {
            store.clear()
        }
    }

    @Test fun missingScope() {
        connection.value = connection.value.copy(audioScope = false)
        exercise {
            val health = state.first { it.health.checkedAtMillis != null }.health
            assertEquals(Remedy.AUDIO_SCOPE, health.remedy)
            assertEquals(0, requests)
        }
    }

    @Test fun oldRefreshFinishes() {
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        exercise(read = {
            if (entered.complete(Unit)) {
                release.await(5, TimeUnit.SECONDS)
                catalog
            } else catalog.copy(rows = emptyList())
        }) {
            entered.await()
            connection.value = connection.value.copy(generation = 2)
            state.first { it.health.summary == Summary.INVALID_APPS }
            release.countDown()
            delay(150)
            assertEquals(Summary.INVALID_APPS, state.value.health.summary)
            assertEquals(emptyList<AppRow>(), state.value.catalog?.rows)
            assertEquals(0, requests)
        }
    }

    @Test fun sameConfigRebindInvalidatesReady() {
        val next = CompletableDeferred<RoundResult>()
        exercise(respond = { if (requests == 1) reply else next.await() }) {
            state.first { it.health.summary == Summary.READY }
            connection.value = connection.value.copy(generation = 2)
            assertNotEquals(Summary.READY, state.first { it.connection.generation == 2L }.health.summary)
            next.complete(reply)
            state.first { it.health.summary == Summary.READY }
            assertEquals(2, requests)
        }
    }

    @Test fun replacedInstallation() {
        var current = catalog
        exercise(read = { current }) {
            state.first { it.health.summary == Summary.READY }
            current = catalog.copy(rows = listOf(row.copy(identity = app.copy(firstInstallTime = 200))))
            packageChanged(app.packageName, -1)
            assertNotEquals(Summary.READY, state.value.health.summary)
            state.first { it.health.summary == Summary.INVALID_APPS }
            assertEquals(1, requests)
        }
    }

    // 先核对包变更同步清空旧结果，再允许第二次本机检查发布进度。
    private fun holdRecheckUntil(release: CompletableDeferred<Unit>): suspend () -> ConnectionState {
        val reads = AtomicInteger()
        return {
            if (reads.incrementAndGet() == 2) release.await()
            connection.value
        }
    }

    @Test fun sharedUidPackageInstallInvalidatesReadyButOtherUidsDoNot() {
        val allowRecheck = CompletableDeferred<Unit>()
        val unavailable = Reply(HostEvidence(ready.evidence!!.tag, HostState.NOT_READY), null)
        exercise(refreshConnection = holdRecheckUntil(allowRecheck), respond = {
            if (requests == 1) reply else reply.copy(framework = unavailable)
        }) {
            state.first { it.health.summary == Summary.READY }
            packageChanged("org.example.other", app.uid + 1)
            assertEquals(Summary.READY, state.value.health.summary)
            packageChanged(extra.packageName, app.uid)
            assertEquals(Health(), state.value.health)
            allowRecheck.complete(Unit)
            state.first { it.health.summary == Summary.UNCONFIRMED }
            assertEquals(2, requests)
        }
    }

    @Test fun sharedUidPackageRemovalDiscardsPendingReport() {
        val allowRecheck = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Job>()
        val release = CompletableDeferred<RoundResult>()
        exercise(refreshConnection = holdRecheckUntil(allowRecheck), respond = {
            if (entered.complete(currentCoroutineContext().job)) {
                withContext(NonCancellable) { release.await() }
            } else reply.copy(framework = Reply(ready.evidence!!.copy(mask = Mask.EMPTY), null))
        }) {
            val oldRequest = entered.await()
            try {
                packageChanged(extra.packageName, app.uid)
                assertTrue(oldRequest.isCancelled)
                assertEquals(Health(), state.value.health)
                allowRecheck.complete(Unit)
                state.first { it.health.summary == Summary.NO_COMMON }
            } finally {
                release.complete(reply)
            }
            oldRequest.join()
            assertEquals(Summary.NO_COMMON, state.value.health.summary)
            assertEquals(2, requests)
        }
    }

    @Test fun expiredWithoutPoll() {
        var clock = 0L
        val timer = CompletableDeferred<Long>()
        val expire = CompletableDeferred<Unit>()
        exercise(now = { clock }, waitExpiry = { timer.complete(it); expire.await() }) {
            resume()
            assertEquals(60_001L, timer.await())
            assertEquals(Summary.READY, state.value.health.summary)
            clock = 60_001L
            expire.complete(Unit)
            val old = state.first { it.health.stale }.health
            assertNotEquals(Summary.READY, old.summary)
            assertTrue(old.checkedAtMillis != null)
            assertEquals(1, requests)
        }
    }

    @Test fun pauseRejectsLateReportAndResumeChecksAgain() {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<RoundResult>()
        exercise(respond = { entered.complete(Unit); withContext(NonCancellable) { release.await() } }) {
            entered.await()
            pause()
            release.complete(reply)
            delay(100)
            assertNotEquals(Summary.READY, state.value.health.summary)
            resume()
            state.first { it.health.summary == Summary.READY }
            assertEquals(2, requests)
        }
    }

    @Test fun connectionFailureKeepsCatalogAndRecovers() {
        var fail = true
        exercise(refreshConnection = { if (fail) error("模拟异常") else connection.value }) {
            state.first { it.health.checkedAtMillis != null }
            assertEquals(catalog, state.value.catalog)
            assertEquals(snapshot, state.value.connection.snapshot)
            assertEquals(0, requests)
            fail = false
            recheck()
            state.first { it.health.summary == Summary.READY }
        }
    }

    @Test fun replacingRequestRejectsLateReply() {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<RoundResult>()
        exercise(respond = {
            if (entered.complete(Unit)) withContext(NonCancellable) { release.await() }
            else reply.copy(audio = Reply(ready.evidence!!.copy(mask = Mask.EMPTY), null))
        }) {
            entered.await()
            recheck()
            state.first { it.health.summary == Summary.NO_COMMON }
            release.complete(reply)
            delay(100)
            assertEquals(Summary.NO_COMMON, state.value.health.summary)
            assertEquals(2, requests)
        }
    }

    @Test fun slowTargetQueryCannotDelayReports() {
        val release = CountDownLatch(1)
        exercise(inspect = { release.await(5, TimeUnit.SECONDS); it }) {
            try {
                withTimeout(1500) { state.first { it.health.summary == Summary.READY } }
                assertEquals(1, requests)
            } finally {
                release.countDown()
            }
        }
    }

    @Test fun blockedConnectionKeepsRecorderFailureVisible() {
        val release = CountDownLatch(1)
        exercise(read = { catalog.copy(recorderIssue = RecorderIssue.MISSING) }, refreshConnection = {
            release.await(6, TimeUnit.SECONDS)
            connection.value
        }) {
            try {
                withTimeout(1000) { state.first { !it.refreshing } }
                val health = withTimeout(4000) { state.first { it.health.checkedAtMillis != null }.health }
                assertEquals(Remedy.INSTALL_RECORDER, health.remedy)
                assertEquals(LsposedStatus.UNKNOWN, health.lsposed)
                assertEquals(0, requests)
            } finally {
                release.countDown()
            }
        }
    }

    @Test fun installDuringInitialReadRefreshesOnBrowse() {
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        exercise(read = {
            if (entered.complete(Unit)) {
                release.await(5, TimeUnit.SECONDS)
                catalog
            } else catalog.copy(rows = listOf(row, another))
        }) {
            entered.await()
            packageChanged(extra.packageName, -1)
            onAction(AppsAction.Browse)
            onAction(AppsAction.Search(extra.packageName))
            release.countDown()
            val fresh = state.first { !it.refreshing }
            assertEquals(listOf(another), fresh.available())
            onAction(AppsAction.Add(another))
            assertEquals(another, state.value.edit?.row)
        }
    }

    @Test fun lateCatalogCanBeBrowsedWithoutRestartingDiagnosis() {
        val reads = AtomicInteger()
        val release = CountDownLatch(1)
        exercise(read = {
            reads.incrementAndGet()
            release.await(6, TimeUnit.SECONDS)
            catalog.copy(rows = listOf(row, another))
        }) {
            val timeout = withTimeout(4500) { state.first { it.health.checkedAtMillis != null } }.health
            assertEquals(Summary.UNCONFIRMED, timeout.summary)
            onAction(AppsAction.Browse)
            release.countDown()
            val available = withTimeout(1500) { state.first { another in it.available() } }
            assertEquals(1, reads.get())
            assertEquals(timeout, available.health)
            assertEquals(0, requests)
            onAction(AppsAction.Add(another))
            assertEquals(another, state.value.edit?.row)
        }
    }

    @Test fun slowRecheckKeepsOldRowsForSearchButRejectsStaleAdd() {
        val reads = AtomicInteger()
        val release = CountDownLatch(1)
        exercise(read = {
            if (reads.incrementAndGet() == 1) catalog.copy(rows = listOf(row, another))
            else {
                release.await(6, TimeUnit.SECONDS)
                catalog
            }
        }) {
            state.first { it.health.summary == Summary.READY }
            recheck()
            val timeout = withTimeout(4500) { state.first { it.health.checkedAtMillis != null } }
            assertEquals(Summary.UNCONFIRMED, timeout.health.summary)
            onAction(AppsAction.Browse)
            onAction(AppsAction.Search(extra.packageName))
            assertEquals(listOf(another), state.value.available())
            onAction(AppsAction.Add(another))
            assertEquals(null, state.value.edit)
            release.countDown()
            val fresh = withTimeout(1500) { state.first { !it.refreshing } }
            assertTrue(fresh.available().isEmpty())
            assertEquals(timeout.health, fresh.health)
            assertEquals(1, requests)
        }
    }

    @Test fun blockedCatalogDoesNotLockRemoval() {
        val release = CountDownLatch(1)
        exercise(read = { release.await(6, TimeUnit.SECONDS); catalog }) {
            val after = withTimeout(4500) { state.first { it.health.checkedAtMillis != null } }
            assertFalse(checkNotNull(after.catalog).visible)
            assertTrue(after.writable)
            release.countDown()
            onAction(AppsAction.Remove(checkNotNull(after.catalog).selected(snapshot).single()))
            onAction(AppsAction.Confirm)
            state.first { it.health.summary == Summary.EMPTY }
            assertEquals(Notice.REMOVED, state.value.notice)
        }
    }

    @Test fun removalWhileCheckingInvalidatesPreviousResult() {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<RoundResult>()
        exercise(respond = { entered.complete(Unit); release.await() }) {
            entered.await()
            onAction(AppsAction.Remove(catalog.selected(snapshot).single()))
            onAction(AppsAction.Confirm)
            state.first { it.health.summary == Summary.EMPTY }
            release.complete(reply)
            delay(100)
            assertEquals(Summary.EMPTY, state.value.health.summary)
            assertEquals(1, requests)
        }
    }
}
