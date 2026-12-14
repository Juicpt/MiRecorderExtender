package im.ixz.mirecorderextender.compat.framework

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioRecordingConfiguration
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import android.os.UserManager
import im.ixz.mirecorderextender.compat.framework.hyperos4.AudioEvents
import im.ixz.mirecorderextender.compat.framework.hyperos4.CallingIdentity
import im.ixz.mirecorderextender.compat.framework.hyperos4.FrameworkProfile
import im.ixz.mirecorderextender.compat.framework.hyperos4.HyperOsContracts
import im.ixz.mirecorderextender.compat.framework.hyperos4.mappedState
import im.ixz.mirecorderextender.config.SelectionReader
import im.ixz.mirecorderextender.config.installedIdentity
import im.ixz.mirecorderextender.core.AppIdentity
import im.ixz.mirecorderextender.core.EventContext
import im.ixz.mirecorderextender.core.Snapshot
import im.ixz.mirecorderextender.core.selectUnique
import im.ixz.mirecorderextender.hook.HookGroup
import im.ixz.mirecorderextender.hook.HookLog
import im.ixz.mirecorderextender.hook.Readiness
import im.ixz.mirecorderextender.hook.recordingsEnded
import im.ixz.mirecorderextender.status.HostObserver
import im.ixz.mirecorderextender.status.HostRole
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal fun verifiedInstallations(
    snapshot: Snapshot,
    identity: (String) -> AppIdentity?,
    packagesForUid: (Int) -> Array<String>?,
) = snapshot.copy(entries = snapshot.entries.filter {
    val app = it.identity
    identity(app.packageName) == app && packagesForUid(app.uid)?.singleOrNull() == app.packageName
})

private object BinderIdentity : CallingIdentity {
    override fun clear() = Binder.clearCallingIdentity()
    override fun restore(saved: Long) = Binder.restoreCallingIdentity(saved)
}

internal class FrameworkAdapter(private val module: XposedModule, private val log: HookLog) {
    fun install(loader: ClassLoader, group: HookGroup) {
        val sdk = Build.VERSION.SDK_INT
        val device = Build.DEVICE
        val build = Build.VERSION.INCREMENTAL
        val matches = listOfNotNull(
            runCatching {
                check(FrameworkProfile.knownBuild(device, build, sdk))
                val host = HyperOsContracts(
                    loader.loadClass("android.media.AudioServiceInjector"),
                    AudioRecordingConfiguration::class.java,
                    loader.loadClass("miui.enterprise.EnterpriseManagerStub"),
                )
                check(host.profile(device, build, sdk).supported())
                "framework/hyperos4" to host
            }.getOrNull(),
        )
        val selected = selectUnique(matches.map { it.first })
        if (!selected.isReady) {
            log.warn("系统构建或事件接口未确认，保留原判")
            return
        }
        val host = matches.single { it.first == selected.adapterId }.second
        val selection = FrameworkSelection(module, loader, log)
        val events = AudioEvents(
            selection::ready, selection::hit, selection::failed, BinderIdentity, selection::checkEnded,
        )
        val installed = group.install(listOf({
            val handle = module.hook(host.broadcast).intercept { chain ->
                if (!group.enabled) chain.proceed()
                else events.broadcast({ inspect(chain, host, selection, events) }) { chain.proceed() }
            }
            handle::unhook
        }, {
            val handle = module.hook(host.support).intercept { chain ->
                if (!group.enabled) chain.proceed()
                else events.support(chain.getArg(0) as? String) { chain.proceed() }
            }
            handle::unhook
        }))
        if (installed) {
            log.info("系统框架挂接组已启用")
            selection.start()
        } else {
            selection.close()
            log.warn("系统框架挂接失败，整组未启用")
        }
    }

    private fun inspect(
        chain: Chain,
        host: HyperOsContracts,
        selection: FrameworkSelection,
        events: AudioEvents,
    ): EventContext? {
        val state = mappedState(chain.getArg(0) as Int) ?: return null
        val config = chain.getArg(1) as? AudioRecordingConfiguration ?: return null
        val source = config.clientAudioSource
        if (source != 7) return null
        val name = host.packageName(config) ?: return null
        if (!selection.selected(name) && !events.owns(name)) return null
        if (!host.ordinaryMiss(name)) return null
        return EventContext(
            state, name, host.uid(config), config.clientAudioSessionId, source,
            native = false, enterprise = false, karaoke = false, inBroadcast = true, ordinaryMiss = true,
        )
    }
}

