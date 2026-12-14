package im.ixz.mirecorderextender.status

import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Process
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** 每组挂接独立排队。注册、采样和发送都不借用原就绪核验队列。 */
internal class HostObserver(
    private val role: HostRole,
    private val read: () -> HostEvidence?,
) : AutoCloseable {
    private val worker = CoroutineScope(Dispatchers.IO.limitedParallelism(1))
    private val attached = AtomicBoolean()
    @Volatile private var closed = false
    private var registration: Pair<ContentResolver, ContentObserver>? = null

    fun attach(context: Context) {
        if (closed || !attached.compareAndSet(false, true)) return
        worker.launch {
            if (closed) return@launch
            runCatching {
                check(StatusWire.roleFor(Process.myUid(), context.packageName) == role)
                val resolver = context.contentResolver
                val observer = Observer(context)
                resolver.registerContentObserver(Uri.parse(StatusWire.PARENT), true, observer)
                registration = resolver to observer
            }.onFailure { attached.set(false) }
        }
    }

    private inner class Observer(private val context: Context) : ContentObserver(null) {
        private val busy = AtomicBoolean()
        @Volatile private var nextAllowed = 0L

        override fun onChange(selfChange: Boolean, uri: Uri?) {
            runCatching {
                if (closed || selfChange) return
                val id = StatusWire.requestId(uri) ?: return
                val now = SystemClock.elapsedRealtime()
                if (now < nextAllowed || !busy.compareAndSet(false, true)) return
                nextAllowed = now + 250
                worker.launch {
                    try {
                        runCatching { report(context, id) }
                    } finally {
                        busy.set(false)
                    }
                }
            }
        }
    }

    private fun report(context: Context, id: String) {
        if (closed) return
        val provider = context.packageManager.resolveContentProvider(
            StatusWire.AUTHORITY, PackageManager.ComponentInfoFlags.of(0),
        ) ?: return
        if (!StatusWire.matches(provider)) return
        val evidence = read() ?: return
        if (closed) return
        val data = StatusWire.bundle(StatusReport(id, role, evidence))
        context.contentResolver.call(StatusWire.AUTHORITY, StatusWire.METHOD, null, data)
    }

    override fun close() {
        closed = true
        worker.launch {
            registration?.let { (resolver, observer) -> runCatching { resolver.unregisterContentObserver(observer) } }
            registration = null
        }
    }
}
