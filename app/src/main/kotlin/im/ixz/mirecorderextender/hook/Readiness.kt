package im.ixz.mirecorderextender.hook

import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import im.ixz.mirecorderextender.BuildConfig
import im.ixz.mirecorderextender.config.encodeSnapshot
import im.ixz.mirecorderextender.core.Snapshot
import java.security.MessageDigest

internal data class ReadinessTag(
    val type: String,
    val build: String,
    val protocol: Int,
    val revision: Long,
    val digest: String,
) {
    fun acceptedBy(local: ReadinessTag?, enabled: Boolean, uid: Int, caller: String?, protected: Boolean) =
        enabled && protected && uid == Process.SYSTEM_UID && caller == "android" && this == local

    fun bundle() = Bundle().also {
        it.putString("type", type)
        it.putString("build", build)
        it.putInt("protocol", protocol)
        it.putLong("revision", revision)
        it.putString("digest", digest)
    }
}

internal inline fun <T> routeReadiness(method: String?, host: () -> T, probe: () -> T): T =
    if (method == Readiness.METHOD) probe() else host()

/** 只在后台或 Provider 回调使用，跨进程只传规范配置摘要，不传应用清单。 */
internal object Readiness {
    const val AUTHORITY = "com.miui.audiomonitor"
    const val METHOD = "im.ixz.mirecorderextender.receiverReady"
    const val PERMISSION = "miui.permission.ACCESS_AUDIOMONITOR"
    private const val PROTOCOL = 1 // state 3/1，pkg、sessionId、source 7，主用户
    private const val BINDER = "receiver"

    fun tag(snapshot: Snapshot): ReadinessTag? {
        if (!snapshot.valid() || snapshot.entries.isEmpty()) return null
        val build = "${BuildConfig.BUILD_TYPE}/${BuildConfig.VERSION_CODE}/${BuildConfig.RECEIVER_BUILD}"
        val digest = MessageDigest.getInstance("SHA-256").digest(encodeSnapshot(snapshot).toByteArray())
        return ReadinessTag(METHOD, build, PROTOCOL, snapshot.revision, digest.toHexString())
    }

    fun request(snapshot: Snapshot): Bundle = requireNotNull(tag(snapshot)).bundle()

    fun parse(bundle: Bundle): ReadinessTag = ReadinessTag(
        requireNotNull(bundle.getString("type")), requireNotNull(bundle.getString("build")),
        bundle.getInt("protocol"), bundle.getLong("revision"), requireNotNull(bundle.getString("digest")),
    )

    fun reply(tag: ReadinessTag, lifetime: IBinder) = tag.bundle().apply { putBinder(BINDER, lifetime) }

    fun proof(reply: Bundle?, snapshot: Snapshot): IBinder? = runCatching {
        if (reply != null && parse(reply) == tag(snapshot)) reply.getBinder(BINDER) else null
    }.getOrNull()

    fun matchesProvider(pm: PackageManager): Boolean = runCatching {
        val info = pm.resolveContentProvider(AUTHORITY, PackageManager.ComponentInfoFlags.of(0))
            ?: return false
        val permission = pm.getPermissionInfo(PERMISSION, 0)
        info.authority == AUTHORITY && info.packageName == AUTHORITY && info.processName == AUTHORITY &&
            info.name == "$AUTHORITY.voiprecord.VoipContentProvider" && info.exported && !info.multiprocess &&
            info.enabled && info.applicationInfo.enabled && info.applicationInfo.uid == Process.SYSTEM_UID &&
            info.readPermission == PERMISSION && info.writePermission == PERMISSION &&
            permission.packageName == AUTHORITY && permission.protection == PermissionInfo.PROTECTION_SIGNATURE &&
            permission.protectionFlags == PermissionInfo.PROTECTION_FLAG_PRIVILEGED &&
            pm.checkPermission(PERMISSION, "android") == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)
}
