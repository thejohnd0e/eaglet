package com.thejohnd0e.eaglet.trash

import com.thejohnd0e.eaglet.eagle.EagleBuild
import com.thejohnd0e.eaglet.eagle.EagleFailure
import com.thejohnd0e.eaglet.eagle.Item
import com.thejohnd0e.eaglet.eagle.WriteResult
import com.thejohnd0e.eaglet.library.FakeEagle
import com.thejohnd0e.eaglet.library.LibrarySession
import com.thejohnd0e.eaglet.library.MemoryStore
import com.thejohnd0e.eaglet.library.SessionRef
import com.thejohnd0e.eaglet.library.StubShare
import com.thejohnd0e.eaglet.library.demoCredentials
import com.thejohnd0e.eaglet.library.demoFolder
import com.thejohnd0e.eaglet.library.demoItem
import com.thejohnd0e.eaglet.library.demoProfile
import com.thejohnd0e.eaglet.smb.Entry
import com.thejohnd0e.eaglet.smb.FakeShare
import com.thejohnd0e.eaglet.trash.TrashResult.CHANGED
import com.thejohnd0e.eaglet.trash.TrashResult.DONE
import com.thejohnd0e.eaglet.trash.TrashResult.IGNORED
import com.thejohnd0e.eaglet.trash.TrashResult.REFUSED
import com.thejohnd0e.eaglet.trash.TrashResult.UNKNOWN
import com.thejohnd0e.eaglet.trash.TrashResult.UNSUPPORTED
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

@OptIn(ExperimentalCoroutinesApi::class)
class TrashControllerTest {
    /** When the protection against repeats breaks, the test hangs: let it fail instead of waiting. */
    @get:Rule
    val limit: Timeout = Timeout.seconds(20)

    private val eagle = FakeEagle()
    private val session = LibrarySession(MemoryStore(), { _, _ -> eagle }, { _, _ -> StubShare() })
    private var clock = 1_000L
    private val trash = TrashController(session, { clock })
    private val item = demoItem("A1").copy(size = 5, mtime = 7)

    private suspend fun confirm(ref: SessionRef, item: Item) = trash.confirm(ref, listOf(item)).result

    private suspend fun undo() = trash.undo().result

    private suspend fun connect(): SessionRef {
        eagle.items = listOf(item, demoItem("A2"))
        return session.connect(demoProfile, demoCredentials)
    }

    @Test
    fun moveAndConfirmByReading() = runTest {
        val ref = connect()
        assertEquals(DONE, confirm(ref, item))
        assertEquals(listOf("A1" to true), eagle.writes)
    }

    @Test
    fun changedLibrarySameId() = runTest {
        val ref = connect()
        eagle.path = """X:\Demo\two.library"""
        assertEquals(CHANGED, confirm(ref, item))
        assertEquals(CHANGED, confirm(ref, item))
        assertEquals(0, eagle.writes.size)
    }

    /** The library was switched after the first check but before the write. */
    @Test
    fun switchedWhileChecking() = runTest {
        val ref = connect()
        val calls = eagle.libraryCalls
        eagle.beforeReply = {
            if (eagle.libraryCalls == calls + 1 && eagle.path.endsWith("one.library")) {
                eagle.path = """X:\Demo\two.library"""
            }
        }
        assertEquals(CHANGED, confirm(ref, item))
        assertEquals(0, eagle.writes.size)
    }

    @Test
    fun changedOrMissingFileIsNotTouched() = runTest {
        val ref = connect()
        val variants = listOf(
            item.copy(size = 6), item.copy(mtime = 8), item.copy(name = "Other"), item.copy(ext = "jpg"),
            item.copy(modificationTime = 3), item.copy(isDeleted = true), item.copy(isDeleted = null),
        )
        for (variant in variants) {
            eagle.items = listOf(variant)
            assertEquals("$variant", CHANGED, confirm(ref, item))
        }
        eagle.items = emptyList()
        assertEquals(CHANGED, confirm(ref, item))
        assertEquals(0, eagle.writes.size)
    }

    @Test
    fun protectedFileIsNotTouched() = runTest {
        eagle.folders = listOf(demoFolder("open"), demoFolder("closed", true))
        val ref = connect()
        val seen = item.copy(folders = listOf("open"))
        eagle.items = listOf(item.copy(folders = listOf("open", "closed")))
        assertEquals(CHANGED, confirm(ref, seen))
        assertEquals(0, eagle.writes.size)
    }

    @Test
    fun noConnectionBeforeWriting() = runTest {
        val ref = connect()
        eagle.failure = EagleFailure.TIMEOUT
        assertEquals(REFUSED, confirm(ref, item))
        assertEquals(0, eagle.writes.size)
        eagle.failure = null
        assertEquals(0, eagle.writes.size)
    }

    @Test
    fun lostReply() = runTest {
        val ref = connect()
        eagle.writeResult = WriteResult.UNKNOWN
        assertEquals(UNKNOWN, confirm(ref, item))
        // The connection is back, but the app repeats nothing by itself and offers no undo.
        eagle.writeResult = WriteResult.ACCEPTED
        assertEquals(IGNORED, undo())
        assertEquals(1, eagle.writes.size)
    }

