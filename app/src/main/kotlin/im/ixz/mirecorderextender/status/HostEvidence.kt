package im.ixz.mirecorderextender.status

import im.ixz.mirecorderextender.core.Candidate
import im.ixz.mirecorderextender.core.Snapshot
import im.ixz.mirecorderextender.hook.ReadinessTag

internal enum class HostRole { FRAMEWORK, AUDIO }
internal enum class HostState { READY, NOT_READY, LIST_UNKNOWN }

/** 位序始终对应完整配置。Long 移位会截断为低 6 位，须单独处理满 64 位的边界。 */
internal data class Mask(val low: Long, val high: Long) {
    fun intersect(other: Mask) = Mask(low and other.low, high and other.high)

    fun validFor(count: Int) = when (count) {
        in 0..63 -> high == 0L && low ushr count == 0L
        in 64..127 -> high ushr (count - 64) == 0L
        128 -> true
        else -> false
    }

    companion object {
        val EMPTY = Mask(0, 0)
    }
}

internal fun maskOf(snapshot: Snapshot, verified: Collection<Candidate>): Mask {
    require(snapshot.entries.size <= 128)
    val candidates = verified.toHashSet()
    var low = 0L
    var high = 0L
    snapshot.entries.forEachIndexed { index, candidate ->
        if (candidate in candidates) {
            if (index < 64) low = low or (1L shl index)
            else high = high or (1L shl (index - 64))
        }
    }
    return Mask(low, high)
}

internal data class HostEvidence(val tag: ReadinessTag, val state: HostState, val mask: Mask = Mask.EMPTY) {
    init {
        require(state == HostState.READY || mask == Mask.EMPTY)
    }
}
