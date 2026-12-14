package im.ixz.mirecorderextender.compat.recorder

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ComponentInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Process
import android.os.UserHandle
import im.ixz.mirecorderextender.core.Check
import im.ixz.mirecorderextender.core.Check.Status

enum class AiCapability { NOT_OBSERVED, AVAILABLE, UNAVAILABLE, TIMED_OUT, PERMISSION_REQUIRED }

enum class RecorderIssue(val status: Status, val reason: String) {
    UNKNOWN(Status.PENDING, "暂无法核实录音机安装状态"),
    MISSING(Status.UNSUPPORTED, "录音机未安装"),
    ENABLED_UNKNOWN(Status.PENDING, "暂无法核实录音机启用状态"),
    DISABLED(Status.UNSUPPORTED, "录音机已停用"),
    ENTRY_UNKNOWN(Status.PENDING, "暂无法核实 AI 录音纪要设置入口"),
    ENTRY(Status.UNSUPPORTED, "AI 录音纪要设置入口缺失、停用或发生变化"),
    SERVICE(Status.UNSUPPORTED, "录音机 AIRecordService 缺失、停用或发生变化"),
    PROVIDER(Status.UNSUPPORTED, "录音机 AI Provider 缺失、停用或归属发生变化"),
}

data class RecorderComponent(
    val packageName: String,
    val className: String,
    val exported: Boolean,
    val processName: String? = null,
)

data class RecorderFacts(
    // null 表示当前进程无法核实包的存在性。
    val packagePresent: Boolean?,
    val recorderEnabled: Boolean? = null,
    val settingsEntry: RecorderComponent? = null,
    val service: RecorderComponent? = null,
    // 由录音机的 AI Provider authority 解析得到。
    val provider: RecorderComponent? = null,
    val settingsVisibilityKnown: Boolean = true,
    val aiCapability: AiCapability = AiCapability.NOT_OBSERVED,
    val version: String? = null,
    val versionCode: Long? = null,
)

object RecorderProbe {
    private const val ADAPTER_ID = "recorder/ai_v1"
    private const val MODULE_PACKAGE = "im.ixz.mirecorderextender"
    private const val RECORDER_PACKAGE = "com.android.soundrecorder"
    private const val MONITOR_PACKAGE = "com.miui.audiomonitor"
    private const val SETTINGS_ACTION = "miui.intent.action.VOIPRECORD_SETTINGS"
    private const val SETTINGS_ACTIVITY = "$MONITOR_PACKAGE.VoipRecordSettingsActivity"
    private const val RECORD_SERVICE = "$RECORDER_PACKAGE.ai.airecorder.AIRecordService"
    private const val RECORD_SERVICE_PROCESS = "$RECORDER_PACKAGE:remote"
    private const val AI_PROVIDER_AUTHORITY = "$RECORDER_PACKAGE.airecordprovider"

    fun check(facts: RecorderFacts): Check {
        val structure = checkStructure(facts)
        if (!structure.isReady) return structure

        return when (facts.aiCapability) {
            AiCapability.AVAILABLE -> structure.copy(reason = "宿主已确认 AI 能力可用")
            AiCapability.NOT_OBSERVED -> structure.copy(status = Status.PENDING, reason = "AI 能力待宿主确认")
            AiCapability.TIMED_OUT -> structure.copy(status = Status.PENDING, reason = "AI 能力查询超时，可再次检查")
            AiCapability.PERMISSION_REQUIRED -> structure.copy(status = Status.PENDING, reason = "等待原生 AI 授权")
            AiCapability.UNAVAILABLE -> structure.copy(status = Status.UNSUPPORTED, reason = "宿主确认 AI 能力不可用")
        }
    }

    fun checkStructure(facts: RecorderFacts): Check =
        issue(facts)?.let { Check(it.status, it.reason) }
            ?: Check(Status.READY, "录音机组件及设置入口可用", ADAPTER_ID)

    fun issue(facts: RecorderFacts): RecorderIssue? = when {
        facts.packagePresent == null -> RecorderIssue.UNKNOWN
        !facts.packagePresent -> RecorderIssue.MISSING
        facts.recorderEnabled == null -> RecorderIssue.ENABLED_UNKNOWN
        !facts.recorderEnabled -> RecorderIssue.DISABLED
        !facts.settingsVisibilityKnown -> RecorderIssue.ENTRY_UNKNOWN
        !facts.settingsEntry.matches(MONITOR_PACKAGE, SETTINGS_ACTIVITY) ->
            RecorderIssue.ENTRY
        !facts.service.matches(RECORDER_PACKAGE, RECORD_SERVICE) || facts.service?.processName != RECORD_SERVICE_PROCESS ->
            RecorderIssue.SERVICE
        !facts.provider.matches(RECORDER_PACKAGE) ->
            RecorderIssue.PROVIDER
        else -> null
    }

