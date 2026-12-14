package im.ixz.mirecorderextender.compat.audiomonitor.voip_v1

import im.ixz.mirecorderextender.core.NativeEntry
import im.ixz.mirecorderextender.core.NativeList
import im.ixz.mirecorderextender.core.mergeNative
import im.ixz.mirecorderextender.core.valid
import java.lang.reflect.Modifier

internal class CloudFields(owner: Class<*>) {
    private val fields = listOf(
        "sPakages", "sTitleName", "sTitleName_en", "KAY_VOIP_APPS", "sVoipPkgList", "sAvtivityList",
    ).mapIndexed { i, name ->
        owner.getDeclaredField(name).apply {
            check(Modifier.isStatic(modifiers) && !Modifier.isFinal(modifiers))
            check(type == if (i < 4) Array<String>::class.java else List::class.java)
            isAccessible = true
        }
    }

    // mflag 已置位时初始化可能直接沿用旧数组。真正的云刷新则会换掉四个数组。
    private data class Publication(val packages: Any, val original: NativeList, val merged: NativeList)
    private var last: Publication? = null

    fun initialized(): Boolean = fields.first().get(null) != null

    fun vendorPackages(initialize: () -> Unit = {}): Set<String>? {
        if (!initialized()) initialize()
        return if (initialized()) original(readFields()).packages.toSet() else null
    }

    private fun readFields() = fields.map { checkNotNull(it.get(null)) }

    private fun original(values: List<Any>): NativeList {
        fun arrayAt(index: Int) = (values[index] as Array<*>).map { it as String }
        fun listAt(index: Int) = (values[index] as List<*>).map { it as String }
        val current = NativeList(arrayAt(0), arrayAt(1), arrayAt(2), arrayAt(3), listAt(4), listAt(5))
        check(current.valid())
        val previous = last ?: return current
        if (previous.packages !== values.first()) return current
        check(previous.merged == current)
        return previous.original
    }

    fun merge(additions: List<NativeEntry>): NativeList {
        val before = readFields()
        val base = original(before)
        val next = mergeNative(base, additions)
        check(next.valid())
        if (before.first() === last?.packages && next == last?.merged) return next
        if (next === base && before.first() !== last?.packages) {
            last = null
            return next
        }
        val after = listOf(
            next.packages.toTypedArray(), next.titles.toTypedArray(), next.titlesEn.toTypedArray(),
            next.keys.toTypedArray(), ArrayList(next.voipPackages), ArrayList(next.activities),
        )
        try {
            fields.forEachIndexed { index, field -> field.set(null, after[index]) }
            last = Publication(after.first(), base, next)
            return next
        } catch (failure: Throwable) {
            fields.forEachIndexed { index, field -> runCatching { field.set(null, before[index]) } }
            throw failure
        }
    }
}
