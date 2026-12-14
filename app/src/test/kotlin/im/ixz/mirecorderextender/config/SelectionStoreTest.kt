package im.ixz.mirecorderextender.config

import android.content.SharedPreferences
import im.ixz.mirecorderextender.core.AppIdentity
import im.ixz.mirecorderextender.core.Candidate
import im.ixz.mirecorderextender.core.Snapshot
import java.lang.reflect.Proxy
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectionStoreTest {
    private val app = AppIdentity("org.example.meeting", 10123, 123L, "a".repeat(64))
    private val first = Candidate(app, "d56140e6-229a-41b5-9239-6f592989ef36")
    private val confirmed = Snapshot(1, listOf(first))
    private val removed = Snapshot(2, emptyList())

    @Test fun failedCommitKeepsLastConfirmed() {
        var cache: String? = null
        val store = SelectionStore { value ->
            // libxposed updates its cache before the IPC can fail.
            val previous = cache
            cache = value
            previous == null || previous == value
        }
        assertEquals(confirmed, store.save(confirmed).getOrThrow())
        assertTrue(store.save(removed).isFailure)
        assertEquals(confirmed, store.current())
        assertFalse(store.accept(Snapshot.EMPTY))
        assertEquals(confirmed, store.current())
        assertTrue(store.save(removed).isFailure)
        assertEquals(confirmed, store.current())
    }

    @Test fun staleUpdateIgnored() {
        val system = SelectionStore()
        val audio = SelectionStore()
        listOf(system, audio).forEach { assertTrue(it.accept(confirmed)) }
        assertTrue(system.accept(removed))
        assertEquals(confirmed, audio.current())
        assertTrue(audio.accept(removed))
        val readded = removed.add(app)
        listOf(audio, system).forEach {
            assertFalse(it.accept(confirmed))
            assertFalse(it.accept(removed))
            assertEquals(removed, it.current())
            assertTrue(it.accept(readded))
            assertFalse(it.accept(confirmed))
            assertEquals(readded, it.current())
        }
    }

    @Test fun newInstallRequiresNewOptIn() {
        val reinstall = app.copy(firstInstallTime = 456L)
        assertNull(confirmed.find(reinstall))
        assertNull(confirmed.find(app.copy(uid = 10124)))
        assertNull(confirmed.find(app.copy(signer = "b".repeat(64))))
        assertEquals(first, confirmed.find(app))
        val deleted = confirmed.remove(first)
        assertEquals(removed, deleted)
        val readded = deleted.add(app)
        assertNotEquals(first.token, readded.entries.single().token)
        assertNotEquals(first.token, deleted.add(reinstall).entries.single().token)
        assertThrows(IllegalArgumentException::class.java) { readded.remove(first) }
        assertThrows(IllegalArgumentException::class.java) { confirmed.add(app) }
    }

    @Test fun unsupportedSchemaDisablesNewSessions() {
        val reader = SelectionStore()
        assertTrue(reader.accept(confirmed))
        val future = encodeSnapshot(removed).replace("\"schema\":1", "\"schema\":2")
        assertFalse(reader.load(future))
        assertTrue(reader.current().entries.isEmpty())
        assertFalse(reader.accept(confirmed))
        assertTrue(reader.current().entries.isEmpty())
        assertFalse(reader.accept(removed.add(app)))
        assertFalse(reader.load(encodeSnapshot(removed.add(app))))
        assertTrue(reader.current().entries.isEmpty())
    }

    @Test fun corruptedNewerRevisionRejectsLateAndEqualReplaysUntilNextRevision() {
        val second = confirmed.copy(revision = 2)
        val third = removed.add(app.copy(packageName = "org.example.other"))
        val fourth = third.add(app)
        val encoded = encodeSnapshot(third)
        listOf(
            encoded.replace("10123", "110123"),
            encoded.replace("10123", "\"bad\""),
            encoded.replace("\"token\"", "\"wrongField\""),
        ).forEach { broken ->
            val reader = SelectionStore()
            assertTrue(reader.load(encodeSnapshot(confirmed)))
            assertFalse(reader.load(broken))
            assertTrue(reader.current().entries.isEmpty())
            assertFalse(reader.load(encodeSnapshot(second)))
            assertFalse(reader.load(encoded))
            assertTrue(reader.current().entries.isEmpty())
            assertTrue(reader.load(encodeSnapshot(fourth)))
            assertEquals(fourth, reader.current())
        }
    }

    @Test fun damagedOlderValueDisablesCurrentSelection() {
        checkOlderDamage { load(encodeSnapshot(it)) }
    }

    @Test fun invalidOlderTypedSnapshotDisablesCurrentSelection() {
        checkOlderDamage { accept(it) }
    }

    private fun checkOlderDamage(read: SelectionStore.(Snapshot) -> Boolean) {
        val reader = SelectionStore()
        val third = removed.add(app)
        val fourth = third.copy(revision = 4)
        assertTrue(reader.read(third))
        assertFalse(reader.read(removed))
        assertEquals(third, reader.current())
        assertFalse(reader.read(Snapshot(2, listOf(first.copy(token = "")))))
        assertEquals(Snapshot.EMPTY, reader.current())
        assertFalse(reader.read(third))
        assertTrue(reader.current().entries.isEmpty())
        assertTrue(reader.read(fourth))
        assertEquals(fourth, reader.current())
    }

    @Test fun invalidTypedSnapshotAlsoRejectsEarlierRevisions() {
        val reader = SelectionStore()
        assertTrue(reader.accept(confirmed))
        assertFalse(reader.accept(Snapshot(3, listOf(first.copy(token = "")))))
        assertFalse(reader.accept(confirmed.copy(revision = 2)))
        assertTrue(reader.current().entries.isEmpty())
        assertTrue(reader.accept(removed.copy(revision = 4)))
    }

    @Test fun unknownRevisionRequiresFreshReaderButInitialAbsenceAllowsFirstAdd() {
        val reader = SelectionStore()
        assertFalse(reader.load(null))
        assertTrue(reader.load(encodeSnapshot(confirmed)))
        listOf(
            null, "{", "a".repeat(200_000),
            encodeSnapshot(removed).replace("\"revision\":2", "\"revision\":4,\"revision\":2"),
            encodeSnapshot(removed).replace("\"revision\":2", "\"revision\":\"2\""),
        ).forEach { value ->
            val active = SelectionStore()
            assertTrue(active.accept(confirmed))
            assertFalse(active.load(value))
            assertFalse(active.load(encodeSnapshot(removed.add(app))))
            assertTrue(active.current().entries.isEmpty())
        }
    }

    @Test fun damagedOrMissingValueCannotRestoreOldSnapshot() {
        listOf(null, "{", "a".repeat(200_000), encodeSnapshot(confirmed).replace("10123", "110123")).forEach {
            val reader = SelectionStore()
            assertTrue(reader.load(encodeSnapshot(confirmed)))
            assertFalse(reader.load(it))
            assertTrue(reader.current().entries.isEmpty())
            assertFalse(reader.load(encodeSnapshot(confirmed)))
        }
    }

    @Test fun rejectsInvalidFieldsAndDuplicateKeys() {
        val invalid = listOf(
            app.copy(uid = 110123), app.copy(uid = 0), app.copy(firstInstallTime = 0),
            app.copy(signer = "short"), app.copy(packageName = "not a.package"),
            app.copy(packageName = "im.ixz.mirecorderextender"),
        ).map { listOf(first.copy(identity = it)) } + listOf(
            listOf(first.copy(token = "")), listOf(first, first),
            listOf(first, first.copy(identity = app.copy(packageName = "org.example.other"))),
            List(129) { Candidate(app.copy(packageName = "org.example.app$it"), java.util.UUID.randomUUID().toString()) },
        )
        invalid.forEach {
            val reader = SelectionStore()
            assertTrue(reader.accept(confirmed))
            assertFalse(reader.accept(Snapshot(2, it)))
            assertTrue(reader.current().entries.isEmpty())
        }
        assertFalse(SelectionStore().accept(confirmed.copy(revision = 0)))
        assertFalse(SelectionStore().accept(confirmed.copy(revision = -1)))
    }

    @Test fun publishedSnapshotIsImmutable() {
        val entries = mutableListOf(first)
        val reader = SelectionStore()
        assertTrue(reader.accept(Snapshot(1, entries)))
        entries.clear()
        assertEquals(confirmed, reader.current())
        assertThrows(UnsupportedOperationException::class.java) {
            (reader.current().entries as MutableList).clear()
        }
    }

    @Test fun repeatedOrSkippedWritesCannotReplaceConfirmedData() {
        var durable: String? = null
        val writer = SelectionStore { durable = it; true }
        assertTrue(writer.save(confirmed).isSuccess)
        assertTrue(writer.save(confirmed).isFailure)
        assertTrue(writer.save(Snapshot(3, emptyList())).isFailure)
        val reader = SelectionStore()
        assertTrue(reader.load(durable))
        assertEquals(confirmed, reader.current())
    }

    @Test fun eachBindInvalidatesEvidenceEvenWithIdenticalConfiguration() {
        val controller = ConnectionController()
        val binding = Binding().apply { cache = encodeSnapshot(confirmed) }
        controller.bind(binding)
        val first = controller.state.value
        controller.refresh()
        assertEquals(first, controller.state.value)
        controller.bind(binding)
        assertNotEquals(first.generation, controller.state.value.generation)
        assertEquals(confirmed, controller.state.value.snapshot)
    }

    @Test fun disconnectedOrIncapableServiceCannotWrite() {
        val controller = ConnectionController()
        assertTrue(controller.save(confirmed).isFailure)
        val service = Binding()
        controller.bind(service)
        assertFalse(controller.state.value.systemScope)
        assertFalse(controller.state.value.audioScope)
        service.status = service.status.copy(remote = false)
        controller.refresh()
        assertTrue(controller.save(confirmed).isFailure)
        assertFalse(controller.state.value.writable)
        val good = Binding()
        controller.bind(good)
        assertTrue(controller.save(confirmed).isSuccess)
        controller.died(good.id)
        assertFalse(controller.state.value.connected)
        assertEquals(confirmed, controller.state.value.snapshot)
        assertTrue(controller.save(removed).isFailure)
    }

    @Test fun failedWriteNeedsFreshBindingAndOldDeathCannotClearNewState() {
        val controller = ConnectionController()
        val old = Binding()
        controller.bind(old)
        assertTrue(controller.save(confirmed).isSuccess)
        val persisted = old.cache
        old.succeeds = false
        assertTrue(controller.save(removed).isFailure)
        old.succeeds = true
        controller.refresh()
        controller.bind(old)
        assertFalse(controller.state.value.writable)
        assertEquals(confirmed, controller.state.value.snapshot)
        assertTrue(controller.save(removed).isFailure)
        val fresh = Binding().apply { cache = persisted }
        controller.bind(fresh)
        controller.died(old.id)
        assertTrue(controller.state.value.connected)
        assertTrue(controller.save(removed).isSuccess)
        assertEquals(removed, controller.state.value.snapshot)
    }

    @Test fun readFailureIsReportedAfterRevocationAndNotForAMissingKey() {
        val callbacks = LinkedBlockingQueue<String>()
        var fail = true
        var value: String? = null
        val prefs = Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(SharedPreferences::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getString" -> {
                    check(!fail)
                    value.also { callbacks.add("read") }
                }
                "registerOnSharedPreferenceChangeListener", "unregisterOnSharedPreferenceChangeListener" -> null
                else -> error(method.name)
            }
        } as SharedPreferences
        lateinit var reader: SelectionReader
        reader = SelectionReader({ prefs }, onReadFailure = {
            callbacks.add(if (reader.current().entries.isEmpty()) "revoked" else "stale")
        }) { callbacks.add("changed") }
        reader.refresh()
        assertEquals("revoked", callbacks.poll(3, TimeUnit.SECONDS))
        fail = false
        reader.refresh()
        assertEquals("read", callbacks.poll(3, TimeUnit.SECONDS))
        value = encodeSnapshot(confirmed)
        reader.refresh()
        assertEquals("read", callbacks.poll(3, TimeUnit.SECONDS))
        assertEquals("changed", callbacks.poll(3, TimeUnit.SECONDS))
        assertEquals(confirmed, reader.current())
        fail = true
        reader.refresh()
        assertEquals("changed", callbacks.poll(3, TimeUnit.SECONDS))
        assertEquals("revoked", callbacks.poll(3, TimeUnit.SECONDS))
        fail = false
        // 使用同一份配置，等待有界自动重读，无须制造新的配置变更。
        assertEquals("read", callbacks.poll(3, TimeUnit.SECONDS))
        assertEquals("changed", callbacks.poll(3, TimeUnit.SECONDS))
        assertEquals(confirmed, reader.current())
        reader.close()
        reader.refresh()
        assertEquals(Snapshot.EMPTY, reader.current())
    }

    @Test fun temporaryFailureCannotAuthorizeOlderOrConflictingSnapshots() {
        val store = SelectionStore()
        val active = removed.add(app)
        assertTrue(store.accept(active))
        store.readFailed()
        assertFalse(store.accept(confirmed))
        assertFalse(store.accept(removed.add(app)))
        assertFalse(store.accept(active))
        assertEquals(Snapshot.EMPTY, store.current())
        assertTrue(store.accept(active.copy(revision = 4)))
    }

    @Test fun readerObservesChangesAndClearWithoutWriting() {
        val changes = LinkedBlockingQueue<Snapshot>()
        var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null
        var encoded: String? = encodeSnapshot(confirmed)
        var connected = true
        val prefs = Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(SharedPreferences::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getString" -> if (args[0] == "snapshot") encoded else null
                "registerOnSharedPreferenceChangeListener" -> {
                    listener = args[0] as SharedPreferences.OnSharedPreferenceChangeListener
                    null
                }
                "unregisterOnSharedPreferenceChangeListener" -> null
                else -> error(method.name)
            }
        } as SharedPreferences
        val reader = SelectionReader({
            check(connected && it == "selection")
            prefs
        }) { changes.add(it) }
        reader.refresh()
        assertEquals(confirmed, changes.poll(3, TimeUnit.SECONDS))
        encoded = encodeSnapshot(removed)
        listener!!.onSharedPreferenceChanged(prefs, "snapshot")
        assertEquals(removed, changes.poll(3, TimeUnit.SECONDS))
        val readded = removed.add(app)
        encoded = encodeSnapshot(readded)
        listener!!.onSharedPreferenceChanged(prefs, "snapshot")
        assertEquals(readded, changes.poll(3, TimeUnit.SECONDS))
        encoded = encodeSnapshot(readded.copy(revision = 4)).replace("10123", "110123")
        listener!!.onSharedPreferenceChanged(prefs, null)
        assertTrue(changes.poll(3, TimeUnit.SECONDS).entries.isEmpty())
        encoded = encodeSnapshot(readded.copy(revision = 5))
        reader.refresh()
        assertEquals(readded.copy(revision = 5), changes.poll(3, TimeUnit.SECONDS))
        connected = false
        reader.refresh()
        assertEquals(Snapshot.EMPTY, changes.poll(3, TimeUnit.SECONDS))
        assertTrue(reader.current().entries.isEmpty())
        reader.close()
        assertTrue(reader.current().entries.isEmpty())
    }

    @Test fun corruptedOrRolledBackBindingMustNotOverwriteSelection() {
        val controller = ConnectionController()
        val service = Binding().apply { cache = encodeSnapshot(confirmed) }
        controller.bind(service)
        assertEquals(confirmed, controller.state.value.snapshot)
        controller.bind(Binding().apply { cache = "{" })
        assertTrue(controller.save(removed).isFailure)
        controller.bind(Binding())
        assertTrue(controller.save(removed).isFailure)
        controller.bind(service)
        assertTrue(controller.save(removed).isSuccess)
    }

    private class Binding : SelectionBinding {
        override val id = Any()
        var status = ConnectionState(connected = true, apiVersion = 102, system = true, remote = true)
        var cache: String? = null
        var succeeds = true
        override fun status() = status
        override fun read() = cache
        override fun commit(encoded: String): Boolean {
            cache = encoded
            return succeeds
        }
    }
}
