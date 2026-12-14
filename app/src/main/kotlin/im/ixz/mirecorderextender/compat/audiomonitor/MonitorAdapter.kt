package im.ixz.mirecorderextender.compat.audiomonitor

import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.VoipContracts
import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.VoipV1
import im.ixz.mirecorderextender.core.selectUnique
import im.ixz.mirecorderextender.hook.HookGroup
import im.ixz.mirecorderextender.hook.HookLog
import io.github.libxposed.api.XposedModule

internal class MonitorAdapter(private val module: XposedModule, private val log: HookLog) {
    fun install(loader: ClassLoader, group: HookGroup) {
        val matches = listOfNotNull(
            runCatching {
                val host = VoipContracts(loader)
                "audiomonitor/voip_v1" to { VoipV1(module, host, group, log).install() }
            }.getOrNull(),
        )
        val selected = selectUnique(matches.map { it.first })
        if (!selected.isReady) {
            log.warn("音频组件接口缺失或不唯一")
            return
        }
        matches.single { it.first == selected.adapterId }.second.invoke()
    }
}
