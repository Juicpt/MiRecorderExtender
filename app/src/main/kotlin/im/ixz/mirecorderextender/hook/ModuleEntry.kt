package im.ixz.mirecorderextender.hook

import android.os.Process
import android.os.SystemClock
import im.ixz.mirecorderextender.compat.audiomonitor.MonitorAdapter
import im.ixz.mirecorderextender.compat.framework.FrameworkAdapter
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam

class ModuleEntry : XposedModule() {
    private var systemProcess = false
    private var monitorProcess = false
    private val group = HookGroup()
    private val hookLog = HookLog(SystemClock::elapsedRealtime) { priority, stage ->
        log(priority, "MiRecorderExtender", stage)
    }

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        systemProcess = param.isSystemServer
        monitorProcess = !systemProcess && param.processName == Readiness.AUTHORITY
    }

    override fun onSystemServerStarting(param: SystemServerStartingParam) {
        if (!systemProcess || Process.myUid() != Process.SYSTEM_UID || group.enabled) return
        val loader = param.classLoader
        // 不在启动线程初始化协程、厂商静态字段或访问远程配置。
        Thread({
            runCatching {
                FrameworkAdapter(this, hookLog).install(loader, group)
            }.onFailure { hookLog.warn("系统框架初始化失败") }
        }, "MiRecorderExtender-init").start()
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (!monitorProcess || !param.isFirstPackage || param.packageName != Readiness.AUTHORITY ||
            param.applicationInfo.processName != Readiness.AUTHORITY || Process.myUid() != Process.SYSTEM_UID ||
            param.applicationInfo.uid != Process.SYSTEM_UID || group.enabled) return
        runCatching {
            MonitorAdapter(this, hookLog).install(param.classLoader, group)
        }.onFailure { hookLog.warn("音频组件初始化失败") }
    }
}
