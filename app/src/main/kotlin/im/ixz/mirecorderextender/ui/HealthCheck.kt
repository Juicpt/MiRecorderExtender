package im.ixz.mirecorderextender.ui

import im.ixz.mirecorderextender.compat.recorder.RecorderIssue
import im.ixz.mirecorderextender.config.ConnectionState
import im.ixz.mirecorderextender.core.Check
import im.ixz.mirecorderextender.core.Snapshot
import im.ixz.mirecorderextender.status.Failure
import im.ixz.mirecorderextender.status.HostState
import im.ixz.mirecorderextender.status.Mask
import im.ixz.mirecorderextender.status.Reply
import im.ixz.mirecorderextender.status.RoundResult
import im.ixz.mirecorderextender.status.maskOf

enum class Summary {
    CHECKING, SETUP, RECORDER_UNAVAILABLE, UNSUPPORTED, EMPTY, INVALID_APPS, UNCONFIRMED, NO_COMMON, READY, HISTORY,
}

enum class Remedy {
    NONE, PRIMARY_USER, CONNECT, UPDATE_FRAMEWORK, BOTH_SCOPES, SYSTEM_SCOPE, AUDIO_SCOPE, REBIND, CONFIG,
    INSTALL_RECORDER, ENABLE_RECORDER, CHECK_COMPONENTS, UNSUPPORTED, ADD_APP, REVIEW_APPS, RECHECK, OPEN_SETTINGS, RESTART,
}

enum class LsposedStatus(val remedy: Remedy) {
    CHECKING(Remedy.NONE), DISCONNECTED(Remedy.CONNECT), INCOMPATIBLE(Remedy.UPDATE_FRAMEWORK),
    BOTH_SCOPES(Remedy.BOTH_SCOPES), SYSTEM_SCOPE(Remedy.SYSTEM_SCOPE), AUDIO_SCOPE(Remedy.AUDIO_SCOPE),
    REBIND(Remedy.REBIND), CONFIG(Remedy.CONFIG), PASSED(Remedy.NONE), UNKNOWN(Remedy.RECHECK),
}

enum class HostStatus {
    NOT_CHECKED, CHECKING, UNSUPPORTED, ABSENT, ERROR, OUTDATED, CONFIG_MISMATCH, NOT_READY, LIST_UNKNOWN, READY,
}

data class Health(
    val summary: Summary = Summary.CHECKING,
    val lsposed: LsposedStatus = LsposedStatus.CHECKING,
    val recorder: RecorderIssue? = RecorderIssue.UNKNOWN, // null 表示安装声明检查通过。
    val framework: HostStatus = HostStatus.NOT_CHECKED,
    val audio: HostStatus = HostStatus.NOT_CHECKED,
    val remedy: Remedy = Remedy.NONE,
    val checkedAtMillis: Long? = null,
    val stale: Boolean = false,
)

internal object HealthCheck {
    private fun connectionStatus(connection: ConnectionState) = with(connection) {
        when {
            !connected -> LsposedStatus.DISCONNECTED
            apiVersion < 102 || !remote || !system -> LsposedStatus.INCOMPATIBLE
            !systemScope && !audioScope -> LsposedStatus.BOTH_SCOPES
            !systemScope -> LsposedStatus.SYSTEM_SCOPE
            !audioScope -> LsposedStatus.AUDIO_SCOPE
            needsRebind -> LsposedStatus.REBIND
            !writable || snapshot != Snapshot.EMPTY && !snapshot.valid() -> LsposedStatus.CONFIG
            else -> LsposedStatus.PASSED
        }
    }

    fun evaluate(connection: ConnectionState, catalog: Catalog?, result: RoundResult?): Health =
        evaluate(connection, catalog, result, connectionStatus(connection))

    fun connectionUnavailable(catalog: Catalog) = evaluate(ConnectionState(), catalog, null, LsposedStatus.UNKNOWN)