    /** 在模块应用或音频组件中读取当前安装声明。AI 能力由原生宿主单独检查。 */
    fun inspect(context: Context): RecorderFacts = try {
        inspectInstalledComponents(context)
    } catch (_: SecurityException) {
        RecorderFacts(packagePresent = null)
    }

    private fun inspectInstalledComponents(context: Context): RecorderFacts {
        val packages = context.packageManager
        val recorder = queryInstalled {
            packages.getPackageInfo(RECORDER_PACKAGE, PackageManager.PackageInfoFlags.of(0))
        } ?: return RecorderFacts(
            packagePresent = if (context.canConfirmMissingPackage(RECORDER_PACKAGE)) false else null,
        )

        val facts = RecorderFacts(
            packagePresent = true,
            recorderEnabled = recorder.applicationInfo?.enabled,
            version = recorder.versionName,
            versionCode = recorder.longVersionCode,
        )
        if (facts.recorderEnabled != true) return facts

        val entry = querySettingsEntry(packages::queryIntentActivities)
        val canInspectEntry = entry != null || context.canConfirmMissingPackage(MONITOR_PACKAGE) || queryInstalled {
            packages.getApplicationInfo(MONITOR_PACKAGE, PackageManager.ApplicationInfoFlags.of(0))
        } != null
        val service = queryInstalled {
            packages.getServiceInfo(ComponentName(RECORDER_PACKAGE, RECORD_SERVICE), PackageManager.ComponentInfoFlags.of(0))
        }
        val provider = packages.resolveContentProvider(AI_PROVIDER_AUTHORITY, PackageManager.ComponentInfoFlags.of(0))
        return facts.copy(
            settingsVisibilityKnown = canInspectEntry,
            settingsEntry = entry?.toRecorderComponent(),
            service = service?.toRecorderComponent(),
            provider = provider?.toRecorderComponent(),
        )
    }

    private fun explicitSettings() = Intent(SETTINGS_ACTION).setClassName(MONITOR_PACKAGE, SETTINGS_ACTIVITY)

    // 与录音机使用同一显式入口和零查询标志。启动前重新解析，不能复用旧检查结果。
    internal fun querySettingsEntry(
        query: (Intent, PackageManager.ResolveInfoFlags) -> List<ResolveInfo>,
    ): ActivityInfo? = query(explicitSettings(), PackageManager.ResolveInfoFlags.of(0)).singleOrNull()?.activityInfo

    internal fun isPrimaryUser(processUser: UserHandle = Process.myUserHandle()) =
        processUser == UserHandle.getUserHandleForUid(0)

    fun settingsIntent(context: Context): Intent? = settingsIntent(
        query = context.packageManager::queryIntentActivities,
        granted = { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED },
    )

    internal fun settingsIntent(
        query: (Intent, PackageManager.ResolveInfoFlags) -> List<ResolveInfo>,
        granted: (String) -> Boolean,
        processUser: UserHandle = Process.myUserHandle(),
    ): Intent? = runCatching {
        // 目录加载中或超时时没有可信的用户标记，启动入口直接核对进程所属用户。
        if (!isPrimaryUser(processUser)) return null
        val entry = querySettingsEntry(query) ?: return null
        val owner = entry.applicationInfo ?: return null
        if (!entry.enabled || !owner.enabled || owner.packageName != MONITOR_PACKAGE ||
            entry.targetActivity != null ||
            !entry.toRecorderComponent().matches(MONITOR_PACKAGE, SETTINGS_ACTIVITY) ||
            entry.permission?.let(granted) == false
        ) return null
        explicitSettings()
    }.getOrNull()

    private fun Context.canConfirmMissingPackage(target: String): Boolean =
        packageName == MODULE_PACKAGE || packageName == target ||
            checkSelfPermission(Manifest.permission.QUERY_ALL_PACKAGES) == PackageManager.PERMISSION_GRANTED

    private fun ComponentInfo.toRecorderComponent(): RecorderComponent =
        RecorderComponent(packageName, name, exported, processName)

    private fun RecorderComponent?.matches(owner: String, name: String? = null): Boolean =
        this != null && exported && packageName == owner && (name == null || className == name)

    private inline fun <T> queryInstalled(query: () -> T): T? = try {
        query()
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }
}
