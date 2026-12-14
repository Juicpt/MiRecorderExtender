package im.ixz.mirecorderextender.compat.audiomonitor.voip_v1

import android.content.ContentProvider
import android.content.Context
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Bundle
import android.os.Process
import im.ixz.mirecorderextender.core.Snapshot
import im.ixz.mirecorderextender.hook.Readiness

/** 回调失败或配置失效立即撤销。不可变快照的引用同时区分相同修订的旧任务。 */
internal class MonitorGeneration {
    private var verified: Snapshot? = null
    @Volatile private var acknowledged: Snapshot? = null

    fun ready(snapshot: Snapshot) = acknowledged === snapshot

    @Synchronized
    fun publish(snapshot: Snapshot) {
        if (verified !== snapshot) acknowledged = null
        verified = snapshot
    }

    @Synchronized
    fun arm(snapshot: Snapshot?): Boolean {
        acknowledged = snapshot?.takeIf { verified === it }
        return acknowledged != null
    }

    @Synchronized
    fun revoke() {
        acknowledged = null
        verified = null
    }
}

internal class MonitorReadiness {
    private val lifetime = Binder()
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
        generation.arm(null)
        val protected = context.checkCallingPermission(Readiness.PERMISSION) == PackageManager.PERMISSION_GRANTED &&
            Readiness.matchesProvider(context.packageManager)
        if (!protected) return null
        val snapshot = current(context)
        val request = Readiness.parse(extras)
        if (!request.acceptedBy(Readiness.tag(snapshot), enabled, uid, caller, protected)) return null
        val reply = Readiness.reply(request, lifetime)
        return reply.takeIf { generation.arm(snapshot) && current(context) === snapshot }
    }
}
