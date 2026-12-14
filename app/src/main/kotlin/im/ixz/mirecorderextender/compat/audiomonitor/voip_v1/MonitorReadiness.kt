package im.ixz.mirecorderextender.compat.audiomonitor.voip_v1

import android.content.ContentProvider
import android.content.Context
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Bundle
import android.os.Process
import im.ixz.mirecorderextender.core.Snapshot
import im.ixz.mirecorderextender.hook.Readiness
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** 回调失败或配置失效立即撤销。不可变快照的引用同时区分相同修订的旧任务。 */
internal class MonitorGeneration {
    private var verified: Snapshot? = null
    private var invalidate: (() -> Unit)? = null
    @Volatile private var acknowledged: Snapshot? = null

    fun ready(snapshot: Snapshot) = acknowledged === snapshot

    @Synchronized
    fun publish(snapshot: Snapshot) {
        if (verified !== snapshot) revoke()
        verified = snapshot
    }

    @Synchronized
    fun arm(snapshot: Snapshot, notify: () -> Unit = {}): Boolean {
        if (verified !== snapshot) return false
        invalidate = notify
        acknowledged = snapshot
        return true
    }

    @Synchronized
    fun revoke() {
        acknowledged = null
        verified = null
        val notify = invalidate
        invalidate = null
        if (notify != null) runCatching { notify() }
    }
}

internal class MonitorReadiness {
    private val lifetime = Binder()
    private val worker = CoroutineScope(Dispatchers.IO.limitedParallelism(1))
    val generation = MonitorGeneration()

    fun answer(
        provider: ContentProvider,
        extras: Bundle?,
        enabled: Boolean,
        current: (Context) -> Snapshot,
    ): Bundle? {
        val uid = Binder.getCallingUid()
        if (uid != Process.SYSTEM_UID || Binder.getCallingPid() == Process.myPid() || extras == null) return null
        val context = provider.context ?: return null
        val caller = provider.callingPackage
        if (caller != "android" || context.packageName != Readiness.AUTHORITY || !enabled) return null
        val protected = context.checkCallingPermission(Readiness.PERMISSION) == PackageManager.PERMISSION_GRANTED &&
            Readiness.matchesProvider(context.packageManager)
        if (!protected) return null
        val snapshot = current(context)
        val request = Readiness.parse(extras)
        if (!request.acceptedBy(Readiness.tag(snapshot), enabled, uid, caller, protected)) return null
        val notification = Readiness.invalidation(extras) ?: return null
        val reply = Readiness.reply(request, lifetime)
        val armed = generation.arm(snapshot) {
            worker.launch { runCatching { notification.send(0, null) } }
        }
        return reply.takeIf { armed && current(context) === snapshot }
    }
}
