package im.ixz.mirecorderextender.compat.framework

import android.os.IBinder
import im.ixz.mirecorderextender.core.Snapshot
import im.ixz.mirecorderextender.hook.HookLog
import im.ixz.mirecorderextender.hook.Readiness
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** verified 仅含已复核安装身份的条目。请求和回包按未过滤的完整配置核验。 */
internal class MonitorProof(val verified: Snapshot, val binder: IBinder)

/** 每次重验先撤销旧凭据。阻塞操作仅在串行后台队列执行，音频回调不等待队列。 */
internal class MonitorConnection(
    private val current: () -> Snapshot,
    private val probe: (Snapshot, () -> Unit) -> MonitorProof?,
    private val schedule: (Long, () -> Unit) -> Unit,
    private val now: () -> Long,
    private val log: HookLog,
) : AutoCloseable {
    private class Generation(val snapshot: Snapshot, val reconnects: Int = 0) {
        @Volatile var link: Link? = null
        @Volatile var retryAfter = Long.MAX_VALUE
    }

    private val generation = AtomicReference<Generation?>(Generation(Snapshot.EMPTY))

    fun packageChanged(name: String?, uid: Int) {
        // 系统录音配置取 getPackagesForUid(uid) 的第一项。同 UID 的其他包也会改变归属。
        if (name == Readiness.AUTHORITY ||
            current().entries.any { it.identity.packageName == name || it.identity.uid == uid }) changed()
    }

    fun changed() {
        while (true) {
            val previous = generation.get() ?: return
            if (replace(previous)) return
        }
    }

    private fun replace(previous: Generation, reconnects: Int = 0): Boolean {
        val next = Generation(current(), reconnects)
        if (!generation.compareAndSet(previous, next)) return false
        schedule(0) {
            previous.link?.detach()
            if (active(next) && next.snapshot.entries.isNotEmpty() && next.snapshot.valid()) {
                when {
                    reconnects == 0 -> attempt(next, 0)
                    reconnects <= RETRIES.size -> schedule(RETRIES[reconnects - 1]) { attempt(next, 0) }
                    else -> {
                        next.retryAfter = now() + DEMAND_DELAY_MS
                        log.warn("音频组件凭据反复失效，暂停自动重连")
                    }
                }
            }
        }
        return true
    }

    fun ready(name: String): Snapshot {
        val state = generation.get() ?: return Snapshot.EMPTY
        val link = state.link
        if (!active(state)) return Snapshot.EMPTY
        if (link != null) return link.verified(name)
        if (state.retryAfter != Long.MAX_VALUE && now() >= state.retryAfter &&
            state.snapshot.entries.any { it.identity.packageName == name }) {
            replace(state)
        }
        return Snapshot.EMPTY
    }

    private fun active(state: Generation) = current() === state.snapshot && generation.get() === state

    private fun attempt(state: Generation, index: Int) {
        if (!active(state)) return
        val accepted = runCatching {
            val started = now()
            val link = Link(state)
            val proof = probe(state.snapshot, link::invalidate) ?: return@runCatching false
            val verified = proof.verified
            if (!active(state) || now() - started > MAX_REPLY_MS || verified.entries.isEmpty() ||
                verified.revision != state.snapshot.revision || !verified.valid() ||
                !state.snapshot.entries.containsAll(verified.entries)) return@runCatching false
            link.attach(proof, started)
        }.getOrDefault(false)
        if (!active(state)) return
        if (accepted) {
            log.info("系统框架已核验音频组件就绪凭据")
        } else {
            log.warn("音频组件就绪核验未通过，暂停新增扩展")
            if (index < RETRIES.size) schedule(RETRIES[index]) { attempt(state, index + 1) }
            else state.retryAfter = now() + DEMAND_DELAY_MS
        }
    }

    private inner class Link(private val state: Generation) : IBinder.DeathRecipient {
        @Volatile private var dead = false
        private lateinit var proof: MonitorProof
        private var refreshAfter = Long.MAX_VALUE
        private val requested = AtomicBoolean()

        fun verified(name: String): Snapshot {
            if (dead) return Snapshot.EMPTY
            // 撤销通知可能丢失。仅由候选事件请求一次后台复核，接收端始终独立检查本轮确认。
            if (now() >= refreshAfter && state.snapshot.entries.any { it.identity.packageName == name } &&
                requested.compareAndSet(false, true)) {
                schedule(0) { if (active(state)) replace(state) }
            }
            return if (dead || !active(state)) Snapshot.EMPTY else proof.verified
        }

        fun attach(reply: MonitorProof, started: Long): Boolean {
            proof = reply
            refreshAfter = started + DEMAND_DELAY_MS
            var published = false
            try {
                proof.binder.linkToDeath(this, 0)
                if (!proof.binder.isBinderAlive) return false
                synchronized(this) {
                    if (dead || !active(state) || now() - started > MAX_REPLY_MS) return false
                    state.link = this
                    published = true
                }
                return true
            } finally {
                if (!published) detach()
            }
        }

        fun detach() {
            runCatching { proof.binder.unlinkToDeath(this, 0) }
        }

        override fun binderDied() = invalidate()

        fun invalidate() {
            synchronized(this) {
                if (dead) return
                dead = true
                if (state.link !== this) return
            }
            // 旧进程迟到的回调无权撤销已替换的凭据。
            // 成功回包不能重置自动重连次数，防止对端反复退出时无限拉起。
            replace(state, state.reconnects + 1)
        }
    }

    override fun close() {
        val previous = generation.getAndSet(null) ?: return
        schedule(0) { previous.link?.detach() }
    }

    private companion object {
        val RETRIES = longArrayOf(500, 2_000, 8_000)
        const val MAX_REPLY_MS = 5_000L
        const val DEMAND_DELAY_MS = 10_000L
    }
}
