package im.ixz.mirecorderextender.compat

import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.CloudFields
import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.InstalledRow
import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.MonitorGeneration
import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.MonitorListPublication
import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.MonitorListSnapshot
import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.Verified
import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.peekAudio
import im.ixz.mirecorderextender.compat.audiomonitor.voip_v1.prepareVerifiedList
import im.ixz.mirecorderextender.core.AppIdentity
import im.ixz.mirecorderextender.core.NativeEntry
import im.ixz.mirecorderextender.core.Snapshot
import im.ixz.mirecorderextender.status.HostState
import im.ixz.mirecorderextender.status.Mask
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoPreparationTest {
    private val publication = MonitorListPublication()
    private val identity = AppIdentity("example.chat", 12345, 1, "a".repeat(64))
    private val selection = Snapshot.EMPTY.add(identity)
    private val candidate = selection.entries.single()
    private val entry = NativeEntry(identity.packageName, identity.packageName, candidate.token)
    private val row = InstalledRow(candidate, entry, 1)
    private val verified = Verified(selection, mapOf(entry.packageName to row))
    private val prepared = MonitorListSnapshot(verified, listOf(row), emptySet(), emptySet())
    private val generation = MonitorGeneration()
    private var current = verified
    private var calls = 0

    private fun attempt(
        eligible: Boolean = true,
        initialized: Boolean = false,
        target: MonitorListPublication = publication,
        prepare: () -> Boolean = {
            target.publish(target.invalidate(), prepared)
            target.snapshot === prepared
        },
    ) = target.prepareOnce({ eligible }, { initialized }) {
        calls++
        prepare()
    }

    @Test fun coldOnce() {
        assertEquals(true, attempt())
        assertSame(prepared, publication.snapshot)
        assertNull(attempt())
        assertEquals(1, calls)
    }

    @Test fun skippedThenEligible() {
        assertNull(attempt(eligible = false))
        assertNull(attempt(initialized = true))
        assertEquals(0, calls)
        assertEquals(true, attempt())
        assertEquals(1, calls)
    }

    @Test fun failedPreconditionsLeaveTheFirstAttemptAvailable() {
        fun prepare(): Boolean {
            calls++
            return true
        }
        assertNull(publication.prepareOnce({ error("读取资格失败") }, { false }, ::prepare))
        assertNull(publication.prepareOnce({ true }, { error("读取原生字段失败") }, ::prepare))
        assertEquals(0, calls)
        assertEquals(true, attempt())
    }

    @Test fun nativeInFlight() {
        publication.initialize({ assertNull(attempt()) }, {})
        assertEquals(0, calls)
        assertEquals(true, attempt())
    }

    @Test fun reentrant() {
        assertEquals(true, attempt {
            assertNull(attempt { error("重复回调") })
            publication.initialize({ Unit }) {
                publication.publish(publication.invalidate(), prepared)
            }
            publication.snapshot === prepared
        })
        assertNull(attempt())
        assertEquals(1, calls)
    }

    @Test fun failedThenNativeRecovery() {
        assertEquals(false, attempt { error("故障") })
        assertNull(publication.snapshot)
        assertNull(attempt())
        publication.initialize({ Unit }) {
            publication.publish(publication.invalidate(), prepared)
        }
        assertSame(prepared, publication.snapshot)
        assertEquals(1, calls)
    }

    @Test fun freshProcess() {
        assertEquals(true, attempt())
        val fresh = MonitorListPublication()
        assertEquals(true, attempt(target = fresh))
        assertSame(prepared, fresh.snapshot)
        assertEquals(2, calls)
    }

    @Test fun nativeInitializationCanPublishWhilePreparationRuns() {
        val native = MonitorListSnapshot(verified, emptyList(), emptySet(), emptySet())
        var completedDuringPreparation = false
        assertEquals(false, attempt {
            val previous = publication.invalidate()
            val initialize = FutureTask {
                publication.initialize({ Unit }) {
                    publication.publish(publication.invalidate(), native)
                }
            }
            thread(isDaemon = true) { initialize.run() }
            initialize.get(5, TimeUnit.SECONDS)
            completedDuringPreparation = true
            publication.publish(previous, prepared)
            publication.snapshot === prepared
        })
        assertEquals(true, completedDuringPreparation)
        assertSame(native, publication.snapshot)
        assertNull(attempt())
    }

    private fun arm() {
        generation.publish(selection)
        assertTrue(generation.arm(selection))
    }

    private fun peek() = peekAudio({ selection }, { current }, generation) { publication.snapshot }

    private fun publish(list: MonitorListSnapshot = prepared) {
        publication.initialize({ Unit }) { publication.publish(publication.invalidate(), list) }
    }

    private fun runPreparation(
        rows: Verified = current,
        initialize: () -> Unit = { publish() },
    ) = prepareVerifiedList(rows, { current }, generation, publication, { false }) {
        calls++
        initialize()
    }

    @Test fun waitingForAck() {
        generation.publish(selection)
        assertNull(runPreparation())
        assertEquals(HostState.NOT_READY, peek()?.state)
        assertTrue(generation.arm(selection))
        assertEquals(true, runPreparation())
        assertEquals(1, calls)
    }

    @Test fun emptyRows() {
        arm()
        current = Verified(selection, emptyMap())
        assertNull(runPreparation())
        assertEquals(HostState.NOT_READY, peek()?.state)
        current = verified
        assertEquals(true, runPreparation())
        assertEquals(1, calls)
    }

    @Test fun staleVerified() {
        arm()
        assertNull(runPreparation(verified.copy()))
        assertEquals(true, runPreparation())
        assertEquals(1, calls)
    }

    @Test fun revoked() {
        arm()
        generation.revoke()
        assertNull(runPreparation())
        assertEquals(HostState.NOT_READY, peek()?.state)
        arm()
        assertEquals(true, runPreparation())
        assertEquals(1, calls)
    }

    @Test fun readOnlyPeek() {
        arm()
        repeat(2) {
            assertEquals(HostState.LIST_UNKNOWN, peek()?.state)
            assertEquals(Mask.EMPTY, peek()?.mask)
        }
        assertEquals(0, calls)
        assertEquals(true, runPreparation())
    }

    @Test fun firstHandshakePrepares() {
        arm()
        assertEquals(true, runPreparation {
            publication.invokeAutomatic({ publication.publish(publication.invalidate(), prepared) }) {
                publication.initialize({ Unit }) { generation.revoke() }
            }
        })
        assertEquals(HostState.READY, peek()?.state)
        assertEquals(Mask(1, 0), peek()?.mask)
        arm()
        assertNull(runPreparation())
        assertEquals(1, calls)
    }

    @Test fun failedListStillUnknown() {
        arm()
        assertEquals(false, runPreparation { })
        assertEquals(HostState.LIST_UNKNOWN, peek()?.state)
        assertNull(runPreparation())
        assertEquals(1, calls)
        publish()
        assertEquals(Mask(1, 0), peek()?.mask)
    }

    @Test fun differentPublicationCannotConfirmPreparation() {
        arm()
        assertEquals(false, runPreparation {
            publish(MonitorListSnapshot(verified.copy(), listOf(row), emptySet(), emptySet()))
        })
        assertEquals(HostState.LIST_UNKNOWN, peek()?.state)
    }

    @Test fun replacedDuringInitialization() {
        arm()
        assertEquals(false, runPreparation {
            publish()
            current = verified.copy()
        })
        assertEquals(HostState.LIST_UNKNOWN, peek()?.state)
    }

    @Test fun revokedDuringInitialization() {
        arm()
        assertEquals(false, runPreparation {
            publish()
            generation.revoke()
        })
        assertEquals(HostState.NOT_READY, peek()?.state)
    }

    @Test fun nativeTakeover() {
        arm()
        assertEquals(true, runPreparation {
            publish(MonitorListSnapshot(verified, listOf(row), emptySet(), setOf(entry.packageName)))
        })
        assertEquals(HostState.READY, peek()?.state)
        assertEquals(Mask.EMPTY, peek()?.mask)
    }

    private val fields = CloudFields(PartialHost::class.java)
    private var merges = 0
    private var nativeRefreshes = 0

    private fun merge(vendor: Set<String>) {
        merges++
        fields.merge(listOf(entry))
        publication.publish(publication.invalidate(), MonitorListSnapshot(current, listOf(row), emptySet(), vendor))
    }

    private fun nativeRefresh() {
        nativeRefreshes++
        runCatching { merge(checkNotNull(fields.vendorPackages())) }.onFailure { generation.revoke() }
    }

    private fun partialPreparation() {
        arm()
        PartialHost.reset()
        var automaticMerges = 0
        fun automaticMerge() {
            automaticMerges++
            merge(checkNotNull(fields.vendorPackages()))
        }
        assertEquals(false, runPreparation {
            fields.vendorPackages(selection, automatic = true) {
                publication.invokeAutomatic(::automaticMerge) {
                    publication.initialize({ PartialHost.sPakages = arrayOf("vendor.app") }, ::nativeRefresh)
                }
            }
        })
        assertEquals(0, nativeRefreshes)
        assertEquals(1, automaticMerges)
        assertEquals(HostState.LIST_UNKNOWN, peek()?.state)
        assertEquals(Mask.EMPTY, peek()?.mask)
    }

    @Test fun repeatedHandshakeBeforeHostRepairRetainsCredentialsAndUnknownList() {
        partialPreparation()
        assertTrue(generation.arm(selection))
        current = verified.copy()
        runCatching {
            publication.invalidate()
            fields.vendorPackages(current.snapshot)?.let(::merge)
            runPreparation()
        }.onFailure { generation.revoke() }
        assertEquals(HostState.LIST_UNKNOWN, peek()?.state)
        assertEquals(Mask.EMPTY, peek()?.mask)
        assertEquals(1, calls)
        assertEquals(0, merges)
        assertNull(readForStart())
        assertEquals(HostState.LIST_UNKNOWN, peek()?.state)
        PartialHost.sTitleName = arrayOf("会议")
        assertEquals(setOf("vendor.app"), readForStart())
        assertSame(current, publication.snapshot?.verified)
        assertEquals(Mask(1, 0), peek()?.mask)
    }

    private fun readForStart(): Set<String>? = runCatching {
        val vendor = fields.vendorPackages(current.snapshot) { error("不重复初始化") }
        if (vendor != null) publication.recoverOnDemand { merge(vendor) }
        vendor
    }.onFailure { generation.revoke() }.getOrNull()

    @Test fun firstStartBeforeRepairRejectsExtensionAndLeavesRecoveryForNextStart() {
        partialPreparation()
        assertNull(readForStart())
        assertEquals(HostState.LIST_UNKNOWN, peek()?.state)
        assertEquals(Mask.EMPTY, peek()?.mask)
        assertEquals(0, merges)
        PartialHost.sTitleName = arrayOf("会议")
        assertEquals(setOf("vendor.app"), readForStart())
        assertEquals(Mask(1, 0), peek()?.mask)
        assertEquals(setOf("vendor.app"), readForStart())
        assertEquals(1, merges)
        assertEquals(1, calls)
    }

    @Test fun independentNativeRefreshAfterPartialPreparationStillRevokes() {
        partialPreparation()
        publication.initialize({ Unit }, ::nativeRefresh)
        assertEquals(1, nativeRefreshes)
        assertEquals(HostState.NOT_READY, peek()?.state)
    }

    @Test fun differentSelectionCannotReuseIncompleteList() {
        partialPreparation()
        val replacement = selection.copy()
        assertTrue(runCatching { fields.vendorPackages(replacement) }.isFailure)
    }

    @Test fun unrelatedDamagedArrayAfterPartialPreparationStillRevokes() {
        partialPreparation()
        PartialHost.sPakages = arrayOf("other.app")
        assertNull(readForStart())
        assertEquals(HostState.NOT_READY, peek()?.state)
    }

    @Test fun automaticMergeCannotHideNestedNativeFailureOrRestoreRevokedCredentials() {
        arm()
        var merges = 0
        assertEquals(false, runPreparation {
            publication.invokeAutomatic({ merges++ }) {
                publication.initialize({
                    publication.initialize({ Unit }) { generation.revoke() }
                }) { error("不应调度原生复查") }
            }
        })
        assertEquals(1, merges)
        assertEquals(HostState.NOT_READY, peek()?.state)
    }

    @Test fun automaticCallbackDoesNotCaptureAnotherThreadOrLaterNativeInitialization() {
        arm()
        var nativeRefreshes = 0
        assertEquals(false, runPreparation {
            publication.invokeAutomatic({ generation.revoke() }) {
                val native = FutureTask {
                    publication.initialize({ Unit }) { nativeRefreshes++ }
                }
                thread(isDaemon = true) { native.run() }
                native.get(5, TimeUnit.SECONDS)
                error("反射调用失败，未进入挂接回调")
            }
        })
        publication.initialize({ Unit }) {
            nativeRefreshes++
            publication.publish(publication.invalidate(), prepared)
        }
        assertEquals(2, nativeRefreshes)
        assertEquals(Mask(1, 0), peek()?.mask)
        publication.invalidate()
        publication.recoverOnDemand { generation.revoke() }
        assertEquals(HostState.LIST_UNKNOWN, peek()?.state)
    }

    private object PartialHost {
        @JvmField var sPakages: Array<String>? = null
        @JvmField var sTitleName: Array<String>? = null
        @JvmField var sTitleName_en = arrayOf("Meet")
        @JvmField var KAY_VOIP_APPS = arrayOf("vendor")
        @JvmField var sVoipPkgList = mutableListOf("vendor.app")
        @JvmField var sAvtivityList = mutableListOf("Call")

        fun reset() {
            sPakages = null
            sTitleName = null
            sTitleName_en = arrayOf("Meet")
            KAY_VOIP_APPS = arrayOf("vendor")
            sVoipPkgList = mutableListOf("vendor.app")
            sAvtivityList = mutableListOf("Call")
        }
    }
}
