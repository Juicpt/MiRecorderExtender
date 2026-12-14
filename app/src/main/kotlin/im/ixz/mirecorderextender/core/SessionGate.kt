package im.ixz.mirecorderextender.core

data class VoipEvent(
    val userId: Int,
    val packageName: String,
    val sessionId: Int,
    val source: Int,
    val starting: Boolean,
    val native: Boolean = false,
)

enum class Decision { NATIVE, ACCEPT, IGNORE }

// 下游只有一个录音服务。系统原生事件始终放行，扩展只在空闲时占用一个会话。
class SessionGate {
    private var extension: VoipEvent? = null
    private val nativeSessions = mutableSetOf<VoipEvent>()
    private val retired = linkedSetOf<VoipEvent>()
    private var uncertain = false
    private var generation = 0L

    @Synchronized
    fun decide(event: VoipEvent, eligible: Boolean): Decision {
        val key = if (event.starting) event else event.copy(starting = true)
        if (!event.starting && nativeSessions.remove(key.copy(native = true))) {
            generation++
            return Decision.NATIVE
        }
        if (event.native) {
            if (event.starting) {
                generation++ // 同号原生开始也会使正在途中的核验失效。
                retired -= key.copy(native = false)
                if (nativeSessions.size < LIMIT) nativeSessions += key else uncertain = true
            }
            return Decision.NATIVE
        }
        if (event.userId != 0 || event.source != 7 || event.sessionId <= 0 ||
            event.packageName.isBlank() || event.packageName.length > 255) return Decision.IGNORE
        if (event.starting && key == extension) return Decision.IGNORE
        if (!event.starting && key == extension) {
            displaceExtension()
            return Decision.ACCEPT
        }
        if (event.starting && eligible && extension == null && !uncertain &&
            nativeSessions.isEmpty() && key !in retired) {
            generation++
            extension = key.copy()
            return Decision.ACCEPT
        }
        retire(key)
        return Decision.IGNORE
    }

    // 配置可能已移除或厂商已接管。只对原始扩展会话沿用接收时的分类。
    @Synchronized
    fun wasExtension(event: VoipEvent): Boolean {
        val key = event.copy(starting = true, native = false)
        return extension == key || key in retired
    }

    internal class Dispatch(val owner: VoipEvent?, val native: Boolean)

    @Synchronized
    internal fun dispatch(native: Boolean) = Dispatch(extension, native)

    // 只处理本条命令派发时的会话，不用其他已到达的原生广播推断命令归属。
    @Synchronized
    internal fun serviceResult(dispatch: Dispatch, accepted: Boolean, requested: String?, active: String?) {
        if (dispatch.owner == null || dispatch.owner !== extension) return
        if (dispatch.native) {
            if (accepted && !active.isNullOrEmpty() && requested == active) displaceExtension()
        } else if (!accepted && dispatch.owner.packageName == requested) {
            displaceExtension()
        }
    }

    @Synchronized
    fun displaceExtension() {
        generation++
        extension?.let(::retire)
        extension = null
    }

    internal class Conflict(val generation: Long, val sessions: Set<Int>)

    @Synchronized
    internal fun conflict(event: VoipEvent): Conflict? {
        if (uncertain || event == extension) return null
        val sessions = nativeSessions.mapTo(mutableSetOf()) { it.sessionId }
        extension?.let { sessions += it.sessionId }
        if (sessions.isEmpty() || sessions.any { it <= 0 }) return null
        return Conflict(generation, sessions)
    }

    @Synchronized
    internal fun ended(conflict: Conflict) {
        if (generation != conflict.generation) return
        nativeSessions.clear()
        displaceExtension()
    }

    private fun retire(key: VoipEvent) {
        retired.add(key)
        if (retired.size > LIMIT) retired.remove(retired.first())
    }

    private companion object {
        const val LIMIT = 128
    }
}
