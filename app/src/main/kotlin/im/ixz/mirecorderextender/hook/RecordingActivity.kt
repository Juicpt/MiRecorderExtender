package im.ixz.mirecorderextender.hook

import android.content.Context
import android.media.AudioManager
import android.os.Binder
import android.os.Process

// 只在两个已核实的 UID 1000 宿主的后台线程调用。原机在更新录音状态的锁内发送广播。
// 仅做会话号排除，不收集客户端身份。任一同号、无效号或查询异常都保留原配对。
internal fun recordingsEnded(context: Context?, sessions: Set<Int>): Boolean = runCatching {
    if (Process.myUid() != Process.SYSTEM_UID || Binder.getCallingUid() != Process.SYSTEM_UID) return false
    val active = context?.getSystemService(AudioManager::class.java)?.activeRecordingConfigurations ?: return false
    sessionsAbsent(sessions, active.asSequence().map { it.clientAudioSessionId })
}.getOrDefault(false)

internal fun sessionsAbsent(sessions: Set<Int>, active: Sequence<Int>) =
    sessions.isNotEmpty() && sessions.all { it > 0 } && active.none { it <= 0 || it in sessions }
