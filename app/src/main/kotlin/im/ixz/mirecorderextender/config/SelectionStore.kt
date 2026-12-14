package im.ixz.mirecorderextender.config

import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import im.ixz.mirecorderextender.core.AppIdentity
import im.ixz.mirecorderextender.core.Snapshot
import java.security.MessageDigest
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

internal const val GROUP = "selection"
internal const val KEY = "snapshot"
private const val MAX_LENGTH = 96 * 1024
private const val SCHEMA = 1

@Serializable
private data class Envelope(val schema: Int, val snapshot: Snapshot)

internal fun encodeSnapshot(snapshot: Snapshot): String = Json.encodeToString(Envelope(SCHEMA, snapshot))

internal fun decodeSnapshot(value: String): Snapshot {
    require(value.length <= MAX_LENGTH)
    val envelope = Json.decodeFromString<Envelope>(value)
    require(envelope.schema == SCHEMA && envelope.snapshot.valid())
    // 仅写入端生成的规范形式有效，拒绝重复 JSON 键及宽松的类型转换。
    require(encodeSnapshot(envelope.snapshot) == value)
    return envelope.snapshot
}

// 候选字段损坏时仍可识别同格式修订号。重复键、未知格式和类型转换均不可采信。
private fun rejectedRevision(value: String): Long? = runCatching {
    require(value.length <= MAX_LENGTH)
    val root = Json.parseToJsonElement(value).jsonObject
    require(root.toString() == value && root["schema"] == JsonPrimitive(SCHEMA))
    val field = root.getValue("snapshot").jsonObject.getValue("revision").jsonPrimitive
    field.long.also { require(field == JsonPrimitive(it) && it in 1 until Long.MAX_VALUE) }
}.getOrNull()

private fun Snapshot.frozen() = copy(entries = Collections.unmodifiableList(entries.toList()))

/** 每个进程持有独立实例。仅管理端提供提交函数，读取当前快照无需等待提交或解码。 */
class SelectionStore(private val commit: ((String) -> Boolean)? = null) {
    @Volatile private var visible = Snapshot.EMPTY
    var needsRebind = false
        private set

    fun current(): Snapshot = visible

    @Synchronized
    fun save(next: Snapshot): Result<Snapshot> = runCatching {
        val write = checkNotNull(commit)
        check(!needsRebind)
        val candidate = next.frozen()
        require(candidate.revision == visible.revision + 1 && candidate.valid())
        // commit 抛错或返回 false 时，本服务实例的缓存都不再可信。
        needsRebind = true
        check(write(encodeSnapshot(candidate)))
        needsRebind = false
        visible = candidate
        candidate
    }

    @Synchronized
    fun accept(next: Snapshot): Boolean {
        if (needsRebind) return false
        if (next.revision !in 1 until Long.MAX_VALUE) return invalidate(null)
        if (!next.valid()) return invalidate(next.revision)
        if (next.revision < visible.revision || next == visible) return false
        if (next.revision == visible.revision) return invalidate(next.revision)
        visible = next.frozen()
        return true
    }

    @Synchronized
    fun load(value: String?): Boolean {
        if (needsRebind) return false
        if (value == null) return if (visible == Snapshot.EMPTY) false else invalidate(null)
        val next = runCatching { decodeSnapshot(value) }.getOrNull()
        return if (next == null) invalidate(rejectedRevision(value)) else accept(next)
    }

    // 损坏即清空资格，保留最高修订号。无法确认顺序时，须等宿主重建后从可信来源重新加载。
    private fun invalidate(revision: Long?): Boolean {
        if (revision == null) needsRebind = true
        visible = Snapshot(maxOf(visible.revision, revision ?: 0L), emptyList())
        return false
    }
}

/** 两个 Hook 进程分别持有一个实例。初始化时调用 refresh，回调只读 current。 */
class SelectionReader(
    private val getRemotePreferences: (String) -> SharedPreferences,
    private val onReadFailure: () -> Unit,
    private val onChange: (Snapshot) -> Unit,
) : AutoCloseable {
    constructor(
        getRemotePreferences: (String) -> SharedPreferences,
        onChange: (Snapshot) -> Unit = {},
    ) : this(getRemotePreferences, {}, onChange)

    private val store = SelectionStore()
    private val worker = CoroutineScope(Dispatchers.IO.limitedParallelism(1))
    private var prefs: SharedPreferences? = null
    @Volatile private var closed = false
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == KEY) refresh()
    }

    fun current(): Snapshot = if (closed) Snapshot.EMPTY else store.current()

    fun refresh() {
        if (closed) return
        worker.launch {
            if (closed) return@launch
            val previous = store.current()
            val encoded = runCatching {
                val source = getRemotePreferences(GROUP)
                if (source !== prefs) {
                    source.registerOnSharedPreferenceChangeListener(listener)
                    val previousSource = prefs
                    prefs = source
                    runCatching { previousSource?.unregisterOnSharedPreferenceChangeListener(listener) }
                }
                source.getString(KEY, null)
            }
            store.load(encoded.getOrNull())
            val next = store.current()
            if (!closed && next != previous) runCatching { onChange(next) }
            if (!closed && encoded.isFailure) runCatching { onReadFailure() }
        }
    }

    override fun close() {
        closed = true
        worker.launch {
            runCatching { prefs?.unregisterOnSharedPreferenceChangeListener(listener) }
            prefs = null
        }
    }
}

/** 后台查询，管理页和两个宿主共用同一安装身份算法。签名轮换后需重新添加。 */
fun installedIdentity(packageManager: PackageManager, packageName: String): AppIdentity? = runCatching {
    val flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
    val info = packageManager.getPackageInfo(packageName, flags)
    val app = checkNotNull(info.applicationInfo)
    val systemFlags = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
    check(info.packageName == packageName && app.enabled && app.flags and systemFlags == 0)
    check(app.flags and ApplicationInfo.FLAG_INSTALLED != 0)
    val signers = checkNotNull(info.signingInfo?.apkContentsSigners)
    check(signers.isNotEmpty())
    val digest = MessageDigest.getInstance("SHA-256")
    val hashes = signers.map { digest.digest(it.toByteArray()).toHexString() }.sorted()
    val signer = hashes.singleOrNull() ?: digest.digest(hashes.joinToString("").toByteArray()).toHexString()
    AppIdentity(packageName, app.uid, info.firstInstallTime, signer).also { require(it.valid()) }
}.getOrNull()
