package im.ixz.mirecorderextender.compat

import android.os.Bundle
import android.os.Parcel
import android.os.ResultReceiver
import androidx.test.ext.junit.runners.AndroidJUnit4
import im.ixz.mirecorderextender.core.AppIdentity
import im.ixz.mirecorderextender.core.Snapshot
import im.ixz.mirecorderextender.hook.Readiness
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReadinessParcelTest {
    @Test fun platformBundleCarriesOnlyTheTagAndAWorkingRevocationHandle() {
        val app = AppIdentity("example.privatechat", 12345, 1, "a".repeat(64))
        val snapshot = Snapshot.EMPTY.add(app)
        val revoked = CountDownLatch(1)
        val parcel = Parcel.obtain()
        val request = try {
            parcel.writeBundle(Readiness.request(snapshot) { revoked.countDown() })
            parcel.setDataPosition(0)
            checkNotNull(parcel.readBundle(Bundle::class.java.classLoader))
        } finally {
            parcel.recycle()
        }
        assertEquals(Readiness.tag(snapshot), Readiness.parse(request))
        assertEquals(setOf("type", "build", "revision", "digest", "protocol", "invalidate"), request.keySet())
        for (key in listOf("type", "build", "digest")) {
            val field = checkNotNull(request.getString(key))
            assertFalse(field.contains(app.packageName))
            assertFalse(field.contains(snapshot.entries.single().token))
        }
        val callback = checkNotNull(Readiness.invalidation(request))
        assertEquals(ResultReceiver::class.java, callback.javaClass)
        callback.send(1, null)
        callback.send(0, Bundle())
        assertEquals(1L, revoked.count)
        callback.send(0, null)
        assertTrue(revoked.await(3, TimeUnit.SECONDS))
    }
}
