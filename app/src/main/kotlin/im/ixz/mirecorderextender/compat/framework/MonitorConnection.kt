package im.ixz.mirecorderextender.compat.framework

import android.os.IBinder
import im.ixz.mirecorderextender.core.Snapshot
import im.ixz.mirecorderextender.hook.HookLog
import im.ixz.mirecorderextender.hook.Readiness
import im.ixz.mirecorderextender.status.HostEvidence
import im.ixz.mirecorderextender.status.HostState
import im.ixz.mirecorderextender.status.maskOf
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** verified 仅含已复核安装身份的条目。请求和回包按未过滤的完整配置核验。 */
internal class MonitorProof(val verified: Snapshot, val binder: IBinder)

/** 配置或身份变化立即换代。健康重验在同一代内交接凭据，音频回调不等待串行后台队列。 */
internal class MonitorConnection(
    private val current: () -> Snapshot,
    private val probe: (Snapshot, () -> Unit, (Snapshot) -> Unit) -> MonitorProof?,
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

    private fun replace(previous: Generation, reconnects: Int = 0, retry: Boolean = false): Boolean {
        val next = Generation(current(), reconnects)
        if (!generation.compareAndSet(previous, next)) return false
        schedule(0) {
            previous.link?.detach()
            if (active(next) && next.snapshot.entries.isNotEmpty() && next.snapshot.valid()) {
                when {
                    retry -> schedule(RETRIES.first()) { attempt(next, 1) }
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

    /** 后台诊断不经过事件入口。采样期间若凭据交接、收窄或失效，丢弃这一份结果。 */
    fun peek(): HostEvidence? = runCatching {
        val state = generation.get() ?: return null
        if (!active(state)) return null
        val link = state.link
        val verified = link?.sample()
        val tag = Readiness.tag(state.snapshot) ?: return null
        val evidence = if (verified == null || verified.entries.isEmpty()) {
            HostEvidence(tag, HostState.NOT_READY)
        } else {
            HostEvidence(tag, HostState.READY, maskOf(state.snapshot, verified.entries))
        }
        evidence.takeIf { active(state) && state.link === link && link?.sample() === verified }
    }.getOrNull()

    private fun attempt(state: Generation, index: Int, refreshing: Link? = null) {
        if (!active(state) || state.link !== refreshing) return
        val accepted = runCatching {
            val started = now()
            val link = Link(state, refreshing)
            val proof = probe(state.snapshot, link::invalidate) { verified ->
                refreshing?.restrict(verified)
            } ?: return@runCatching false
            val verified = proof.verified
            if (!active(state) || now() - started > MAX_REPLY_MS || verified.entries.isEmpty() ||
                verified.revision != state.snapshot.revision || !verified.valid() ||
                !state.snapshot.entries.containsAll(verified.entries)) return@runCatching false
            link.attach(proof, started)
        }.getOrDefault(false)
        if (accepted) refreshing?.detach()
        else if (refreshing != null) {
            // 已用掉首次尝试。即使重试很快成功，原请求也不得跨过本次失效。
            refreshing.failed()
            return
        }
        if (!active(state)) return
        if (accepted) {
            log.info("系统框架已核验音频组件就绪凭据")
        } else {
            log.warn("音频组件就绪核验未通过，暂停新增扩展")
            if (index < RETRIES.size) schedule(RETRIES[index]) { attempt(state, index + 1) }
            else state.retryAfter = now() + DEMAND_DELAY_MS
        }
    }

    private inner class Link(private val state: Generation, private var previous: Link?) : IBinder.DeathRecipient {
        @Volatile private var dead = false
        private var published = false
        private lateinit var binder: IBinder
        @Volatile private var available = Snapshot.EMPTY
        private var refreshAfter = Long.MAX_VALUE
        private val requested = AtomicBoolean()

        fun sample(): Snapshot? =
            if (binder.isBinderAlive && active(state) && state.link === this && !dead) available else null

        fun verified(name: String): Snapshot {
            if (dead) return Snapshot.EMPTY
            // 撤销通知可能丢失。仅由候选事件请求一次后台复核，接收端始终独立检查本轮确认。
            if (now() >= refreshAfter && state.snapshot.entries.any { it.identity.packageName == name } &&
                requested.compareAndSet(false, true)) {
                schedule(0) { if (!dead) attempt(state, 0, this) }
            }
            // 后台可能已完成交接。只接受同代当前凭据，使用本轮重新核实的安装子集。
            if (!active(state)) return Snapshot.EMPTY
            val live = state.link ?: return Snapshot.EMPTY
            return if (live.dead) Snapshot.EMPTY else live.available
        }

        // 串行后台完成身份核验后立即收窄旧凭据。新符合的条目必须等 Provider 和 Binder 均通过。
        fun restrict(verified: Snapshot) {
            val old = available
            available = old.copy(entries = old.entries.filter { it in verified.entries })
        }

        fun attach(reply: MonitorProof, started: Long): Boolean {
            binder = reply.binder
            available = reply.verified
            refreshAfter = started + DEMAND_DELAY_MS
            try {
                binder.linkToDeath(this, 0)
                if (!binder.isBinderAlive) return false
                synchronized(state) {
                    if (!active(state) || now() - started > MAX_REPLY_MS || dead ||
                        state.link !== previous || previous?.dead == true) return false
                    state.link = this
                    previous = null
                    published = true
                }
                return true
            } finally {
                if (!published) {
                    previous?.dead = true
                    detach()
                }
            }
        }

        fun detach() {
            runCatching { binder.unlinkToDeath(this, 0) }
        }

        override fun binderDied() = invalidate()

        fun failed() {
            dead = true
            if (replace(state, state.reconnects, retry = true)) {
                log.warn("音频组件就绪核验未通过，暂停新增扩展")
            }
        }

        fun invalidate() {
            synchronized(state) {
                // 交接后可能还有读取方持有旧引用，迟到通知不能让这次读取误判为失联。
                if (dead || (published && state.link !== this)) return
                dead = true
                if (!published) {
                    // 回包前接收端可能已改用新通知地址，撤销也要立即阻断旧凭据。
                    previous?.dead = true
                    return
                }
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
