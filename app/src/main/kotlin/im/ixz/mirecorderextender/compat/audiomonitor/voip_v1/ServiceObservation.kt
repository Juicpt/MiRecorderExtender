package im.ixz.mirecorderextender.compat.audiomonitor.voip_v1

/** 观察同一次原生命令的授权结果。服务返回码无法区分已接管和拒绝。 */
internal class ServiceObservation(private val claimed: (String?, Boolean) -> Unit) {
    private class Frame(val service: Any, val pkg: String?, val source: Int, val state: Int) {
        var accepted: Boolean? = null
    }

    private val current = ThreadLocal<Frame>()

    fun <T> command(service: Any, pkg: String?, source: Int, state: Int, proceed: () -> T): T {
        val parent = current.get()
        val frame = Frame(service, pkg, source, state)
        current.set(frame)
        val result = try {
            proceed()
        } finally {
            if (parent == null) current.remove() else current.set(parent)
        }
        if (frame.accepted == true && (state == 3 || state == 6 || state == 7)) {
            claimed(pkg, state != 3)
        }
        return result
    }

    fun allowed(service: Any?, pkg: String?, source: Int, state: Int, accepted: Boolean) {
        val frame = current.get() ?: return
        if (service === frame.service && pkg == frame.pkg && source == frame.source && state == frame.state) {
            frame.accepted = frame.accepted == null && accepted
        }
    }
}
