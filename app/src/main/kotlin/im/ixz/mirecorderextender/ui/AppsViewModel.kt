package im.ixz.mirecorderextender.ui

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import im.ixz.mirecorderextender.config.ConnectionState
import im.ixz.mirecorderextender.core.AppIdentity
import im.ixz.mirecorderextender.core.Candidate
import im.ixz.mirecorderextender.core.Snapshot
import im.ixz.mirecorderextender.status.Failure
import im.ixz.mirecorderextender.status.Reply
import im.ixz.mirecorderextender.status.RoundResult
import im.ixz.mirecorderextender.status.TIMEOUT_MS
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

sealed interface AppsAction {
    data object Recheck : AppsAction
    data object DismissNotice : AppsAction
    data object Browse : AppsAction
    data class Search(val query: String) : AppsAction
    data class Add(val row: AppRow) : AppsAction
    data class Remove(val app: SelectedApp) : AppsAction
    data object Confirm : AppsAction
    data object Cancel : AppsAction
}

data class Edit(val row: AppRow, val remove: Candidate? = null)

enum class Notice { ADDED, REMOVED, FAILED, CHANGED }

data class AppsState(
    val connection: ConnectionState = ConnectionState(),
    val catalog: Catalog? = null,
    val refreshing: Boolean = false,
    val browsing: Boolean = false,
    val query: String = "",
    val edit: Edit? = null,
    val saving: Boolean = false,
    val notice: Notice? = null,
    val health: Health = Health(),
) {
    val writable get() = connection.connected && connection.writable && !connection.needsRebind &&
        catalog?.primaryUser == true && !saving

    val full get() = connection.snapshot.entries.size >= 128

    fun available(): List<AppRow> {
        if (catalog?.visible != true || !catalog.primaryUser) return emptyList()
        val selected = connection.snapshot.entries.mapTo(mutableSetOf()) { it.identity.packageName }
        return AppCatalog.filter(catalog.rows, query).filterNot { it.packageName in selected }
    }
}

