package im.ixz.mirecorderextender.compat.audiomonitor.voip_v1

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import im.ixz.mirecorderextender.core.Candidate
import im.ixz.mirecorderextender.core.Snapshot
import im.ixz.mirecorderextender.status.maskOf
import java.lang.ref.WeakReference

private const val MARKER = "${MonitorSelection.PREFIX}switch/"
private const val OPEN = "persist.sys.voip_record.open"

internal fun Context.data(): SharedPreferences = getSharedPreferences("data", Context.MODE_PRIVATE)
internal fun SharedPreferences.globalEnabled() = getString(OPEN, null) == "true"
internal fun SharedPreferences.privacyAgreed(host: VoipContracts) =
    privacyAgreed(host.region(), host.aiCapability()) { getString(it, null) }
internal fun SharedPreferences.hasMarker(pkg: String) = contains(MARKER + pkg)
internal fun SharedPreferences.state(candidate: Candidate, vendor: Boolean): SwitchState {
    val pkg = candidate.identity.packageName
    return switchState(candidate, getString(pkg, null), getString(MARKER + pkg, null), vendor)
}

/** 只在主线程从合并成功的行计算。后台按 Verified 引用区分同一配置的多次安装核验。 */
internal class MonitorListSnapshot(
    val verified: Verified,
    merged: Collection<InstalledRow>,
    system: Set<String>,
    vendor: Set<String>,
) {
    val mask = maskOf(verified.snapshot, merged.mapNotNull { row ->
        val name = row.entry.packageName
        row.candidate.takeIf { name !in system && name !in vendor && verified.rows[name] == row }
    })
}

internal class MonitorListPublication {
    private var initializing = 0
    private var preparationAttempted = false
    private val automaticMerge = ThreadLocal<() -> Unit>()
    private var recoveryPending = false
    private var generation = 0L
    @Volatile var snapshot: MonitorListSnapshot? = null
        private set

    /** 只替换本次反射调用同步进入的首个回调。若未进入 Hook，也不能影响下一次原生初始化。 */
    fun invokeAutomatic(merge: () -> Unit, invoke: () -> Unit) {
        automaticMerge.set(merge)
        try {
            invoke()
        } finally {
            automaticMerge.remove()
        }
    }

    /** 自动准备失败后，宿主数组可能已修复但不会再触发初始化回调。 */
    fun recoverOnDemand(merge: () -> Unit) {
        synchronized(this) {
            if (!recoveryPending || initializing != 0) return
            recoveryPending = false
        }
        merge()
    }

    /** 前置条件仅做本地读取。宿主初始化及其发布回调在释放锁后执行。 */
    fun prepareOnce(
        eligible: () -> Boolean,
        initialized: () -> Boolean,
        prepare: () -> Boolean,
    ): Boolean? {
        synchronized(this) {
            if (preparationAttempted || initializing != 0) return null
            val canPrepare = runCatching { eligible() && !initialized() }.getOrDefault(false)
            if (!canPrepare) return null
            preparationAttempted = true
        }
        val prepared = runCatching(prepare).getOrDefault(false)
        if (!prepared) synchronized(this) { recoveryPending = snapshot == null }
        return prepared
    }

    @Synchronized
    fun invalidate(): Long {
        snapshot = null
        return ++generation
    }

    @Synchronized
    fun publish(update: Long, next: MonitorListSnapshot) {
        if (initializing == 0 && generation == update) {
            snapshot = next
            recoveryPending = false
        }
    }

    fun <T> initialize(proceed: () -> T, refresh: () -> Unit): T {
        val merge = automaticMerge.get()
        if (merge != null) automaticMerge.remove()
        // 进入和退出均换代，拒绝初始化之前或期间开始、随后才完成的旧更新。
        synchronized(this) {
            initializing++
            invalidate()
        }
        val result = try {
            proceed()
        } finally {
            synchronized(this) {
                invalidate()
                initializing--
            }
        }
        // 自动准备只尝试合并，由 prepareVerifiedList 核实发布结果。原生刷新失败仍按原规则撤销。
        if (merge == null) refresh() else runCatching(merge)
        return result
    }
}

internal class MonitorSettings(private val host: VoipContracts, private val system: Set<String>) {
    private var page = WeakReference<Any>(null)
    private data class Rows(val snapshot: Snapshot?, val byKey: Map<String, InstalledRow>)
    private var published: Rows? = null
    private var displayed: Rows? = null
    private var vendorKeys = emptySet<String>()
    private var vendor: Set<String>? = null
    val publication = MonitorListPublication()
    val listSnapshot get() = publication.snapshot

    fun vendorEntry(pkg: String): Boolean? = vendor?.contains(pkg)

