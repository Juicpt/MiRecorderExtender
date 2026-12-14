package im.ixz.mirecorderextender.status

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import im.ixz.mirecorderextender.core.Snapshot
import im.ixz.mirecorderextender.hook.Readiness
import im.ixz.mirecorderextender.hook.ReadinessTag
import java.security.SecureRandom
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal const val TIMEOUT_MS = 3_000L

internal enum class Failure { ABSENT, ERROR, BUILD_MISMATCH, CONFIG_MISMATCH }

internal data class Reply(val evidence: HostEvidence?, val failure: Failure?) {
    init {
        require((evidence == null) != (failure == null))
    }
}

internal data class RoundResult(val framework: Reply, val audio: Reply) {
    val complete get() = framework.evidence != null && audio.evidence != null
}

/** 只在 StatusClient 的短临界区操作。不跨越 Binder 调用或配置摘要计算。 */
internal class StatusRound(
    val id: String,
    private val expected: ReadinessTag,
    private val count: Int,
    private val started: Long,
    private val deadline: Long = started + TIMEOUT_MS,
    private val now: () -> Long,
) {
    private val replies = mutableMapOf<HostRole, Reply>()
    var closed = false
        private set

    fun accept(caller: HostRole, report: StatusReport): Boolean {
        if (closed || report.id != id || report.role != caller || now() !in started until deadline) return false
        val evidence = report.evidence
        val tag = evidence.tag
        val failure = when {
            caller in replies -> Failure.ERROR
            tag.type != expected.type || tag.protocol != expected.protocol -> Failure.ERROR
            tag.build != expected.build -> Failure.BUILD_MISMATCH
            tag != expected -> Failure.CONFIG_MISMATCH
            !evidence.mask.validFor(count) -> Failure.ERROR
            caller == HostRole.FRAMEWORK && (evidence.state == HostState.LIST_UNKNOWN ||
                evidence.state == HostState.READY && evidence.mask == Mask.EMPTY) -> Failure.ERROR
            else -> null
        }
        replies[caller] = Reply(evidence.takeIf { failure == null }, failure)
        if (replies.size == 2) close()
        return failure == null
    }

    fun close() {
        closed = true
    }

    fun result(missing: Failure = Failure.ABSENT) = RoundResult(
        replies[HostRole.FRAMEWORK] ?: Reply(null, missing),
        replies[HostRole.AUDIO] ?: Reply(null, missing),
    )
}

internal object StatusClient {
    private class Pending(val owner: Job?, deadlineMillis: Long) {
        val started = SystemClock.elapsedRealtime()
        val deadline = minOf(deadlineMillis, started + TIMEOUT_MS)
        val finished = CompletableDeferred<Unit>()
        var round: StatusRound? = null
        var missing = Failure.ABSENT

        // cancel() 返回时，等待协程可能还没有被调度到 finally。
        fun open() = owner?.isActive != false && !finished.isCompleted &&
            SystemClock.elapsedRealtime() < deadline
    }

    private val worker = CoroutineScope(Dispatchers.IO.limitedParallelism(2))
    private val random by lazy { SecureRandom() }
    private var active: Pending? = null

    suspend fun check(context: Context, snapshot: Snapshot, deadlineMillis: Long = Long.MAX_VALUE): RoundResult {
        val application = context.applicationContext
        return check(snapshot, deadlineMillis) { id ->
            application.contentResolver.notifyChange(Uri.parse("${StatusWire.PARENT}/$id"), null, 0)
        }
    }

    // 发送任务独立于等待方。取消或超时不等待阻塞中的 notifyChange，迟到回调无法覆盖新请求。
    internal suspend fun check(
        snapshot: Snapshot, deadlineMillis: Long = Long.MAX_VALUE, notify: (String) -> Unit,
    ): RoundResult {
        currentCoroutineContext().ensureActive()
        val pending = Pending(currentCoroutineContext()[Job], deadlineMillis)
        if (!pending.open()) return RoundResult(Reply(null, Failure.ABSENT), Reply(null, Failure.ABSENT))
        val previous = synchronized(this) { active.also { active = pending } }
        previous?.finished?.complete(Unit)
        val send = worker.launch {
            runCatching {
                val id = ByteArray(16).also(random::nextBytes).toHexString()
                val tag = checkNotNull(Readiness.tag(snapshot))
                synchronized(this@StatusClient) {
                    if (active !== pending || !pending.open()) return@launch
                    pending.round = StatusRound(
                        id, tag, snapshot.entries.size, pending.started, pending.deadline, SystemClock::elapsedRealtime,
                    )
                }
                notify(id)
            }.onFailure {
                synchronized(this@StatusClient) {
                    pending.missing = Failure.ERROR
                    pending.finished.complete(Unit)
                }
            }
        }
        try {
            val remaining = pending.deadline - SystemClock.elapsedRealtime()
            withTimeoutOrNull(remaining) { pending.finished.await() }
            currentCoroutineContext().ensureActive()
            synchronized(this) {
                val missing = if (active === pending) pending.missing else Failure.ABSENT
                val round = pending.round?.takeIf { active === pending }
                return round?.result(missing) ?: RoundResult(Reply(null, missing), Reply(null, missing))
            }
        } finally {
            synchronized(this) {
                pending.round?.close()
                if (active === pending) active = null
            }
            send.cancel()
        }
    }

    @Synchronized
    fun receive(role: HostRole, report: StatusReport): Boolean {
        val pending = active ?: return false
        val round = pending.round ?: return false
        if (!pending.open()) return false
        val accepted = round.accept(role, report)
        if (round.closed) pending.finished.complete(Unit)
        return accepted
    }
}
