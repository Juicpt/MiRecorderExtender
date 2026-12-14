package im.ixz.mirecorderextender.hook

import android.os.Process
import android.os.SystemClock
import im.ixz.mirecorderextender.compat.audiomonitor.MonitorAdapter
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam

class ModuleEntry : XposedModule() {
    private var monitorProcess = false
    private val group = HookGroup()
    private val monitorLog = HookLog(SystemClock::elapsedRealtime) { priority, stage ->
        log(priority, "MiRecorderExtender", stage)
    }

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        monitorProcess = !param.isSystemServer && param.processName == Readiness.AUTHORITY
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (!monitorProcess || !param.isFirstPackage || param.packageName != Readiness.AUTHORITY ||
            param.applicationInfo.processName != Readiness.AUTHORITY || Process.myUid() != Process.SYSTEM_UID ||
            param.applicationInfo.uid != Process.SYSTEM_UID || group.enabled) return
        runCatching {
            MonitorAdapter(this, monitorLog).install(param.classLoader, group)
        }.onFailure { monitorLog.warn("音频组件初始化失败") }
    }
}