private class FrameworkSelection(
    module: XposedModule,
    loader: ClassLoader,
    private val log: HookLog,
) : AutoCloseable {
    private val worker = CoroutineScope(Dispatchers.IO.limitedParallelism(1))
    private val application = loader.loadClass("android.app.ActivityThread").getMethod("currentApplication").apply {
        check(returnType == Application::class.java && Modifier.isStatic(modifiers))
    }
    private val reader = SelectionReader(module::getRemotePreferences, ::readFailed) { changed() }
    private val monitor = MonitorConnection(reader::current, ::probe, ::schedule, SystemClock::elapsedRealtime, log)
    private val status by lazy { HostObserver(HostRole.FRAMEWORK, monitor::peek) }
    private val firstHit = AtomicBoolean()
    private var observing: Context? = null
    private val packages = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_USER_UNLOCKED) {
                if (reader.current().entries.isNotEmpty()) changed()
                return
            }
            monitor.packageChanged(intent.data?.schemeSpecificPart, intent.getIntExtra(Intent.EXTRA_UID, -1))
        }
    }

    fun start() = reader.refresh()
    fun ready(name: String) = monitor.ready(name)

    fun selected(name: String): Boolean {
        val entries = reader.current().entries
        for (index in entries.indices) if (entries[index].identity.packageName == name) return true
        return false
    }

    fun checkEnded(sessions: Set<Int>, done: (Boolean) -> Unit) = schedule(0) {
        val context = runCatching { application.invoke(null) as? Application }.getOrNull()
        done(recordingsEnded(context, sessions))
    }

    fun hit() {
        if (firstHit.compareAndSet(false, true)) schedule(0) { log.info("系统框架首次补充 VoIP 资格，两次查询和宿主均已返回") }
    }

    fun failed() = schedule(0) { log.warn("系统事件资格核验失败，保留原判") }

    private fun schedule(wait: Long, work: () -> Unit) {
        worker.launch {
            delay(wait)
            runCatching { work() }.onFailure { log.warn("系统框架后台核验失败") }
        }
    }

    private fun readFailed() {
        log.warn("系统框架远程配置读取失败")
    }

    private fun changed() {
        val snapshot = reader.current()
        runCatching {
            monitor.changed()
            if (snapshot.entries.isEmpty()) schedule(0) {
                if (reader.current().entries.isEmpty()) stopObserving()
            }
        }.onFailure {
            schedule(500) {
                log.warn("系统配置刷新失败")
                if (reader.current() === snapshot) monitor.changed()
            }
        }
    }

    // 仅在后台、主用户解锁且有候选时访问包管理器和受保护的只读就绪入口。
    private fun probe(snapshot: Snapshot, revoke: () -> Unit, restrict: (Snapshot) -> Unit): MonitorProof? {
        val context = application.invoke(null) as? Application ?: return null
        if (context.packageName != "android" || context.applicationInfo.uid != Process.SYSTEM_UID ||
            Process.myUserHandle() != UserHandle.getUserHandleForUid(0)) return null
        runCatching { status.attach(context) }
        if (observing == null) {
            val filter = IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply {
                addAction(Intent.ACTION_PACKAGE_CHANGED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addDataScheme("package")
            }
            context.registerReceiver(packages, filter, Context.RECEIVER_NOT_EXPORTED)
            observing = context
            try {
                context.registerReceiver(packages, IntentFilter(Intent.ACTION_USER_UNLOCKED), Context.RECEIVER_NOT_EXPORTED)
            } catch (e: Throwable) {
                stopObserving()
                throw e
            }
        }
        if (context.getSystemService(UserManager::class.java)?.isUserUnlocked != true) return null
        val pm = context.packageManager
        val verified = verifiedInstallations(snapshot, { installedIdentity(pm, it) }, pm::getPackagesForUid)
        restrict(verified)
        if (verified.entries.isEmpty() || !Readiness.matchesProvider(pm) || reader.current() !== snapshot) return null
        val reply = context.contentResolver.call(
            Uri.parse("content://${Readiness.AUTHORITY}"), Readiness.METHOD, null, Readiness.request(snapshot, revoke),
        )
        return MonitorProof(verified, Readiness.proof(reply, snapshot) ?: return null)
    }

    private fun stopObserving() {
        observing?.unregisterReceiver(packages)
        observing = null
    }

    override fun close() {
        reader.close()
        monitor.close()
        runCatching { status.close() }
        schedule(0, ::stopObserving)
    }
}
