package im.ixz.mirecorderextender.compat

import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.CloudFields
import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.PassThrough
import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.frameworkPolicy
import im.ixz.mirecorderextender.core.NativeEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MonitorProjectionTest {
    private val fields = CloudFields(Sample::class.java)
    private val extra = NativeEntry("example.chat", "Chat", "extra", listOf("Meeting"))

    @Test fun coldReceiverLoadsVendorTakeoverBeforeCheckingExtensionConsent() {
        Sample.reset()
        Sample.sPakages = null
        var initializations = 0
        val vendor = fields.vendorPackages {
            initializations++
            Sample.reset()
        }
        assertEquals(1, initializations)
        assertEquals(PassThrough.NATIVE, frameworkPolicy(true, vendor?.contains("vendor.app"), true, false))
        assertEquals(PassThrough.IGNORE, frameworkPolicy(true, vendor?.contains("unlisted.app"), true, false))
        assertEquals(setOf("vendor.app"), fields.vendorPackages { error("initialized twice") })
    }

    @Test fun unresolvedVendorConfigurationIsDistinctFromConfirmedAbsence() {
        Sample.reset()
        Sample.sPakages = null
        assertEquals(null, fields.vendorPackages { })
        Sample.reset()
        assertEquals(false, fields.vendorPackages()?.contains("example.chat"))
    }

    @Test fun stickyCloudFlagNeverMakesOldExtensionNative() {
        Sample.reset()
        fields.merge(listOf(extra))
        assertEquals(listOf("vendor.app", "example.chat"), Sample.sPakages?.toList())
        assertEquals(setOf("vendor.app"), fields.vendorPackages())
        val published = Sample.sPakages
        fields.merge(listOf(extra))
        assertSame(published, Sample.sPakages)
        assertEquals(listOf("vendor.app", "example.chat"), Sample.sPakages?.toList())
        fields.merge(emptyList())
        assertEquals(listOf("vendor.app"), Sample.sPakages?.toList())
        assertEquals(listOf("Call"), Sample.sAvtivityList)
        assertEquals(listOf("vendor.app"), Sample.sVoipPkgList)
    }

    @Test fun hostRebuildingArraysTakesOwnershipEvenWithMatchingPackage() {
        Sample.reset()
        fields.merge(listOf(extra))
        Sample.sPakages = arrayOf("example.chat")
        Sample.sTitleName = arrayOf("新增支持")
        Sample.sTitleName_en = arrayOf("Supported")
        Sample.KAY_VOIP_APPS = arrayOf("native")
        Sample.sVoipPkgList.clear()
        Sample.sVoipPkgList.add("example.chat")
        Sample.sAvtivityList.clear()
        fields.merge(emptyList())
        assertEquals(setOf("example.chat"), fields.vendorPackages())
        assertEquals(listOf("新增支持"), Sample.sTitleName.toList())
        assertEquals(listOf("native"), Sample.KAY_VOIP_APPS.toList())
    }

    @Test fun damagedHostRowsAreNeverReplaced() {
        Sample.reset()
        Sample.sTitleName = emptyArray()
        val original = Sample.sPakages
        assertFalse(runCatching { fields.merge(listOf(extra)) }.isSuccess)
        assertSame(original, Sample.sPakages)
    }

    @Test fun vendorListAndFrameworkEligibilityRemainIndependent() {
        assertEquals(PassThrough.NATIVE, frameworkPolicy(true, true, true, false))
        assertEquals(PassThrough.NATIVE, frameworkPolicy(true, false, false, false))
        assertEquals(PassThrough.IGNORE, frameworkPolicy(true, false, true, false))
        assertEquals(PassThrough.IGNORE, frameworkPolicy(true, null, true, false))
        assertEquals(PassThrough.CHECK, frameworkPolicy(false, true, true, false))
        assertEquals(PassThrough.CHECK, frameworkPolicy(false, false, false, false))
        assertEquals(PassThrough.NATIVE, frameworkPolicy(false, false, true, true))
        assertTrue(runCatching { CloudFields(String::class.java) }.isFailure)
    }

    private object Sample {
        @JvmField var sPakages: Array<String>? = arrayOf("vendor.app")
        @JvmField var sTitleName = arrayOf("会议")
        @JvmField var sTitleName_en = arrayOf("Meet")
        @JvmField var KAY_VOIP_APPS = arrayOf("vendor")
        @JvmField var sVoipPkgList: MutableList<String> = mutableListOf("vendor.app")
        @JvmField var sAvtivityList: MutableList<String> = mutableListOf("Call")

        fun reset() {
            sPakages = arrayOf("vendor.app")
            sTitleName = arrayOf("会议")
            sTitleName_en = arrayOf("Meet")
            KAY_VOIP_APPS = arrayOf("vendor")
            sVoipPkgList = mutableListOf("vendor.app")
            sAvtivityList = mutableListOf("Call")
        }
    }
}
