package im.ixz.mirecorderextender.core

data class NativeEntry(
    val packageName: String,
    val title: String,
    val key: String,
    val activities: List<String> = emptyList(),
)

data class NativeList(
    val packages: List<String>,
    val titles: List<String>,
    val titlesEn: List<String>,
    val keys: List<String>,
    val voipPackages: List<String>,
    val activities: List<String>,
)

fun NativeList.valid(): Boolean {
    val columns = listOf(packages, titles, titlesEn, keys)
    return packages.isNotEmpty() && voipPackages == packages &&
        columns.all { it.size == packages.size && it.none(String::isBlank) } &&
        packages.distinct().size == packages.size && keys.distinct().size == keys.size
}

fun mergeNative(base: NativeList, additions: List<NativeEntry>): NativeList {
    if (!base.valid()) return base
    val names = base.packages.toMutableSet()
    val keys = base.keys.toMutableSet()
    val accepted = additions.filter {
        it.packageName.isNotBlank() && it.title.isNotBlank() && it.key.isNotBlank() &&
            it.key !in keys && names.add(it.packageName) && keys.add(it.key)
    }
    if (accepted.isEmpty()) return base
    val packages = base.packages + accepted.map { it.packageName }
    val titles = accepted.map { it.title }
    val screens = accepted.flatMap { it.activities }.distinct().filterNot { it in base.activities }
    return NativeList(
        packages, base.titles + titles, base.titlesEn + titles,
        base.keys + accepted.map { it.key }, packages, base.activities + screens,
    )
}
