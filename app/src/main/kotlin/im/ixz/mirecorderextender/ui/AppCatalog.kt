package im.ixz.mirecorderextender.ui

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.os.UserHandle
import android.provider.Settings
import im.ixz.mirecorderextender.compat.framework.hyperos4.FrameworkProfile
import im.ixz.mirecorderextender.compat.recorder.RecorderFacts
import im.ixz.mirecorderextender.compat.recorder.RecorderIssue
import im.ixz.mirecorderextender.compat.recorder.RecorderProbe
import im.ixz.mirecorderextender.config.installedIdentity
import im.ixz.mirecorderextender.core.AppIdentity
import im.ixz.mirecorderextender.core.Candidate
import im.ixz.mirecorderextender.core.Check
import im.ixz.mirecorderextender.core.Snapshot
import java.text.Collator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray

data class AppRow(
    val label: String,
    val packageName: String,
    val identity: AppIdentity? = null,
    val installed: Boolean = true,
    val enabled: Boolean = true,
    val system: Boolean = false,
    val native: Boolean = false,
) {
    val eligible get() = installed && enabled && !system && !native &&
        packageName != "im.ixz.mirecorderextender"
}

enum class AppStatus { MISSING, DISABLED, SYSTEM, NATIVE, REINSTALLED, UNVERIFIED, PENDING }

data class SelectedApp(val candidate: Candidate, val row: AppRow, val status: AppStatus)

data class Catalog(
    val rows: List<AppRow>,
    val primaryUser: Boolean = true,
    val visible: Boolean = true,
    val nativeVisible: Boolean = false,
    val structure: Check? = null,
    val ai: Check? = null,
    val recorderIssue: RecorderIssue? = RecorderIssue.UNKNOWN,
    val knownBuild: Boolean? = null,
) {
    private val byPackage = rows.associateBy { it.packageName }

    fun selected(snapshot: Snapshot): List<SelectedApp> = snapshot.entries.map { entry ->
        val name = entry.identity.packageName
        val app = byPackage[name]
        val status = when {
            !visible -> AppStatus.UNVERIFIED
            app == null || !app.installed -> AppStatus.MISSING
            !app.enabled -> AppStatus.DISABLED
            app.native -> AppStatus.NATIVE
            app.system -> AppStatus.SYSTEM
            app.identity == null -> AppStatus.UNVERIFIED
            app.identity != entry.identity -> AppStatus.REINSTALLED
            else -> AppStatus.PENDING
        }
        SelectedApp(entry, app ?: AppRow(name, name, installed = false), status)
    }
}

object AppCatalog {
    fun filter(rows: List<AppRow>, query: String): List<AppRow> {
        val text = query.trim()
        return rows.filter {
            it.eligible && (it.label.contains(text, true) || it.packageName.contains(text, true))
        }.distinctBy { it.packageName }
    }

    // 只读厂商当前配置。空值、不可见或无法识别时，地区预置名单只能由原生组件核实。
    internal data class NativeList(val known: Set<String>, val complete: Boolean)

    internal fun nativeList(value: String?): NativeList {
        val rows = runCatching { Json.parseToJsonElement(value.orEmpty()).jsonArray }.getOrNull()
            ?: return NativeList(emptySet(), false)
        val keys = listOf("PkgName", "TitleName", "TitleName_en", "KAY_VOIP_APPS", "AvtivityList")
        val names = rows.mapNotNull { element ->
            val item = element as? JsonObject ?: return@mapNotNull null
            if (!item.keys.containsAll(keys)) return@mapNotNull null
            (item["PkgName"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
        }
        return NativeList(names.toSet(), names.isNotEmpty() && names.size == rows.size)
    }

    internal fun nativePackages(value: String?) = nativeList(value).takeIf { it.complete }?.known

    private fun nativeList(context: Context) = nativeList(
        runCatching { Settings.Global.getString(context.contentResolver, "voiprecord") }.getOrNull(),
    )

    fun verify(context: Context, identity: AppIdentity): Boolean =
        identity.packageName !in nativeList(context).known &&
            installedIdentity(context.packageManager, identity.packageName) == identity

    fun read(context: Context): Catalog {
        if (Process.myUserHandle() != UserHandle.getUserHandleForUid(0)) {
            return Catalog(emptyList(), primaryUser = false, visible = false)
        }
        val facts = runCatching { RecorderProbe.inspect(context) }.getOrDefault(RecorderFacts(null))
        val native = nativeList(context)
        val packages = context.packageManager
        val apps = runCatching {
            check(context.checkSelfPermission(Manifest.permission.QUERY_ALL_PACKAGES) == PackageManager.PERMISSION_GRANTED)
            // 不依赖 LAUNCHER Intent，没有桌面入口的应用也必须可选。
            val flags = PackageManager.ApplicationInfoFlags.of(PackageManager.MATCH_DISABLED_COMPONENTS.toLong())
            val systemFlags = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
            val collator = Collator.getInstance()
            packages.getInstalledApplications(flags).map { app ->
                val name = app.packageName
                val row = AppRow(
                    label = name,
                    packageName = name,
                    installed = app.flags and ApplicationInfo.FLAG_INSTALLED != 0,
                    enabled = app.enabled,
                    system = app.flags and systemFlags != 0,
                    native = name in native.known,
                )
                if (row.system) row else row.copy(
                    label = runCatching { app.loadLabel(packages).toString().trim().ifEmpty { name } }
                        .getOrDefault(name),
                    identity = if (row.eligible) installedIdentity(packages, name) else null,
                )
            }.sortedWith(compareBy(collator) { it.label })
        }.getOrNull()
        return Catalog(
            rows = apps.orEmpty(),
            visible = apps != null,
            nativeVisible = native.complete,
            recorderIssue = RecorderProbe.issue(facts),
            knownBuild = FrameworkProfile.knownBuild(Build.DEVICE, Build.VERSION.INCREMENTAL, Build.VERSION.SDK_INT),
            structure = RecorderProbe.checkStructure(facts),
            ai = RecorderProbe.check(facts),
        )
    }
}
