package im.ixz.mirecorderextender.compat.audiomonitor.voip_v1

import android.content.ContentProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import im.ixz.mirecorderextender.compat.recorder.RecorderProbe
import im.ixz.mirecorderextender.core.Decision
import im.ixz.mirecorderextender.core.SessionGate
import im.ixz.mirecorderextender.core.VoipEvent
import im.ixz.mirecorderextender.hook.HookGroup
import im.ixz.mirecorderextender.hook.HookLog
import im.ixz.mirecorderextender.hook.routeReadiness
import im.ixz.mirecorderextender.status.HostObserver
import im.ixz.mirecorderextender.status.HostRole
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method

private const val ACTION = "miui.media.AUDIO_VOIP_RECORD_STATE_CHANGED_ACTION"

internal class VoipV1(
    private val module: XposedModule,
    private val host: VoipContracts,
    private val group: HookGroup,
    private val log: HookLog,
) {
    private val gate = SessionGate()
    private val commandObserver = ServiceObservation(gate) {
        runCatching { host.activePackage() }.onFailure { selection.failed("服务归属核验失败") }.getOrNull()
    }
    private val system = host.supportedPackages()
    private val enterprise = host.enterpriseActive()
    private val readiness = MonitorReadiness()
    private val settings = MonitorSettings(host, system)
    private val status by lazy {
        HostObserver(HostRole.AUDIO) { selection.peek(settings)?.let(commandObserver::status) }
    }
    private val selection: MonitorSelection = MonitorSelection(
        module::getRemotePreferences, host, readiness.generation, log::warn, { status.attach(it) }, ::publishSelection,
    )

    private fun publishSelection(context: Context, next: Verified) {
        settings.update(context, next, fromSelection = true)
        val prepared = prepareVerifiedList(
            next, selection::verified, readiness.generation, settings.publication, host.lists::initialized,
        ) {
            settings.ensureVendor(context, next.snapshot) {
                if (selection.verified() === next && readiness.generation.ready(next.snapshot)) {
                    settings.update(context, next)
                }
            }
        }
        when (prepared) {
            true -> log.info("音频组件已自动准备应用名单")
            false -> log.warn("音频组件自动准备未确认")
            null -> Unit
        }
    }

    fun install() {
        val installed = group.install(listOf(
            bind(host.initialize, ::initialized),
            bind(host.refresh, ::refresh),
            bind(host.change, ::changed),
            bind(host.receive, ::receive),
            bind(host.command, ::observeCommand),
            bind(host.allowed, ::observeAllowed),
            bind(host.destroy) {
                commandObserver.destroyed(it.thisObject)
                it.proceed()
            },
            bind(host.call, ::probe),
        ))
        if (installed) {
            log.info("音频组件挂接组已启用")
            selection.start()
        } else log.warn("音频组件挂接失败，整组未启用")
    }

    private fun bind(method: Method, callback: (Chain) -> Any?): () -> () -> Unit = {
        val handle = module.hook(method).intercept { chain ->
            if (group.enabled) callback(chain) else chain.proceed()
        }
        handle::unhook
    }

    private fun initialized(chain: Chain): Any? = settings.publication.initialize({ chain.proceed() }) {
        runCatching {
            val context = chain.getArg(0) as? Context ?: return@runCatching
            selection.attach(context)
            settings.update(context, selection.verified())
            selection.prepare()
        }.onFailure { selection.failed("音频组件名单同步失败") }
    }

    private fun refresh(chain: Chain): Any? {
        val prepared = runCatching {
            val fragment = checkNotNull(chain.thisObject)
            val context = host.context.get(fragment) as Context
            selection.attach(context)
            settings.update(context, selection.verified())
            fragment
        }.onFailure { selection.failed("原生列表刷新失败") }.getOrNull()
        val result = chain.proceed()
        prepared?.let(settings::opened)
        return result
    }

    private fun changed(chain: Chain): Any? {
        val fragment = chain.thisObject ?: return chain.proceed()
        val key = runCatching { host.key.invoke(chain.getArg(0)) as? String }.getOrNull()
            ?: return chain.proceed()
        val row = settings.displayedRow(fragment, key, selection)
        if (row == null && settings.extensionKey(key)) return false
        val result = chain.proceed()
        if (result == true && row != null) runCatching {
            settings.changed(host.context.get(fragment) as Context, row, chain.getArg(1) == true, selection)
        }.onFailure { selection.failed("本轮开关核验失败") }
        return result
    }

    private fun probe(chain: Chain): Any? = routeReadiness(chain.getArg(0) as? String, { chain.proceed() }) {
        runCatching {
            if (enterprise || chain.getArg(1) != null) return@runCatching null
            readiness.answer(chain.thisObject as ContentProvider, chain.getArg(2) as? Bundle, group.enabled) {
                selection.attach(it)
                selection.current()
            }.also {
                if (it != null) {
                    // 包替换会触发系统重验。同一修订也要在后台刷新安装行，校验前旧行不能准入。
                    selection.prepare()
                    log.info("音频组件已核验系统请求并返回就绪凭据")
                } else log.warn("音频组件未就绪或请求不匹配")
            }
        }.onFailure { log.warn("就绪请求核验失败") }.getOrNull()
    }

    private fun observeCommand(chain: Chain): Any? {
        val service = chain.thisObject ?: return chain.proceed()
        val intent = chain.getArg(0) as? Intent ?: return chain.proceed()
        return commandObserver.command(
            service, intent.getStringExtra("pkg"), intent.getIntExtra("source", -1),
            intent.getIntExtra("state", 1),
        ) { chain.proceed() }
    }

    private fun observeAllowed(chain: Chain): Any? {
        val result = chain.proceed()
        commandObserver.allowed(
            chain.thisObject, chain.getArg(0) as? String, chain.getArg(1) as Int,
            chain.getArg(2) as Int, result == true,
        )
        return result
    }

    private fun receive(chain: Chain): Any? {
        val intent = chain.getArg(1) as? Intent ?: return chain.proceed()
        if (intent.action != ACTION || enterprise) return chain.proceed()
        val pkg = intent.getStringExtra("pkg") ?: return chain.proceed()
        val state = intent.getIntExtra("state", -1)
        val event = VoipEvent(0, pkg, intent.getIntExtra("sessionId", -1), intent.getIntExtra("source", -1), state == 3)
        val decision = runCatching {
            decide(chain.getArg(0) as Context, event, state)
        }.onFailure { selection.failed("接收事件核验失败") }.getOrDefault(
            if (pkg in system && settings.vendorEntry(pkg) == true) Decision.NATIVE else Decision.IGNORE,
        )
        if (decision == Decision.IGNORE) return null
        return commandObserver.forward(event, decision) { chain.proceed() }
    }

    private fun decide(context: Context, event: VoipEvent, state: Int): Decision {
        val pkg = event.packageName
        // 已接受的结束和已拒绝的配对在配置、授权与云名单之前处理。
        if (state == 1 && gate.wasExtension(event)) {
            val paired = gate.decide(event, false)
            if (paired == Decision.ACCEPT && host.activePackage().let { it.isNotEmpty() && it != pkg }) {
                return Decision.IGNORE
            }
            return paired
        }
        val selected = selection.current().entries.any { it.identity.packageName == pkg } ||
            (pkg in system && settings.vendorEntry(pkg) != true && context.data().hasMarker(pkg))
        if (state == 3 && selected) {
            settings.ensureVendor(context, selection.verified()?.snapshot)
            val rows = selection.verified()
            if (rows != null && pkg in rows.rows && readiness.generation.ready(rows.snapshot) &&
                settings.vendorEntry(pkg) != null
            ) {
                settings.publication.recoverOnDemand { settings.update(context, rows) }
            }
        }
        when (frameworkPolicy(pkg in system, settings.vendorEntry(pkg), selected, enterprise)) {
            PassThrough.NATIVE -> return if (state == 1 || state == 3) {
                gate.decide(event.copy(native = true), false)
            } else Decision.NATIVE
            PassThrough.IGNORE -> return if (state == 1 || state == 3) gate.decide(event, false) else Decision.IGNORE
            PassThrough.CHECK -> Unit
        }
        if (state != 3 && state != 1) return Decision.IGNORE
        val eligible = state == 3 && event.source == 7 && event.sessionId > 0 && runCatching {
            permits(context, pkg)
        }.onFailure { selection.failed("应用资格核验失败") }.getOrDefault(false)
        return commandObserver.decide(event, eligible, selection::checkEnded)
    }

    private fun permits(context: Context, pkg: String): Boolean {
        if (!commandObserver.accepting) return false
        val verified = selection.verified() ?: return false
        if (!readiness.generation.ready(verified.snapshot)) return false
        val row = verified.rows[pkg]?.takeIf(settings::includes) ?: return false
        val data = context.data()
        val checks = StartChecks(
            candidate = row.candidate,
            installed = row.candidate.identity.takeIf { row.present(context.packageManager) },
            ready = group.enabled,
            blocked = host.blocked(context, pkg),
            globalEnabled = data.globalEnabled(),
            privacyAgreed = data.privacyAgreed(host),
            enabledForToken = data.state(row.candidate, settings.vendorEntry(pkg) == true).isEnabledForCurrentToken,
            serviceIdle = host.activePackage().isEmpty(),
            structureReady = RecorderProbe.checkStructure(RecorderProbe.inspect(context)).isReady,
        )
        return checks.permitsStart() && selection.current() === verified.snapshot &&
            readiness.generation.ready(verified.snapshot)
    }
}
