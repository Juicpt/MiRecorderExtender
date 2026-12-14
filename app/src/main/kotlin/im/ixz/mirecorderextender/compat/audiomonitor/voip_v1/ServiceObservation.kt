package im.ixz.mirecorderextender.compat.audiomonitor.voip_v1

import im.ixz.mirecorderextender.core.Decision
import im.ixz.mirecorderextender.core.SessionGate
import im.ixz.mirecorderextender.core.VoipEvent
import im.ixz.mirecorderextender.status.HostEvidence
import im.ixz.mirecorderextender.status.HostState
import java.lang.ref.WeakReference

/** 接收器和服务均由音频组件主线程串行调用。宿主只向服务转交包、状态和音源。 */
internal class ServiceObservation(private val gate: SessionGate, private val activePackage: () -> String?) {
    private class Pending(val pkg: String, val source: Int, val dispatch: SessionGate.Dispatch)

    private class Frame(val service: Any, val pkg: String?, val source: Int, val state: Int) {
        var accepted: Boolean? = null
        var ambiguous = false
    }

    private val current = ThreadLocal<Frame>()
    private val pending = ArrayDeque<Pending>()
    private var previousService = WeakReference<Any>(null)
    private var boundService = WeakReference<Any>(null)
    @Volatile var accepting = true
        private set

    private var checking = false

    // 队列失配在服务重建后恢复，原生配对溢出则持续到进程重建。
    fun status(evidence: HostEvidence) =
        if (accepting && !gate.uncertain) evidence else HostEvidence(evidence.tag, HostState.NOT_READY)

    private fun idle() = accepting && pending.isEmpty() && current.get() == null && activePackage() == ""

    fun decide(
        event: VoipEvent,
        eligible: Boolean,
        checkEnded: (Set<Int>, (Boolean) -> Unit) -> Unit,
    ): Decision {
        val decision = gate.decide(event, eligible)
        if (!eligible || decision != Decision.IGNORE || checking || !idle()) return decision
        val conflict = gate.conflict(event) ?: return decision
        checking = true
        checkEnded(conflict.sessions) { ended ->
            checking = false
            if (ended && idle()) gate.ended(conflict)
        }
        return decision
    }

    fun <T> forward(event: VoipEvent, decision: Decision, proceed: () -> T): T {
        if (!event.starting || !accepting) return proceed()
        val dispatch = gate.dispatch(decision == Decision.NATIVE)
        val result = try {
            proceed()
        } catch (failure: Throwable) {
            gate.serviceResult(dispatch, false, event.packageName, null)
            throw failure
        }
        // 溢出只影响队尾之后的记录。暂停新增，已记录的命令仍可按序配对。
        if (pending.size >= 128) accepting = false
        else pending.addLast(Pending(event.packageName, event.source, dispatch))
        return result
    }

    private fun match(service: Any, pkg: String?, source: Int, state: Int): SessionGate.Dispatch? {
        if (previousService.get() === service) return null
        val bound = boundService.get()
        if (bound != null && bound !== service) return null
        if (bound == null) boundService = WeakReference(service)
        if (state == 6 || state == 7) return gate.dispatch(native = true)
        if (state != 3) return null
        val first = pending.removeFirstOrNull()
        if (first == null || first.pkg != pkg || first.source != source) {
            // 服务不带会话号。队首失配或记录耗尽后，优先保护实际获准且活动包吻合的原生会话。
            pending.clear()
            accepting = false
            return gate.dispatch(native = true)
        }
        return first.dispatch
    }

    fun <T> command(service: Any, pkg: String?, source: Int, state: Int, proceed: () -> T): T {
        // 在进入宿主前消费这一条，拒绝、缺少结果和抛错均不能把后续命令向前错配。
        val dispatch = match(service, pkg, source, state)
        val parent = current.get()
        val frame = Frame(service, pkg, source, state)
        current.set(frame)
        val result = try {
            proceed()
        } finally {
            if (parent == null) current.remove() else current.set(parent)
        }
        val accepted = frame.accepted
        if (dispatch != null && accepted != null && !frame.ambiguous) {
            val active = if (accepted && dispatch.native) activePackage() else null
            gate.serviceResult(dispatch, accepted, pkg, active)
        }
        return result
    }

    fun allowed(service: Any?, pkg: String?, source: Int, state: Int, accepted: Boolean) {
        val frame = current.get() ?: return
        if (service === frame.service && pkg == frame.pkg && source == frame.source && state == frame.state) {
            if (frame.accepted != null) frame.ambiguous = true
            frame.accepted = accepted
        }
    }

    fun destroyed(service: Any?) {
        val bound = boundService.get()
        if (service == null || service === previousService.get() || (bound != null && service !== bound)) return
        previousService = WeakReference(service)
        boundService.clear()
        pending.clear()
        accepting = true
        gate.displaceExtension()
    }
}
