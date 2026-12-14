package im.ixz.mirecorderextender.compat.framework.hyperos4

import im.ixz.mirecorderextender.core.Decision
import im.ixz.mirecorderextender.core.EventContext
import im.ixz.mirecorderextender.core.EventPolicy
import im.ixz.mirecorderextender.core.SessionGate
import im.ixz.mirecorderextender.core.Snapshot
import im.ixz.mirecorderextender.core.VoipEvent
import im.ixz.mirecorderextender.status.HostEvidence
import im.ixz.mirecorderextender.status.HostState

internal data class FrameworkProfile(
    val device: String,
    val incremental: String,
    val sdk: Int,
    val action: String,
    val permission: String,
) {
    fun supported() = knownBuild(device, incremental, sdk) &&
        action == "miui.media.AUDIO_VOIP_RECORD_STATE_CHANGED_ACTION" &&
        permission == "com.miui.permission.AUDIO_VOIP_RECORD_STATE_CHANGED_ACTION"

    companion object {
        fun knownBuild(device: String, incremental: String, sdk: Int) =
            device == "shennong" && incremental == "OS4.0.2.0.XNBCNXM" && sdk == 37
    }
}

internal fun mappedState(state: Int): Int? = when (state) {
    0, 2 -> 3
    1, 3 -> 1
    else -> null
}

internal interface CallingIdentity {
    fun clear(): Long
    fun restore(saved: Long)
}

internal class AudioEvents(
    private val ready: (String) -> Snapshot,
    private val hit: () -> Unit,
    private val failed: () -> Unit,
    private val identity: CallingIdentity,
    private val checkEnded: (Set<Int>, (Boolean) -> Unit) -> Unit,
) {
    private class Call(val event: EventContext) {
        var queries = 0
        var reserved = false
        var granted = false
        var savedIdentity = 0L
        var captured = false
        @Volatile var dispatching = false
        var failedStart = false
        var delivered = false
        var checking = false
    }

    private val local = ThreadLocal<Call?>()
    private val policy = EventPolicy()
    private val gate = SessionGate()
    @Volatile private var owner: Call? = null
    private var stopping = false
    @Volatile private var errors = 0
    @Volatile private var incomplete = false

    private val accepting get() = !incomplete && errors < 3

    fun status(evidence: HostEvidence) =
        if (accepting) evidence else HostEvidence(evidence.tag, HostState.NOT_READY)

    fun owns(name: String) = owner?.event?.packageName == name

    // 即使嵌套事件无法读取 UID，也必须遮住外层资格。宿主异常直接沿原路径传播。
    inline fun <T> broadcast(inspect: () -> EventContext?, original: () -> T): T {
        val outer = suspendCall()
        var completed = false
        try {
            runCatching { enter(inspect()) }.onFailure { failure() }
            return original().also { completed = true }
        } finally {
            try {
                exit(completed)
            } finally {
                restore(outer)
            }
        }
    }

    inline fun support(name: String?, original: () -> Any?): Any? {
        val call = suspendCall() ?: return original()
        val result = try { original() } finally { restore(call) }
        if (name == null) return result
        return runCatching { decide(name, result) }.onFailure { failure() }.getOrDefault(result)
    }

    private fun suspendCall() = local.get()?.also { local.set(null) }
    private fun restore(call: Call?) = local.set(call)
    private fun enter(event: EventContext?) {
        if (event != null && event.ordinaryVoice()) local.set(Call(event))
    }

    private fun decide(name: String, result: Any?): Any? {
        val call = local.get() ?: return result
        if (name != call.event.packageName || call.queries >= 2) return result
        // 第一次查询决定是否进入发送分支。第二次已清除 Binder 调用身份，
        // 沿用本次资格，避免配置恰好变化导致宿主跳过发送分支的 finally。
        if (++call.queries == 1 && result == false && reserve(call)) {
            call.reserved = true
            // 只保存原值。两次本地 Binder 调用必须紧邻，期间不做任何业务或 IPC。
            val saved = identity.clear()
            try {
                restoreCaller(saved)
            } finally {
                call.savedIdentity = saved
                call.captured = true
            }
            call.granted = true
        }
        if (!call.granted) return result
        if (call.queries == 2 && result is Boolean) call.dispatching = true
        return if (result == false) true else result
    }

    private fun restoreCaller(saved: Long) {
        try {
            identity.restore(saved)
        } catch (error: Throwable) {
            // 恢复失败只允许立即用相同原值再恢复一次，随后放弃本次补充。
            identity.restore(saved)
            throw error
        }
    }

    private fun exit(completed: Boolean) {
        val call = local.get() ?: return
        if (!call.reserved) return
        // 原生第二次查询内联、抛错时，可能没有进入任何恢复调用身份的分支。
        // 恢复原值后再做会话收尾或异步诊断。
        if (call.captured) {
            val restored = runCatching { restoreCaller(call.savedIdentity) }
            call.savedIdentity = 0L // 会话可以保留，身份令牌仅在本次调用中有效。
            call.captured = false
            if (restored.isFailure) failure()
        }
        runCatching { finish(call, completed) }.onFailure { failure() }
    }

    @Synchronized
    private fun reserve(call: Call): Boolean {
        val event = call.event
        val key = VoipEvent(0, event.packageName, event.sessionId, event.source, event.state == 3)
        if (key.starting) {
            val eligible = accepting && policy.allowExtension(event, ready(event.packageName))
            if (gate.decide(key, eligible) != Decision.ACCEPT) {
                if (eligible) checkConflict(event)
                return false
            }
            owner = call
            return true
        }
        if (event.state != 1) return false
        val active = owner
        if (active == null || active.event.packageName != event.packageName ||
            active.event.sessionId != event.sessionId) {
            gate.decide(key, false) // 先到的结束不能被后续同会话开始重放。
            return false
        }
        if (stopping || !active.dispatching || active.event.clientUid != event.clientUid) return false
        stopping = true
        return true
    }

    // 此时仍在原生录音状态锁内，只入队。冲突请求仍拒绝，不因稍后查到空闲而重放。
    private fun checkConflict(event: EventContext) {
        val active = owner ?: return
        if (stopping || !active.delivered || active.checking || active.event.sessionId == event.sessionId) return
        active.checking = true
        checkEnded(setOf(active.event.sessionId)) { ended ->
            synchronized(this) {
                active.checking = false
                if (ended && owner === active && !stopping) {
                    gate.displaceExtension()
                    owner = null
                }
            }
        }
    }

    @Synchronized
    private fun finish(call: Call, completed: Boolean) {
        val delivered = completed && call.dispatching
        if (call.event.state == 3) {
            call.delivered = delivered
            // 第二次查询后宿主就可能同步派发停止。外层迟到返回不得触及后来的 owner。
            if (!delivered && owner === call) call.failedStart = true
        } else {
            stopping = false
            if (delivered) {
                val event = call.event
                gate.decide(VoipEvent(0, event.packageName, event.sessionId, event.source, false), false)
                owner = null
            }
        }
        if (!stopping && owner?.failedStart == true) {
            gate.displaceExtension()
            owner = null
        }
        if (completed && !delivered) {
            // 可能发生了部分内联，不能再假设两次资格查询都能被观察到。
            incomplete = true
            failure()
        }
        if (delivered && call.event.state == 3) hit()
    }

    @Synchronized
    private fun failure() {
        if (++errors <= 3) runCatching { failed() }
    }
}
