package im.ixz.mirecorderextender.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import im.ixz.mirecorderextender.config.ConnectionState
import im.ixz.mirecorderextender.core.AppIdentity
import im.ixz.mirecorderextender.core.Candidate
import im.ixz.mirecorderextender.core.Snapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface AppsAction {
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
) {
    val writable get() = connection.connected && connection.writable && !connection.needsRebind &&
        catalog?.primaryUser == true && !saving

    val full get() = connection.snapshot.entries.size >= 128

    fun available(): List<AppRow> {
        if (refreshing || catalog?.visible != true || !catalog.primaryUser) return emptyList()
        val selected = connection.snapshot.entries.mapTo(mutableSetOf()) { it.identity.packageName }
        return AppCatalog.filter(catalog.rows, query).filterNot { it.packageName in selected }
    }
}

class AppsViewModel(
    connection: StateFlow<ConnectionState>,
    private val read: () -> Catalog,
    private val verify: (AppIdentity) -> Boolean,
    private val save: suspend (Snapshot) -> Result<Snapshot>,
) : ViewModel() {
    private val mutable = MutableStateFlow(AppsState(connection = connection.value))
    val state: StateFlow<AppsState> = mutable.asStateFlow()
    private var refreshJob: Job? = null

    init {
        viewModelScope.launch {
            connection.collect { current ->
                val old = state.value
                val invalidate = !current.writable || current.snapshot != old.connection.snapshot
                mutable.value = old.copy(connection = current, edit = old.edit.takeUnless { invalidate })
            }
        }
    }

    fun refresh() {
        refreshJob?.cancel()
        // 刷新开始即撤销过期的添加确认。移除只依赖已保存的候选和本轮标识。
        val old = state.value
        mutable.value = old.copy(refreshing = true, edit = old.edit?.takeIf { it.remove != null })
        refreshJob = viewModelScope.launch {
            val catalog = withContext(Dispatchers.IO) { read() }
            mutable.value = state.value.copy(catalog = catalog, refreshing = false)
        }
    }

    fun onAction(action: AppsAction) {
        val old = state.value
        if (old.saving) return
        when (action) {
            AppsAction.Browse -> {
                mutable.value = old.copy(browsing = true)
                refresh()
            }
            is AppsAction.Search -> mutable.value = old.copy(query = action.query)
            is AppsAction.Add -> if (old.writable && !old.full && action.row.identity != null &&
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
                    check(edit.row in state.value.available())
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
            if (result == Notice.CHANGED) refresh()
        }
    }
}
