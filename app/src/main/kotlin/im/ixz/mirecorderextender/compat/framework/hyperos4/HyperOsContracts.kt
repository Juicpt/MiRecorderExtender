package im.ixz.mirecorderextender.compat.framework.hyperos4

import java.lang.reflect.Modifier

private fun Class<*>.hostMethod(name: String, result: Class<*>, vararg args: Class<*>) =
    getDeclaredMethod(name, *args).apply {
        check(returnType == result && Modifier.isPublic(modifiers) && Modifier.isStatic(modifiers))
    }

private fun Class<*>.constant(name: String, expected: Class<*>) = getDeclaredField(name).apply {
    check(type == expected && Modifier.isStatic(modifiers) && Modifier.isFinal(modifiers))
    isAccessible = true
}

private fun Class<*>.table(name: String): Map<*, *> {
    val field = getDeclaredField(name)
    check(field.type == HashMap::class.java && Modifier.isStatic(field.modifiers))
    field.isAccessible = true
    val entries = field.get(null) as Map<*, *>
    check(entries.isNotEmpty() && entries.all { it.key is String && it.value is Int })
    return entries
}

internal class HyperOsContracts(
    private val injector: Class<*>,
    recording: Class<*>,
    enterprise: Class<*>,
) {
    val broadcast = injector.hostMethod("broadcastRecorderState", Void.TYPE, Int::class.java, recording)
    val support = injector.hostMethod("supportVoipMode", Boolean::class.java, String::class.java)
    private val client = ClientGetters(recording)
    private val enterpriseActive = enterprise.constant("ENTERPRISE_ACTIVATED", Boolean::class.java).getBoolean(null)
    private val ordinary = injector.table("sVoipAppList")
    private val karaoke = injector.table("sAppList")

    init {
        injector.hostMethod("supportKaraokeMode", Boolean::class.java, String::class.java)
    }

    fun profile(device: String, incremental: String, sdk: Int) = FrameworkProfile(
        device, incremental, sdk,
        injector.constant("VOIP_ACTION", String::class.java).get(null) as String,
        injector.constant("RECEIVER_PERMISSION_VOIP", String::class.java).get(null) as String,
    )

    fun packageName(recording: Any): String? = client.packageName(recording)
    fun uid(recording: Any): Int = client.uid(recording)
    fun ordinaryMiss(name: String) = !enterpriseActive && name !in ordinary && name !in karaoke
}
