package im.ixz.mirecorderextender.core

/** state 是接收端实际看到的状态。未知状态不创建上下文。 */
internal data class EventContext(
    val state: Int,
    val packageName: String,
    val clientUid: Int,
    val sessionId: Int,
    val source: Int,
    val native: Boolean,
    val enterprise: Boolean?,
    val karaoke: Boolean,
    val inBroadcast: Boolean,
    val ordinaryMiss: Boolean,
) {
    fun ordinaryVoice() = inBroadcast && !native && ordinaryMiss && !karaoke && enterprise == false &&
        source == 7 && clientUid in 10000..19999 && sessionId > 0
}

internal class EventPolicy {
    // 只接收后台已核实安装身份的只读快照。事件线程不重新解码或查包。
    fun allowExtension(context: EventContext, snapshot: Snapshot): Boolean {
        if (context.state != 3 || !context.ordinaryVoice() || snapshot.revision !in 1 until Long.MAX_VALUE) return false
        var found = false
        val entries = snapshot.entries
        for (index in entries.indices) {
            val identity = entries[index].identity
            if (identity.packageName != context.packageName) continue
            if (found || identity.uid != context.clientUid) return false
            found = true
        }
        return found
    }
}
