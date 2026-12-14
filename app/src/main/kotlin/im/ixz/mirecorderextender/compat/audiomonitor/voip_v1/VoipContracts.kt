package im.ixz.mirecorderextender.compat.audiomonitor.voip_v1

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.Bundle
import android.os.Process
import im.ixz.mirecorderextender.hook.Readiness
import java.lang.reflect.Modifier

private const val HOST = Readiness.AUTHORITY
private const val ROOT = "$HOST.voiprecord"
private const val PERMISSION = "com.miui.permission.AUDIO_VOIP_RECORD_STATE_CHANGED_ACTION"

private fun Class<*>.method(
    name: String,
    result: Class<*>,
    vararg parameters: Class<*>,
    static: Boolean = false,
) = getDeclaredMethod(name, *parameters).apply {
    check(returnType == result && Modifier.isStatic(modifiers) == static && !Modifier.isAbstract(modifiers))
    isAccessible = true
}

/** 仅匹配实查到的接口形态。安装前一次解析，事件路径不查找方法。 */
internal class VoipContracts(loader: ClassLoader) {
    private val cloud = loader.loadClass("$ROOT.utils.CloudControlUtil")
    private val fragment = loader.loadClass("$ROOT.view.VoipRecordSettingsActivity2\$SettingsFragment")
    private val preference = loader.loadClass("androidx.preference.Preference")
    private val receiver = loader.loadClass("$ROOT.VoipRecordIntentReceiver")
    private val service = loader.loadClass("$ROOT.MiuiVoipRecorderService")
    private val manager = loader.loadClass("com.xiaomi.xms.ai.recorder.AIRecorderManager")
    private val singleton = manager.getDeclaredField("instance").apply {
        check(type == manager && Modifier.isStatic(modifiers))
    }
    private val capability = manager.getDeclaredField("isSupportAICapability").apply {
        check(type == Boolean::class.javaObjectType && !Modifier.isStatic(modifiers) && Modifier.isVolatile(modifiers))
        isAccessible = true
    }
    private val support = loader.loadClass("$HOST.utils.Utils")
        .method("isSupportAIRecorder", Boolean::class.java, Context::class.java, static = true)
    private val regionProperty = loader.loadClass("miuix.core.util.SystemProperties")
        .method("get", String::class.java, String::class.java, String::class.java, static = true)
    private val provider = loader.loadClass("$ROOT.VoipContentProvider")
    private val block = loader.loadClass("$ROOT.utils.BlockListHelper")
    private val blocker = block.getConstructor(Context::class.java)
    private val isBlocked = block.method("checkBlockList", Boolean::class.java, String::class.java)
    private val active = service.getDeclaredField("activePlayerPkgName").apply {
        check(type == String::class.java && Modifier.isStatic(modifiers))
    }
    private val systemPackages = loader.loadClass("android.media.AudioServiceInjector")
        .getDeclaredField("sVoipAppList").apply {
            check(type == HashMap::class.java && Modifier.isStatic(modifiers))
            isAccessible = true
        }
    private val enterprise = loader.loadClass("miui.enterprise.EnterpriseManagerStub")
        .getDeclaredField("ENTERPRISE_ACTIVATED").apply {
            check(type == Boolean::class.java && Modifier.isStatic(modifiers) && Modifier.isFinal(modifiers))
        }

    val lists = CloudFields(cloud)
    val initialize = cloud.method("initCloudData", Void.TYPE, Context::class.java, static = true)
    val refresh = fragment.method("refreshAppList", Void.TYPE)
    val change = fragment.method("onPreferenceChange", Boolean::class.java, preference, Any::class.java)
    val receive = receiver.method("onReceive", Void.TYPE, Context::class.java, Intent::class.java)
    val call = provider.method("call", Bundle::class.java, String::class.java, String::class.java, Bundle::class.java)
    val command = service.method("onStartCommand", Int::class.java, Intent::class.java, Int::class.java, Int::class.java)
    val allowed = service.method(
        "isRecordingAllowed", Boolean::class.java, String::class.java, Int::class.java, Int::class.java,
    )
    val destroy = service.method("onDestroy", Void.TYPE)
    val key = preference.getMethod("getKey").apply { check(returnType == String::class.java) }
    val resumed = fragment.getMethod("isResumed").apply { check(returnType == Boolean::class.java) }
    val context = fragment.getDeclaredField("mContext").apply {
        check(type == Context::class.java && !Modifier.isStatic(modifiers))
        isAccessible = true
    }

    fun region() = regionProperty.invoke(null, "ro.miui.region", "") as String
    fun aiCapability() = capability.get(singleton.get(null)) as Boolean?

    // 只从音频组件后台发起原生能力读取。返回 false 也可能是超时，必须复核可空缓存。
    fun confirmProtocol(context: Context) {
        if (region() != "CN" || aiCapability() != null) return
        support.invoke(null, context)
        checkNotNull(aiCapability())
    }

    fun blocked(context: Context, pkg: String) = isBlocked.invoke(blocker.newInstance(context), pkg) as Boolean
    fun activePackage() = active.get(null) as String
    fun enterpriseActive() = enterprise.getBoolean(null)
    fun supportedPackages(): Set<String> {
        val table = systemPackages.get(null) as Map<*, *>
        check(table.isNotEmpty() && table.values.all { it is Int })
        return table.keys.map { it as String }.toSet()
    }

    fun protectedComponents(pm: PackageManager): Boolean {
        val flags = PackageManager.ComponentInfoFlags.of(0)
        val receiverInfo = pm.getReceiverInfo(ComponentName(HOST, receiver.name), flags)
        val serviceInfo = pm.getServiceInfo(ComponentName(HOST, service.name), flags)
        val page = pm.getActivityInfo(ComponentName(HOST, "$ROOT.view.VoipRecordSettingsActivity2"), flags)
        val permission = pm.getPermissionInfo(PERMISSION, 0)
        return listOf(receiverInfo, serviceInfo, page).all {
            it.packageName == HOST && it.processName == HOST && it.enabled && it.applicationInfo.uid == Process.SYSTEM_UID
        } && !serviceInfo.exported && !page.exported && receiverInfo.exported &&
            receiverInfo.permission == PERMISSION && permission.packageName == HOST &&
            permission.protection == PermissionInfo.PROTECTION_SIGNATURE && permission.protectionFlags == 0 &&
            pm.checkPermission(PERMISSION, "android") == PackageManager.PERMISSION_GRANTED &&
            pm.checkPermission(PERMISSION, HOST) == PackageManager.PERMISSION_GRANTED && Readiness.matchesProvider(pm)
    }
}