class AppsViewModel internal constructor(
    private val connection: StateFlow<ConnectionState>,
    private val read: () -> Catalog,
    private val verify: (AppIdentity) -> Boolean,
    private val refreshConnection: suspend () -> ConnectionState = { connection.value },
    private val inspectTargets: suspend (ConnectionState) -> ConnectionState = { it },
    private val diagnose: suspend (Snapshot, Long) -> RoundResult = { _, _ -> error("未连接状态服务") },
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val waitExpiry: suspend (Long) -> Unit = { delay(it) },
    private val save: suspend (Snapshot) -> Result<Snapshot>,
) : ViewModel() {
    private val mutable = MutableStateFlow(AppsState(connection = connection.value))
    val state: StateFlow<AppsState> = mutable.asStateFlow()
    private var refreshJob: Job? = null

    private var foreground = false
    private var nextRequestAt = 0L
    private var directoryDirty = false

    init {
        viewModelScope.launch {
            connection.collect { current ->
                val old = state.value
                if (current == old.connection) return@collect
                val invalidate = !current.writable || current.snapshot != old.connection.snapshot ||
                    current.generation != old.connection.generation
                mutable.value = old.copy(
                    connection = current, edit = old.edit.takeUnless { invalidate }, health = Health(),
                )
                recheck()
            }
        }
    }

    fun resume() {
        if (foreground) return
        foreground = true
        recheck()
    }

    fun pause() {
        foreground = false
        refreshJob?.cancel()
        mutable.value = state.value.copy(refreshing = false, health = Health())
    }

    fun packageChanged(name: String?, uid: Int) {
        // 与框架端一致。同 UID 的其他包安装或卸载也会改变候选的唯一归属。
        if (name == "com.android.soundrecorder" || name == "com.miui.audiomonitor" || state.value.browsing ||
            connection.value.snapshot.entries.any { it.identity.packageName == name || it.identity.uid == uid }
        ) recheck() else directoryDirty = true
    }

    fun refresh() = if (foreground) recheck() else resume()

    fun recheck() {
        if (!foreground) return
        refreshJob?.cancel()
        directoryDirty = false
        val old = state.value
        mutable.value = old.copy(refreshing = true, health = Health(), edit = old.edit?.takeIf { it.remove != null })
        refreshJob = viewModelScope.launch {
            val deadline = now() + TIMEOUT_MS
            val (current, catalog) = readLocal(deadline)
            if (current != null && current != connection.value) return@launch
            val health = if (current == null) {
                HealthCheck.connectionUnavailable(catalog)
            } else {
                val local = HealthCheck.evaluate(current, catalog, null)
                if (local.summary == Summary.CHECKING) {
                    mutable.value = state.value.copy(health = local)
                    checkHosts(current, catalog, deadline)
                } else local
            }
            currentCoroutineContext().ensureActive()
            if (current != null && current != connection.value) return@launch
            val completed = health.copy(checkedAtMillis = System.currentTimeMillis())
            mutable.value = state.value.copy(health = completed)
            if (health.summary == Summary.READY) {
                waitExpiry(60_001L)
                currentCoroutineContext().ensureActive()
                mutable.value = state.value.copy(health = completed.copy(
                    summary = Summary.HISTORY, stale = true, remedy = Remedy.RECHECK,
                ))
            }
        }
    }

    private suspend fun CoroutineScope.readLocal(deadline: Long): Pair<ConnectionState?, Catalog> {
        val service = viewModelScope.async(Dispatchers.IO) { runCatching { refreshConnection() }.getOrNull() }
        val unknown = Catalog(emptyList(), visible = false)
        // 目录任务属于本轮前台刷新。诊断超时后仍可更新列表，重查或暂停会取消发布。
        val directory = async {
            val catalog = withContext(Dispatchers.IO) { runCatching { read() }.getOrDefault(unknown) }
            mutable.value = state.value.copy(catalog = catalog, refreshing = false)
            catalog
        }
        try {
            val catalog = directory.before(deadline)
            if (catalog == null && state.value.catalog == null) {
                // 首次读取超时时仍可按确认配置移除条目，旧目录只用于浏览。
                mutable.value = state.value.copy(catalog = unknown)
            }
            return service.before(deadline) to (catalog ?: unknown)
        } finally {
            service.cancel()
        }
    }

    private suspend fun <T> Deferred<T>.before(deadline: Long): T? =
        if (isCompleted) await() else withTimeoutOrNull(deadline - now()) { await() }

    private suspend fun checkHosts(current: ConnectionState, catalog: Catalog, deadline: Long): Health {
        val targets = viewModelScope.async(Dispatchers.IO) { runCatching { inspectTargets(current) }.getOrNull() }
        try {
            // 两个观察者会在 250 ms 内忽略第二次通知。只延后最新一轮，替换时立即取消旧轮。
            delay(nextRequestAt - now())
            nextRequestAt = now() + 300L
            val reports = runCatching { diagnose(current.snapshot, deadline) }.getOrElse {
                val error = Reply(null, Failure.ERROR)
                RoundResult(error, error)
            }
            currentCoroutineContext().ensureActive()
            val inspected = targets.before(minOf(deadline, now() + 100)) ?: current
            return HealthCheck.evaluate(inspected, catalog, reports)
        } finally {
            targets.cancel()
        }
    }

    fun onAction(action: AppsAction) {
        val old = state.value
        if (old.saving) return
        when (action) {
            AppsAction.Recheck -> recheck()
            AppsAction.DismissNotice -> if (old.notice == Notice.ADDED || old.notice == Notice.REMOVED) {
                mutable.value = old.copy(notice = null)
            }
            AppsAction.Browse -> {
                mutable.value = old.copy(browsing = true)
                if (directoryDirty || (!old.refreshing && old.catalog?.visible != true)) recheck()
            }
            is AppsAction.Search -> mutable.value = old.copy(query = action.query)
            is AppsAction.Add -> if (old.writable && !old.refreshing && !old.full && action.row.identity != null &&
                action.row in old.available()
            ) {
                mutable.value = old.copy(edit = Edit(action.row))
            }
            is AppsAction.Remove -> if (old.writable && action.app.candidate in old.connection.snapshot.entries) {
                mutable.value = old.copy(edit = Edit(action.app.row, action.app.candidate))
            }
            AppsAction.Cancel -> mutable.value = if (old.edit != null) old.copy(edit = null)
                else old.copy(browsing = false, query = "")
            AppsAction.Confirm -> if (old.writable) commit(old, old.edit ?: return)
        }
    }

    private fun commit(old: AppsState, edit: Edit) {
        mutable.value = old.copy(saving = true, edit = null, notice = null, browsing = false, query = "")
        viewModelScope.launch {
            val snapshot = old.connection.snapshot
            val next = runCatching {
                if (edit.remove != null) snapshot.remove(edit.remove) else {
                    val identity = checkNotNull(edit.row.identity)
                    check(withContext(Dispatchers.IO) { verify(identity) })
                    // 核对签名期间目录可能失去可见性、应用可能重装或被原生接管。
                    check(!state.value.refreshing && edit.row in state.value.available())
                    snapshot.add(identity)
                }
            }.getOrNull()
            val result = when {
                next == null -> Notice.CHANGED
                state.value.connection.snapshot != snapshot || !state.value.connection.writable -> Notice.FAILED
                save(next).getOrNull() != next -> Notice.FAILED
                edit.remove != null -> Notice.REMOVED
                else -> Notice.ADDED
            }
            // 列表始终来自连接层确认过的快照，不把本地拟提交值回填到界面。
            mutable.value = state.value.copy(saving = false, notice = result)
            if (result == Notice.CHANGED) recheck()
        }
    }
}