    @Test
    fun refusedByEagle() = runTest {
        val ref = connect()
        eagle.writeResult = WriteResult.REJECTED
        eagle.applies = false
        assertEquals(REFUSED, confirm(ref, item))
        assertEquals(IGNORED, undo())
        assertEquals(1, eagle.writes.size)
    }

    /** A successful reply that a read does not confirm is not a success. */
    @Test
    fun acceptedButNotConfirmed() = runTest {
        val ref = connect()
        eagle.applies = false
        assertEquals(UNKNOWN, confirm(ref, item))
        assertEquals(1, eagle.writes.size)
    }

    /** After an undo Eagle updates `lastModified` by itself: it is the same file, not another one. */
    @Test
    fun sameFileAfterUndoCanBeMovedAgain() = runTest {
        val ref = connect()
        assertEquals(DONE, confirm(ref, item))
        assertEquals(DONE, undo())
        eagle.items = eagle.items.map { it.copy(lastModified = 99) }
        assertEquals(DONE, confirm(ref, item))
    }

    @Test
    fun unverifiedEagleIsNotWritten() = runTest {
        val ref = connect()
        eagle.build = EagleBuild("4.1.0", "20270101")
        assertEquals(UNSUPPORTED, confirm(ref, item))
        assertEquals(0, eagle.writes.size)
    }

    @Test
    fun switchedDuringTheWrite() = runTest {
        val ref = connect()
        eagle.beforeWrite = { eagle.path = """X:\Demo\two.library""" }
        assertEquals(UNKNOWN, confirm(ref, item))
        assertEquals(IGNORED, undo())
        assertEquals(1, eagle.writes.size)
    }

    @Test
    fun doubleTapAndUndo() = runTest {
        val ref = connect()
        val gate = CompletableDeferred<Unit>()
        eagle.beforeWrite = { gate.await() }
        val first = async { confirm(ref, item) }
        runCurrent()
        assertEquals(IGNORED, confirm(ref, item))
        assertEquals(IGNORED, confirm(ref, demoItem("A2")))
        assertEquals(IGNORED, undo())
        gate.complete(Unit)
        assertEquals(DONE, first.await())
        clock += 7_999
        assertEquals(DONE, undo())
        assertEquals(IGNORED, undo())
        assertEquals(listOf(true, false), eagle.writes.map { it.second })
        assertEquals(false, eagle.items.first().isDeleted)
    }

    @Test
    fun undoExpires() = runTest {
        val ref = connect()
        confirm(ref, item)
        clock += 8_001
        assertEquals(IGNORED, undo())
        assertEquals(1, eagle.writes.size)
        val patient = TrashController(session, { clock }, { 30_000 })
        assertEquals(DONE, patient.confirm(ref, listOf(demoItem("A2"))).result)
        clock += 25_000
        assertEquals(DONE, patient.undo().result)
    }

    @Test
    fun undoOnlyInTheSameLibrary() = runTest {
        val ref = connect()
        confirm(ref, item)
        eagle.path = """X:\Demo\two.library"""
        assertEquals(CHANGED, undo())
        assertEquals(1, eagle.writes.size)
    }

    @Test
    fun lostUndoIsNotRepeated() = runTest {
        val ref = connect()
        confirm(ref, item)
        eagle.writeResult = WriteResult.UNKNOWN
        assertEquals(UNKNOWN, undo())
        assertEquals(IGNORED, undo())
        assertEquals(listOf(true, false), eagle.writes.map { it.second })
    }

    /** The screen was closed during a write: the reply is still read, and a second operation does not cut in. */
    @Test
    fun startedWriteIsFinished() = runTest {
        val ref = connect()
        val gate = CompletableDeferred<Unit>()
        eagle.beforeWrite = { gate.await() }
        val job = launch { confirm(ref, item) }
        runCurrent()
        job.cancel()
        yield()
        assertEquals(IGNORED, confirm(ref, item))
        gate.complete(Unit)
        job.join()
        assertEquals(1, eagle.writes.size)
        assertEquals(CHANGED, confirm(ref, item))
    }

    private suspend fun connectMany(): Pair<SessionRef, List<Item>> {
        connect()
        eagle.items = List(4) { demoItem("I$it") }
        return session.connect(demoProfile, demoCredentials) to eagle.items
    }

    private fun ids(outcome: TrashOutcome) = outcome.done.map { it.id }

    @Test
    fun everyFileIsWrittenOnceAndUndoReturnsAll() = runTest {
        val (ref, items) = connectMany()
        val progress = mutableListOf<Int>()
        val outcome = trash.confirm(ref, items.take(3)) { progress += it }
        assertEquals(DONE, outcome.result)
        assertEquals(listOf("I0", "I1", "I2"), ids(outcome))
        assertEquals(listOf(1, 2, 3), progress)
        assertEquals(listOf("I0", "I1", "I2"), ids(trash.undo()))
        assertEquals(listOf("I0" to true, "I1" to true, "I2" to true, "I0" to false, "I1" to false, "I2" to false), eagle.writes)
        assertEquals(IGNORED, undo())
    }