    private fun evaluate(
        connection: ConnectionState, catalog: Catalog?, result: RoundResult?, lsposed: LsposedStatus,
    ): Health {
        val snapshot = connection.snapshot
        val local = Health(
            lsposed = lsposed,
            recorder = if (catalog == null) RecorderIssue.UNKNOWN else catalog.recorderIssue,
            framework = if (catalog?.knownBuild == false) HostStatus.UNSUPPORTED else HostStatus.NOT_CHECKED,
        )
        fun problem(summary: Summary, remedy: Remedy) = local.copy(summary = summary, remedy = remedy)
        if (catalog == null) return local
        if (!catalog.primaryUser) return problem(Summary.SETUP, Remedy.PRIMARY_USER)
        if (lsposed != LsposedStatus.PASSED && lsposed != LsposedStatus.UNKNOWN) {
            return problem(Summary.SETUP, lsposed.remedy)
        }
        val issue = catalog.recorderIssue
        if (issue?.status == Check.Status.UNSUPPORTED) {
            val remedy = when (issue) {
                RecorderIssue.MISSING -> Remedy.INSTALL_RECORDER
                RecorderIssue.DISABLED -> Remedy.ENABLE_RECORDER
                else -> Remedy.CHECK_COMPONENTS
            }
            return problem(Summary.RECORDER_UNAVAILABLE, remedy)
        }
        if (catalog.knownBuild == false) return problem(Summary.UNSUPPORTED, Remedy.UNSUPPORTED)
        if (lsposed == LsposedStatus.UNKNOWN || issue != null || catalog.knownBuild == null) {
            return problem(Summary.UNCONFIRMED, Remedy.RECHECK)
        }
        if (snapshot.entries.isEmpty()) return problem(Summary.EMPTY, Remedy.ADD_APP)
        val rows = catalog.selected(snapshot)
        val valid = rows.filter { it.status == AppStatus.PENDING }.map { it.candidate }
        if (valid.isEmpty()) {
            return if (rows.any { it.status == AppStatus.UNVERIFIED }) problem(Summary.UNCONFIRMED, Remedy.RECHECK)
            else problem(Summary.INVALID_APPS, Remedy.REVIEW_APPS)
        }
        if (result == null) return local.copy(framework = HostStatus.CHECKING, audio = HostStatus.CHECKING)

        val framework = status(result.framework, connection.frameworkOutdated)
        val audio = status(result.audio, connection.audioOutdated)
        val checked = local.copy(framework = framework, audio = audio)
        if (framework != HostStatus.READY || audio != HostStatus.READY) {
            val remedy = when {
                framework == HostStatus.OUTDATED || audio == HostStatus.OUTDATED -> Remedy.RESTART
                audio == HostStatus.LIST_UNKNOWN -> Remedy.OPEN_SETTINGS
                else -> Remedy.RECHECK
            }
            return checked.copy(summary = Summary.UNCONFIRMED, remedy = remedy)
        }
        // StatusClient 已核验角色、构建、完整配置和位界限。位序不能按有效行重新编号。
        val common = maskOf(snapshot, valid)
            .intersect(checkNotNull(result.framework.evidence).mask)
            .intersect(checkNotNull(result.audio.evidence).mask)
        return if (common == Mask.EMPTY) checked.copy(summary = Summary.NO_COMMON, remedy = Remedy.RECHECK)
        else checked.copy(summary = Summary.READY)
    }

    private fun status(reply: Reply, outdated: Boolean): HostStatus = when {
        outdated || reply.failure == Failure.BUILD_MISMATCH -> HostStatus.OUTDATED
        reply.failure == Failure.CONFIG_MISMATCH -> HostStatus.CONFIG_MISMATCH
        reply.failure == Failure.ABSENT -> HostStatus.ABSENT
        reply.evidence?.state == HostState.READY -> HostStatus.READY
        reply.evidence?.state == HostState.NOT_READY -> HostStatus.NOT_READY
        reply.evidence?.state == HostState.LIST_UNKNOWN -> HostStatus.LIST_UNKNOWN
        else -> HostStatus.ERROR
    }
}
