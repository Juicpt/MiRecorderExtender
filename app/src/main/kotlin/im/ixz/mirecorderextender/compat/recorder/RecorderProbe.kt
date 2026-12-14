package im.ixz.mirecorderextender.compat.recorder

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ComponentInfo
import android.content.pm.PackageManager
import im.ixz.mirecorderextender.core.Check
import im.ixz.mirecorderextender.core.Check.Status

enum class AiCapability { NOT_OBSERVED, AVAILABLE, UNAVAILABLE, TIMED_OUT, PERMISSION_REQUIRED }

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

    fun checkStructure(facts: RecorderFacts): Check = when {
        facts.packagePresent == null -> Check(Status.PENDING, "暂无法核实录音机安装状态")
        !facts.packagePresent -> Check(Status.UNSUPPORTED, "录音机未安装")
        facts.recorderEnabled == null -> Check(Status.PENDING, "暂无法核实录音机启用状态")
        !facts.recorderEnabled -> Check(Status.UNSUPPORTED, "录音机已停用")
        !facts.settingsVisibilityKnown -> Check(Status.PENDING, "暂无法核实 AI 录音纪要设置入口")
        !facts.settingsEntry.matches(MONITOR_PACKAGE, SETTINGS_ACTIVITY) ->
            Check(Status.UNSUPPORTED, "AI 录音纪要设置入口缺失、停用或发生变化")
        !facts.service.matches(RECORDER_PACKAGE, RECORD_SERVICE) || facts.service?.processName != RECORD_SERVICE_PROCESS ->
            Check(Status.UNSUPPORTED, "录音机 AIRecordService 缺失、停用或发生变化")
        !facts.provider.matches(RECORDER_PACKAGE) ->
            Check(Status.UNSUPPORTED, "录音机 AI Provider 缺失、停用或归属发生变化")
        else -> Check(Status.READY, "录音机组件及设置入口可用", ADAPTER_ID)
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

        val entry = querySettingsEntry { action, owner, activity, flags ->
            packages.queryIntentActivities(
                Intent(action).setClassName(owner, activity),
                PackageManager.ResolveInfoFlags.of(flags),
            ).singleOrNull()?.activityInfo?.toRecorderComponent()
        }
        val canInspectEntry = entry != null || context.canConfirmMissingPackage(MONITOR_PACKAGE) || queryInstalled {
            packages.getApplicationInfo(MONITOR_PACKAGE, PackageManager.ApplicationInfoFlags.of(0))
        } != null
        val service = queryInstalled {
            packages.getServiceInfo(ComponentName(RECORDER_PACKAGE, RECORD_SERVICE), PackageManager.ComponentInfoFlags.of(0))
        }
        val provider = packages.resolveContentProvider(AI_PROVIDER_AUTHORITY, PackageManager.ComponentInfoFlags.of(0))
        return facts.copy(
            settingsVisibilityKnown = canInspectEntry,
            settingsEntry = entry,
            service = service?.toRecorderComponent(),
            provider = provider?.toRecorderComponent(),
        )
    }

    // 保持与录音机的入口检查一致，使用显式组件和零查询标志。
    internal fun querySettingsEntry(
        query: (action: String, owner: String, activity: String, flags: Long) -> RecorderComponent?,
    ): RecorderComponent? = query(SETTINGS_ACTION, MONITOR_PACKAGE, SETTINGS_ACTIVITY, 0L)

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
