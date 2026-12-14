package im.ixz.mirecorderextender.hook

class HookGroup {
    private var attempted = false
    @Volatile var enabled = false
        private set

    @Synchronized
    fun install(bindings: List<() -> () -> Unit>): Boolean {
        if (attempted || bindings.isEmpty()) return false
        // 即使底层 unhook 失败，本实例也不会在重试时激活残留的半组回调。
        attempted = true
        val handles = mutableListOf<() -> Unit>()
        return try {
            bindings.forEach { handles += it() }
            enabled = true
            true
        } catch (_: Throwable) {
            handles.asReversed().forEach { runCatching { it() } }
            false
        }
    }
}

internal class HookLog(private val now: () -> Long, private val write: (Int, String) -> Unit) {
    private val last = mutableMapOf<String, Long>()

    fun info(reason: String) = emit(android.util.Log.INFO, reason)
    fun warn(reason: String) = emit(android.util.Log.WARN, reason)

    @Synchronized
    private fun emit(priority: Int, reason: String) {
        val time = now()
        if (time - (last[reason] ?: -60_000L) < 60_000L) return
        last[reason] = time
        runCatching { write(priority, reason) }
    }
}
