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

internal enum class PassThrough { NATIVE, CHECK }

internal fun frameworkPolicy(system: Boolean, vendor: Boolean, selected: Boolean, enterprise: Boolean) =
    if (enterprise || (system && (vendor || !selected))) PassThrough.NATIVE else PassThrough.CHECK
