package im.ixz.mirecorderextender.compat.audiomonitor.voip_v1

import im.ixz.mirecorderextender.core.Decision
import im.ixz.mirecorderextender.core.SessionGate
import im.ixz.mirecorderextender.core.VoipEvent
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
    var accepting = true
        private set

    fun <T> forward(event: VoipEvent, decision: Decision, proceed: () -> T): T {
        if (!event.starting || !accepting) return proceed()
        val dispatch = gate.dispatch(decision == Decision.NATIVE)
        val result = try {
            proceed()
        } catch (failure: Throwable) {
            gate.serviceResult(dispatch, false, event.packageName, null)
            throw failure
        }
        if (pending.size >= 128) suspendMatching()
        else pending.addLast(Pending(event.packageName, event.source, dispatch))
        return result
    }

    private fun suspendMatching() {
        // 丢弃任一旧项后同包命令都可能错位。暂停新增，但仍须观察原生接管。
        pending.clear()
        accepting = false
    }

    private fun match(service: Any, pkg: String?, source: Int, state: Int): SessionGate.Dispatch? {
        if (previousService.get() === service) return null
        val bound = boundService.get()
        if (bound != null && bound !== service) return null
        if (bound == null) boundService = WeakReference(service)
        if (state == 6 || state == 7) return gate.dispatch(native = true)
        if (state != 3) return null
        // 服务不带会话号。无法证明是扩展自己的命令时，优先保护实际获准且活动包吻合的原生会话。
        if (!accepting) return gate.dispatch(native = true)
        val first = pending.removeFirstOrNull()
        if (first == null || first.pkg != pkg || first.source != source) {
            suspendMatching()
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
