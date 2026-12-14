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

// 下游只有一个录音服务。原生会话优先，扩展只在空闲时占用一个会话。
class SessionGate {
    private var extension: VoipEvent? = null
    private val nativeSessions = mutableSetOf<VoipEvent>()
    private val endedNative = mutableSetOf<VoipEvent>()
    private val retired = linkedSetOf<VoipEvent>()
    @Volatile internal var uncertain = false
        private set
    private var generation = 0L

    @Synchronized
    fun decide(event: VoipEvent, eligible: Boolean): Decision {
        val key = if (event.starting && !event.native) event else event.copy(starting = true, native = false)
        if (!event.starting && nativeSessions.remove(key)) {
            generation++
            return Decision.NATIVE
        }
        if (event.native) {
            if (event.starting) {
                generation++ // 同号原生开始也会使正在途中的核验失效。
                retired -= key
                if (nativeSessions.size >= LIMIT && key !in nativeSessions) {
                    uncertain = true
                    // 满载后仅为已有历史配对保留复用标记，最多额外 LIMIT 条，防止误拦正常停止。
                    if (key !in endedNative) return Decision.NATIVE
                }
                nativeSessions += key
            } else if (extension != null && key in endedNative) {
                // 服务收到状态 1 就停止。复用期间先匹配上方的活动原生配对，结束后仍需隔离旧停止。
                return Decision.IGNORE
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
            nativeSessions.isEmpty() && key !in retired && key !in endedNative) {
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
        // 不与可淘汰的扩展去重记录混用。无法完整保留时停止新增，不猜测旧停止何时失效。
        if (endedNative.size + nativeSessions.count { it !in endedNative } > LIMIT) uncertain = true
        else endedNative.addAll(nativeSessions)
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
