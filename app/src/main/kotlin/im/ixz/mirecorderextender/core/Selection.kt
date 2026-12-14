package im.ixz.mirecorderextender.core

import java.util.UUID
import kotlinx.serialization.Serializable

private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
private val digestPattern = Regex("[0-9a-f]{64}")
private val tokenPattern = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")

@Serializable
data class AppIdentity(
    val packageName: String,
    val uid: Int,
    val firstInstallTime: Long,
    val signer: String,
) {
    // 主用户的常规应用 UID，排除系统、隔离进程、SDK 沙箱及其他用户。
    fun valid(): Boolean = uid in 10000..19999 && firstInstallTime > 0 &&
        packageName.length <= 255 && packageName != "im.ixz.mirecorderextender" &&
        packagePattern.matches(packageName) && digestPattern.matches(signer)
}

@Serializable
data class Candidate(val identity: AppIdentity, val token: String)

@Serializable
data class Snapshot(val revision: Long, val entries: List<Candidate>) {
    fun find(identity: AppIdentity): Candidate? = entries.singleOrNull { it.identity == identity }

    fun add(identity: AppIdentity): Snapshot {
        require(entries.none { it.identity.packageName == identity.packageName })
        val candidate = Candidate(identity, UUID.randomUUID().toString())
        return Snapshot(revision + 1, entries + candidate).also { require(it.valid()) }
    }

    fun remove(candidate: Candidate): Snapshot {
        require(candidate in entries)
        return Snapshot(revision + 1, entries - candidate).also { require(it.valid()) }
    }

    fun valid(): Boolean = revision in 1 until Long.MAX_VALUE && entries.size <= 128 &&
        entries.all { it.identity.valid() && tokenPattern.matches(it.token) } &&
        entries.distinctBy { it.identity.packageName }.size == entries.size &&
        entries.distinctBy { it.token }.size == entries.size

    companion object {
        val EMPTY = Snapshot(0, emptyList())
    }
}