    /** After an unclear reply the other files are left alone, and undo covers only the confirmed ones. */
    @Test
    fun firstUncertainFileStopsTheRest() = runTest {
        val (ref, items) = connectMany()
        eagle.beforeWrite = { eagle.writeResult = if (eagle.writes.size == 2) WriteResult.UNKNOWN else WriteResult.ACCEPTED }
        val outcome = trash.confirm(ref, items)
        assertEquals(UNKNOWN, outcome.result)
        assertEquals("I1", outcome.failed?.id)
        assertEquals(listOf("I0"), ids(outcome))
        assertEquals(2, eagle.writes.size)
        assertEquals(listOf("I0"), ids(trash.undo()))
        assertEquals(listOf("I0" to true, "I1" to true, "I0" to false), eagle.writes)
    }

    /** The same IDs exist in another library: after a switch on the PC not one write goes there. */
    @Test
    fun switchedLibraryStopsTheRest() = runTest {
        val (ref, items) = connectMany()
        val outcome = trash.confirm(ref, items) { if (it == 2) eagle.path = """X:\Demo\two.library""" }
        assertEquals(CHANGED, outcome.result)
        assertEquals(2, outcome.done.size)
        assertEquals(2, eagle.writes.size)
        assertEquals(CHANGED, undo())
        assertEquals(2, eagle.writes.size)
    }

    @Test
    fun changedFileStopsTheRest() = runTest {
        val (ref, items) = connectMany()
        eagle.items = items.map { if (it.id == "I1") it.copy(size = 99) else it }
        val outcome = trash.confirm(ref, items)
        assertEquals(CHANGED, outcome.result)
        assertEquals(listOf("I0" to true), eagle.writes)
    }

    @Test
    fun stoppedByTheOwner() = runTest {
        val (ref, items) = connectMany()
        val outcome = trash.confirm(ref, items, isStopped = { eagle.writes.size == 2 })
        assertEquals(DONE, outcome.result)
        assertEquals(listOf("I0", "I1"), ids(outcome))
        assertEquals(2, trash.undo().done.size)
    }

    @Test
    fun switchedDuringUndoStopsTheRest() = runTest {
        val (ref, items) = connectMany()
        trash.confirm(ref, items)
        val outcome = trash.undo { eagle.path = """X:\Demo\two.library""" }
        assertEquals(CHANGED, outcome.result)
        assertEquals(listOf("I0"), ids(outcome))
        assertEquals(5, eagle.writes.size)
    }

    private fun stored(vararg ids: String) = FakeShare(mapOf("one.library/images" to ids.map { Entry("$it.info", 0, false, true) }, "one.library/images/A1.info" to emptyList()))

    /** Deleted files are found even when deleted in Eagle itself; locked ones and lost folders are not. */
    @Test
    fun binIsFoundByTheFilesOnDisk() = runTest {
        val share = stored("A1", "D1", "D2", "H1", "LOST")
        val session = LibrarySession(MemoryStore(), { _, _ -> eagle }, { _, _ -> share })
        eagle.folders = listOf(demoFolder("open"), demoFolder("closed", true))
        eagle.items = listOf(
            demoItem("A1"), demoItem("D1", "open", isDeleted = true).copy(lastModified = 5),
            demoItem("D2", isDeleted = true).copy(lastModified = 9), demoItem("H1", "closed", isDeleted = true),
        )
        val ref = session.connect(demoProfile, demoCredentials)
        val pages = TrashBin(session).items(ref).toList()
        assertEquals(listOf("D2", "D1"), pages.last().items.map { it.id })
        assertEquals(false, pages.last().isLoading)
        eagle.path = """X:\Demo\two.library"""
        session.retry()
        assertEquals(0, TrashBin(session).items(ref).toList().size)
    }

    @Test
    fun restoreFromTheBin() = runTest {
        val ref = connect()
        val gone = demoItem("D1", isDeleted = true)
        eagle.items = listOf(item, gone)
        assertEquals(DONE, trash.restore(ref, listOf(gone)).result)
        assertEquals(listOf("D1" to false), eagle.writes)
        // What was already restored or replaced is left alone.
        assertEquals(CHANGED, trash.restore(ref, listOf(gone)).result)
        eagle.items = listOf(gone.copy(size = 77))
        assertEquals(CHANGED, trash.restore(ref, listOf(gone)).result)
        eagle.items = listOf(gone)
        eagle.path = """X:\Demo\two.library"""
        assertEquals(CHANGED, trash.restore(ref, listOf(gone)).result)
        assertEquals(1, eagle.writes.size)
    }

    @Test
    fun protectedFileIsNotRestored() = runTest {
        eagle.folders = listOf(demoFolder("closed", true))
        val ref = connect()
        val gone = demoItem("D1", "closed", isDeleted = true)
        eagle.items = listOf(gone)
        assertEquals(CHANGED, trash.restore(ref, listOf(gone)).result)
        assertEquals(0, eagle.writes.size)
    }
}
