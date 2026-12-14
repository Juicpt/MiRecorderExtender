package im.ixz.mirecorderextender.status

import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.Bundle
import android.os.Process
import im.ixz.mirecorderextender.hook.Readiness
import im.ixz.mirecorderextender.hook.ReadinessTag

internal data class StatusReport(val id: String, val role: HostRole, val evidence: HostEvidence)

/** 仅共享固定地址与标量格式。宿主无需加载管理进程的 Provider 或请求状态。 */
internal object StatusWire {
    private const val PACKAGE = "im.ixz.mirecorderextender"
    const val AUTHORITY = "$PACKAGE.status"
    const val METHOD = "report"
    const val PARENT = "content://$AUTHORITY/check"
    private const val VERSION = 1
    private val nonce = Regex("[0-9a-f]{32}")
    private val digest = Regex("[0-9a-f]{64}")
    private val build = Regex("(debug|release)/[1-9][0-9]{0,9}/[0-9a-f]{64}")
    private val keys = setOf(
        "id", "role", "version", "type", "build", "protocol", "revision", "digest", "state", "low", "high",
    )

    fun roleFor(uid: Int, caller: String?): HostRole? = when {
        uid != Process.SYSTEM_UID -> null
        caller == "android" -> HostRole.FRAMEWORK
        caller == Readiness.AUTHORITY -> HostRole.AUDIO
        else -> null
    }

    fun matches(info: ProviderInfo): Boolean =
        info.authority == AUTHORITY && info.packageName == PACKAGE && info.applicationInfo.packageName == PACKAGE &&
            info.name == "$PACKAGE.status.StatusProvider" && info.processName == PACKAGE && !info.multiprocess &&
            info.enabled && info.applicationInfo.enabled && !info.exported && !info.grantUriPermissions

    fun requestId(uri: Uri?): String? {
        val text = uri?.toString() ?: return null
        if (text.length != PARENT.length + 33 || !text.startsWith("$PARENT/")) return null
        return text.takeLast(32).takeIf(nonce::matches)
    }

    fun bundle(report: StatusReport) = report.evidence.tag.bundle().apply {
        putInt("version", VERSION)
        putString("id", report.id)
        putString("role", report.role.name)
        putString("state", report.evidence.state.name)
        putLong("low", report.evidence.mask.low)
        putLong("high", report.evidence.mask.high)
    }

    // Bundle 的带默认值 getter 会把错类型的位集读作 0，必须检查实际标量类型。
    @Suppress("DEPRECATION")
    fun parse(data: Bundle): StatusReport? = runCatching {
        require(data.keySet() == keys && data["version"] == VERSION)
        val id = (data["id"] as String).also { require(nonce.matches(it)) }
        val role = HostRole.entries.single { it.name == data["role"] }
        val state = HostState.entries.single { it.name == data["state"] }
        val tag = ReadinessTag(
            data["type"] as String, data["build"] as String, data["protocol"] as Int,
            data["revision"] as Long, data["digest"] as String,
        )
        require(tag.type == Readiness.METHOD && tag.protocol > 0 && tag.revision in 1 until Long.MAX_VALUE)
        require(build.matches(tag.build) && digest.matches(tag.digest))
        StatusReport(id, role, HostEvidence(tag, state, Mask(data["low"] as Long, data["high"] as Long)))
    }.getOrNull()
}
