package im.ixz.mirecorderextender.compat.audiomonitor.voip_v1

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import im.ixz.mirecorderextender.compat.recorder.RecorderProbe
import im.ixz.mirecorderextender.config.SelectionReader
import im.ixz.mirecorderextender.config.installedIdentity
import im.ixz.mirecorderextender.core.Candidate
import im.ixz.mirecorderextender.core.NativeEntry
import im.ixz.mirecorderextender.core.Snapshot
import im.ixz.mirecorderextender.hook.Readiness
import im.ixz.mirecorderextender.hook.recordingsEnded
import im.ixz.mirecorderextender.status.HostEvidence
import im.ixz.mirecorderextender.status.HostState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

internal data class InstalledRow(val candidate: Candidate, val entry: NativeEntry, val updated: Long) {
    // 签名由后台核验。使用时再次检查安装、更新时间和启停，包替换后需重新核验。
    fun present(pm: PackageManager): Boolean = try {
        val info = pm.getPackageInfo(entry.packageName, PackageManager.PackageInfoFlags.of(0))
        val app = info.applicationInfo
        app != null && info.packageName == entry.packageName && app.enabled &&
            app.uid == candidate.identity.uid && info.firstInstallTime == candidate.identity.firstInstallTime &&
            info.lastUpdateTime == updated && app.flags and ApplicationInfo.FLAG_INSTALLED != 0 &&
            app.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }
}

internal data class Verified(val snapshot: Snapshot, val rows: Map<String, InstalledRow>) {
    fun extensions(system: Set<String>, vendor: Set<String>, present: (InstalledRow) -> Boolean) =
        rows.filter { (pkg, row) ->
            frameworkPolicy(pkg in system, pkg in vendor, selected = true, enterprise = false) == PassThrough.CHECK &&
                present(row)
        }
}

/** 在主线程复核后台结果。相同配置重新核验安装后，也只能认本次合并发布的名单。 */
internal fun prepareVerifiedList(
    rows: Verified,
    current: () -> Verified?,
    generation: MonitorGeneration,
    publication: MonitorListPublication,
    initialized: () -> Boolean,
    initialize: () -> Unit,
): Boolean? {
    fun eligible() = rows.rows.isNotEmpty() && current() === rows && generation.ready(rows.snapshot)
    return publication.prepareOnce(::eligible, initialized) {
        initialize()
        eligible() && publication.snapshot?.verified === rows
    }
}

/** 只读后台采样。名单未知时不触发初始化。 */
internal fun peekAudio(
    current: () -> Snapshot,
    verified: () -> Verified?,
    generation: MonitorGeneration,
    list: () -> MonitorListSnapshot?,
): HostEvidence? = runCatching {
    val snapshot = current()
    val rows = verified()
    val ready = generation.ready(snapshot)
    val published = list()
    val tag = Readiness.tag(snapshot) ?: return null
    val evidence = when {
        !ready || rows?.snapshot !== snapshot || rows.rows.isEmpty() -> HostEvidence(tag, HostState.NOT_READY)
        published?.verified !== rows -> HostEvidence(tag, HostState.LIST_UNKNOWN)
        else -> HostEvidence(tag, HostState.READY, published.mask)
    }
    evidence.takeIf {
        current() === snapshot && verified() === rows && list() === published && generation.ready(snapshot) == ready
    }
}.getOrNull()

internal class MonitorSelection(
    preferences: (String) -> SharedPreferences,
    private val host: VoipContracts,
    private val generation: MonitorGeneration,
    private val report: (String) -> Unit,
    private val attached: (Context) -> Unit,
    private val publish: (Context, Verified) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = CoroutineScope(Dispatchers.IO.limitedParallelism(1))
    private val reader = SelectionReader(preferences) { changed() }
    @Volatile private var application: Context? = null
    @Volatile private var verified: Verified? = null
    private var pending: Snapshot? = null

    fun start() = reader.refresh()
    fun current() = reader.current()
    fun verified() = verified?.takeIf { it.snapshot === current() }

    fun peek(settings: MonitorSettings): HostEvidence? =
        peekAudio(::current, { verified() }, generation) { settings.listSnapshot }

    fun checkEnded(sessions: Set<Int>, done: (Boolean) -> Unit) {
        worker.launch {
            val ended = recordingsEnded(application, sessions)
            main.post { done(ended) }
        }
    }

    fun attach(context: Context) {
        if (application == null) {
            check(context.packageName == Readiness.AUTHORITY)
            application = checkNotNull(context.applicationContext)
        }
        if (verified() == null) prepare()
        runCatching { application?.let(attached) }
    }

    private fun changed() {
        generation.revoke()
        verified = null
        runCatching { prepare() }.onFailure { failed("配置刷新失败") }
    }

    fun failed(reason: String, retry: Boolean = true) {
        generation.revoke()
        verified = null
        report(reason)
        if (retry) {
            val snapshot = current()
            main.postDelayed({
                if (snapshot === current() && verified() == null) prepare(retry = false)
            }, 500L)
        }
    }

    @Synchronized
    fun prepare(retry: Boolean = true) {
        val context = application ?: return
        val snapshot = current()
        if (pending === snapshot) return
        pending = snapshot
        worker.launch {
            val result = runCatching {
                val pm = context.packageManager
                check(host.protectedComponents(pm) && !host.enterpriseActive())
                check(RecorderProbe.checkStructure(RecorderProbe.inspect(context)).isReady)
                val rows = snapshot.entries.mapNotNull { installed(pm, it) }
                if (rows.isNotEmpty() && current() === snapshot) host.confirmProtocol(context)
                Verified(snapshot, rows.associateBy { it.entry.packageName })
            }
            main.post {
                synchronized(this@MonitorSelection) {
                    if (pending !== snapshot) return@post
                    pending = null
                }
                if (current() !== snapshot) return@post
                runCatching {
                    val next = result.getOrThrow()
                    verified = next
                    publish(context, next)
                    if (current() === snapshot && verified === next) generation.publish(snapshot)
                }.onFailure { failed("配置或安装校验失败", retry) }
            }
        }
    }

    private fun installed(pm: PackageManager, candidate: Candidate): InstalledRow? {
        val name = candidate.identity.packageName
        if (name.startsWith("persist.sys.") || installedIdentity(pm, name) != candidate.identity) return null
        val info = pm.getPackageInfo(name, PackageManager.PackageInfoFlags.of(0))
        val label = info.applicationInfo?.loadLabel(pm)?.toString().orEmpty().ifBlank { name }
        val activities = if (name != "com.larksuite.suite") emptyList() else listOf(
            "com.ss.android.vc.meeting.module.multi.ByteRTCMeetingActivity",
            "com.ss.android.vc.meeting.module.multi.ByteRTCMeetingActivityInstance",
        ).filter {
            try {
                val activity = pm.getActivityInfo(ComponentName(name, it), PackageManager.ComponentInfoFlags.of(0))
                activity.packageName == name && activity.name == it && activity.enabled
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
        }
        val entry = NativeEntry(name, label, "$PREFIX${candidate.token}", activities)
        return InstalledRow(candidate, entry, info.lastUpdateTime)
    }

    companion object {
        const val PREFIX = "im.ixz.mirecorderextender/"
    }
}