    // 仅在主线程自动准备或接收真实开始事件时调用。Provider 和首页检查不直接初始化。
    fun ensureVendor(context: Context, snapshot: Snapshot?, automaticMerge: (() -> Unit)? = null) {
        if (automaticMerge != null) {
            // 准备失败时仍保留握手，事件准入与开关回调不能沿用上一次合并的行。
            published = null
            displayed = null
        }
        if (vendor == null || !host.lists.initialized()) {
            publication.invalidate()
            vendor = host.lists.vendorPackages(snapshot, automatic = automaticMerge != null) {
                val application = context.applicationContext
                fun initialize() { host.initialize.invoke(null, application) }
                if (automaticMerge == null) initialize() else publication.invokeAutomatic(automaticMerge, ::initialize)
            }
        }
    }

    /** 主线程在安装复核、原生页面或云配置更新后合并。冷启动时宿主可能还没有初始化任何数组。 */
    fun update(context: Context, verified: Verified?, fromSelection: Boolean = false) {
        val update = publication.invalidate()
        check(Looper.myLooper() == Looper.getMainLooper())
        vendor = host.lists.vendorPackages(if (fromSelection) verified?.snapshot else null)
        val currentVendor = vendor ?: run {
            published = null
            displayed = null
            return
        }
        val installed = verified?.extensions(system, currentVendor) { it.present(context.packageManager) }.orEmpty()
        if (verified != null) reconcile(context.data(), verified.snapshot, installed, currentVendor)
        val merged = host.lists.merge(installed.values.map { it.entry })
        val pairs = merged.keys.zip(merged.packages)
        vendorKeys = pairs.filter { it.second in currentVendor }.map { it.first }.toSet()
        val byKey = pairs.mapNotNull { (key, pkg) ->
            installed[pkg]?.let { key to it }
        }.toMap()
        published = Rows(verified?.snapshot, byKey)
        if (verified != null) {
            runCatching {
                publication.publish(update, MonitorListSnapshot(verified, byKey.values, system, currentVendor))
            }
        }
        val fragment = page.get()
        if (fromSelection && fragment != null && host.resumed.invoke(fragment) == true) host.refresh.invoke(fragment)
    }

    fun opened(fragment: Any) {
        page = WeakReference(fragment)
        displayed = published
    }

    fun extensionKey(key: String) = key !in vendorKeys && key.startsWith(MonitorSelection.PREFIX)

    fun includes(row: InstalledRow): Boolean = vendor != null && host.lists.initialized() &&
        published?.byKey?.containsValue(row) == true

    fun displayedRow(fragment: Any, key: String, selection: MonitorSelection): InstalledRow? {
        val rendered = displayed ?: return null
        if (page.get() !== fragment || rendered.snapshot !== selection.current()) return null
        val row = rendered.byKey[key] ?: return null
        if (published?.byKey?.get(key) != row) return null
        return row.takeIf { selection.verified()?.rows?.get(it.entry.packageName) == it }
    }

    /** 宿主返回接受且已按包写入字符串之后，才可能产生本轮标识。 */
    fun changed(context: Context, row: InstalledRow, enabled: Boolean, selection: MonitorSelection) {
        val data = context.data()
        val pkg = row.entry.packageName
        val accepted = enabled && selection.verified()?.rows?.get(pkg) == row &&
            row.present(context.packageManager) && data.getString(pkg, null) == "true" &&
            data.globalEnabled() && data.privacyAgreed(host) && !host.blocked(context, pkg)
        val editor = data.edit()
        if (accepted) editor.putString(MARKER + pkg, row.candidate.token) else editor.remove(MARKER + pkg)
        if (!editor.commit()) {
            editor.remove(MARKER + pkg).apply()
            error("保存本轮开关失败")
        }
    }
}

internal fun reconcile(
    data: SharedPreferences,
    snapshot: Snapshot,
    installed: Map<String, InstalledRow>,
    vendor: Set<String>,
) {
    if (snapshot.revision <= 0) return
    val selected = snapshot.entries.associateBy { it.identity.packageName }
    val editor = data.edit()
    var dirty = false
    // 仅清理本模块曾经确认的包。厂商接管后的开关值完全由原生维护。
    for (key in data.all.keys.filter { it.startsWith(MARKER) }) {
        val pkg = key.removePrefix(MARKER)
        // 包替换期间可能没有可用行。只有确认移除、换轮或开关已关闭才清理。
        val candidate = selected[pkg]
        if (candidate != null && data.state(candidate, pkg in vendor).isEnabledForCurrentToken) continue
        editor.remove(key)
        if (pkg !in vendor && !pkg.startsWith("persist.sys.") && data.getString(pkg, null) == "true") {
            editor.putString(pkg, "false")
        }
        dirty = true
    }
    for ((pkg, row) in installed) {
        if (data.state(row.candidate, pkg in vendor).resetNative) {
            editor.putString(pkg, "false")
            dirty = true
        }
    }
    if (dirty) check(editor.commit())
}
