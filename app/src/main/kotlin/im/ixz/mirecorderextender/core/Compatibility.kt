package im.ixz.mirecorderextender.core

data class Check(
    val status: Status,
    val reason: String,
    val adapterId: String? = null,
) {
    enum class Status { READY, PENDING, UNSUPPORTED }

    val isReady: Boolean
        get() = status == Status.READY
}

fun selectUnique(matches: List<String>): Check = when (matches.size) {
    0 -> Check(Check.Status.UNSUPPORTED, "未找到匹配的适配")
    1 -> Check(Check.Status.READY, "接口匹配", matches.single())
    else -> Check(Check.Status.UNSUPPORTED, "匹配到多套适配，无法确定使用哪一套")
}
