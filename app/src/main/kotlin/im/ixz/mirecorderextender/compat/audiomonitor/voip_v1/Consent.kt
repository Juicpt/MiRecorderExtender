package im.ixz.mirecorderextender.compat.audiomonitor.voip_v1

import im.ixz.mirecorderextender.core.AppIdentity
import im.ixz.mirecorderextender.core.Candidate

internal data class SwitchState(val resetNative: Boolean, val isEnabledForCurrentToken: Boolean)

internal fun switchState(candidate: Candidate, value: String?, token: String?, vendor: Boolean) =
    SwitchState(
        resetNative = !vendor && value != null && value != "false" && (token != candidate.token || value != "true"),
        isEnabledForCurrentToken = value == "true" && token == candidate.token,
    )

internal data class StartChecks(
    val candidate: Candidate,
    val installed: AppIdentity?,
    val ready: Boolean,
    val blocked: Boolean,
    val globalEnabled: Boolean,
    val privacyAgreed: Boolean,
    val enabledForToken: Boolean,
    val serviceIdle: Boolean,
    val structureReady: Boolean,
) {
    fun permitsStart() = ready && !blocked && globalEnabled && privacyAgreed && enabledForToken &&
        serviceIdle && structureReady && installed == candidate.identity
}

internal enum class PassThrough { NATIVE, CHECK, IGNORE }

internal fun frameworkPolicy(system: Boolean, vendor: Boolean?, selected: Boolean, enterprise: Boolean) =
    when {
        enterprise || (system && (vendor == true || !selected)) -> PassThrough.NATIVE
        // 系统原生广播不带客户端 UID，无法把该会话归给本轮主用户候选。
        system -> PassThrough.IGNORE
        else -> PassThrough.CHECK
    }

internal fun privacyAgreed(region: String, ai: Boolean?, value: (String) -> String?): Boolean {
    // 其他地区由原生对话框逐次确认，不能用国内版的历史开关代替。
    if (region != "CN" || ai == null) return false
    val key = if (ai) "persist.sys.voip_record_ai.privacy" else "persist.sys.voip_record.privacy"
    return value(key) == "accept"
}
