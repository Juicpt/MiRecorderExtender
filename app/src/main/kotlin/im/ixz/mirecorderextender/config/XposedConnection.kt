package im.ixz.mirecorderextender.config

import android.app.Application
import android.os.Process
import android.os.UserHandle
import im.ixz.mirecorderextender.core.Snapshot
import io.github.libxposed.service.HookedTarget
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.util.Collections
import java.util.WeakHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ConnectionState(
    val connected: Boolean = false,
    val apiVersion: Int = 0,
    val system: Boolean = false,
    val remote: Boolean = false,
    val systemScope: Boolean = false,
    val audioScope: Boolean = false,
    val writable: Boolean = false,
    val needsRebind: Boolean = false,
    val snapshot: Snapshot = Snapshot.EMPTY,
    val generation: Long = 0,
    val frameworkOutdated: Boolean = false,
    val audioOutdated: Boolean = false,
)

internal interface SelectionBinding {
    val id: Any
    fun status(): ConnectionState
    fun read(): String?
    fun commit(encoded: String): Boolean
}

private class ServiceBinding(private val service: XposedService) : SelectionBinding {
    override val id get() = service
    private val preferences by lazy { service.getRemotePreferences(GROUP) }

    override fun status(): ConnectionState {
        val properties = service.frameworkProperties
        val scope = service.scope
        return ConnectionState(
            connected = true,
            apiVersion = service.apiVersion,
            system = properties and XposedService.PROP_CAP_SYSTEM != 0L,
            remote = properties and XposedService.PROP_CAP_REMOTE != 0L,
            systemScope = "system" in scope,
            audioScope = "com.miui.audiomonitor" in scope,
        )
    }

    override fun read() = preferences.getString(KEY, null)

    override fun commit(encoded: String) = preferences.edit().putString(KEY, encoded).commit()
}

/** 仅由 XposedConnection 的串行后台调度器访问，绑定、刷新和提交共用同一队列。 */
internal class ConnectionController {
    private val mutableState = MutableStateFlow(ConnectionState())
    val state = mutableState.asStateFlow()
    var binding: SelectionBinding? = null
        private set
    private var generation = 0L
    private var writer: SelectionStore? = null
    private val rejected = Collections.newSetFromMap(WeakHashMap<Any, Boolean>())

    fun bind(next: SelectionBinding) {
        binding = next
        // 在任何可能阻塞的服务调用前撤销旧检查，保留已确认配置。
        mutableState.value = ConnectionState(snapshot = state.value.snapshot, generation = ++generation)
        refresh()
    }

    fun died(id: Any) {
        if (binding?.id !== id) return
        binding = null
        writer = null
        mutableState.value = ConnectionState(snapshot = state.value.snapshot, generation = ++generation)
    }

    fun refresh() {
        val active = binding ?: return
        writer = null
        val confirmed = state.value.snapshot
        val status = runCatching { active.status() }.getOrDefault(ConnectionState())
            .copy(snapshot = confirmed, needsRebind = active.id in rejected, generation = generation)
        if (!status.connected || !status.remote || status.apiVersion < 102 || status.needsRebind) {
            mutableState.value = status
            return
        }
        mutableState.value = runCatching {
            val remote = active.read()?.let(::decodeSnapshot) ?: Snapshot.EMPTY
            check(remote == confirmed || remote.revision > confirmed.revision)
            val store = SelectionStore(active::commit)
            if (remote != Snapshot.EMPTY) check(store.accept(remote))
            writer = store
            status.copy(snapshot = store.current(), writable = true)
        }.getOrDefault(status)
    }

    fun save(next: Snapshot): Result<Snapshot> {
        val store = writer ?: return Result.failure(IllegalStateException("远程配置不可写"))
        val result = store.save(next)
        if (store.needsRebind) {
            rejected.add(checkNotNull(binding).id)
            writer = null
        }
        mutableState.value = state.value.copy(
            snapshot = store.current(),
            needsRebind = store.needsRebind,
            writable = !store.needsRebind,
        )
        return result
    }
}

object XposedConnection {
    private val dispatcher = Dispatchers.IO.limitedParallelism(1)
    private val worker = CoroutineScope(dispatcher)
    private val controller = ConnectionController()
    val state: StateFlow<ConnectionState> = controller.state

    internal fun register() {
        XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
            override fun onServiceBind(service: XposedService) {
                worker.launch { controller.bind(ServiceBinding(service)) }
            }

            override fun onServiceDied(service: XposedService) {
                worker.launch { controller.died(service) }
            }
        })
    }

    suspend fun refreshAndRead(): ConnectionState = withContext(dispatcher) {
        controller.refresh()
        controller.state.value
    }

    // 仅供前台检查补充旧代码证据，查询不占用配置队列，也不改变连接状态。
    internal suspend fun inspectTargets(current: ConnectionState): ConnectionState {
        val service = withContext(dispatcher) {
            if (controller.state.value == current) controller.binding?.id as? XposedService else null
        } ?: return current
        return withContext(Dispatchers.IO) {
            val targets = service.runningTargets
            fun outdated(name: String) = targets.any {
                it.uid == Process.SYSTEM_UID && it.processName == name && it.state == HookedTarget.State.STALE
            }
            current.copy(
                frameworkOutdated = outdated("system_server"),
                audioOutdated = outdated("com.miui.audiomonitor"),
            )
        }
    }

    suspend fun save(next: Snapshot): Result<Snapshot> = withContext(dispatcher) {
        controller.save(next)
    }
}

class SelectionApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        if (Process.myUserHandle() == UserHandle.getUserHandleForUid(0)) XposedConnection.register()
    }
}
