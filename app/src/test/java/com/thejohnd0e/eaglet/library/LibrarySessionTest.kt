package com.thejohnd0e.eaglet.library

import com.thejohnd0e.eaglet.connection.SavedConnection
import com.thejohnd0e.eaglet.eagle.EagleFailure
import com.thejohnd0e.eaglet.eagle.LibraryInfo
import com.thejohnd0e.eaglet.eagle.WriteResult
import com.thejohnd0e.eaglet.smb.Entry
import com.thejohnd0e.eaglet.smb.FakeShare
import com.thejohnd0e.eaglet.smb.SmbFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibrarySessionTest {
    private val eagle = FakeEagle()
    private val share = StubShare()
    private val store = MemoryStore()
    private val session = LibrarySession(store, { _, _ -> eagle }, { _, _ -> share })

    private suspend fun connect() = session.connect(demoProfile, demoCredentials)

    private suspend fun problemOnConnect(): Problem {
        try {
            connect()
        } catch (e: ConnectionException) {
            return e.problem
        }
        throw AssertionError("a refusal was expected")
    }

    @Test
    fun switch() = runTest {
        val old = connect()
        assertTrue(session.revalidate(old))
        val monitor = launch { session.monitor() }
        runCurrent()
        eagle.path = """X:\Demo\two.library"""
        advanceTimeBy(14_999)
        assertNotNull(session.current(old))
        advanceTimeBy(2)
        assertNull(session.current(old))
        assertFalse(session.revalidate(old))
        val ready = session.state.value as ConnectionState.Ready
        assertEquals("two", ready.libraryName)
        assertTrue(ready.ref.generation > old.generation)
        monitor.cancel()
    }

    @Test
    fun returningToTheSameLibraryIsStillANewSession() = runTest {
        val old = connect()
        eagle.path = """X:\Demo\two.library"""
        session.retry()
        eagle.path = """X:\Demo\one.library"""
        session.retry()
        assertFalse(session.revalidate(old))
        assertEquals(old.key, (session.state.value as ConnectionState.Ready).ref.key)
    }

    @Test
    fun switchDuringRevalidationIsNoticed() = runTest {
        val old = connect()
        val gate = CompletableDeferred<Unit>()
        eagle.beforeReply = { gate.await() }
        val answer = async { session.revalidate(old) }
        runCurrent()
        eagle.path = """X:\Demo\two.library"""
        gate.complete(Unit)
        assertFalse(answer.await())
    }

    @Test
    fun samePathInOtherSpellingKeepsTheSession() = runTest {
        val old = connect()
        eagle.path = "x:/demo/ONE.library/"
        assertTrue(session.revalidate(old))
    }

    @Test
    fun protectedBranch() {
        val library = LibraryInfo(
            "p", "n",
            listOf(demoFolder("open"), demoFolder("closed", true, demoFolder("child", false, demoFolder("grandchild")))),
        )
        val mixedItem = demoItem("M", "open", "closed")
        assertFalse(visible(mixedItem, library))
        listOf("closed", "child", "grandchild").forEach { assertFalse(it, visible(demoItem("A", it), library)) }
        assertTrue(visible(demoItem("A", "open"), library))
        assertTrue(visible(demoItem("A"), library))
        assertFalse(visible(demoItem("A", isDeleted = true), library))
        assertFalse(visible(demoItem("A", isDeleted = null), library))
        assertFalse(visible(demoItem("A", "appeared-later"), library))
        assertEquals(listOf("open"), VisibilityPolicy(library).visibleTree(library.folders).map { it.id })
    }

    @Test
    fun nestedProtectionHidesOnlyItsBranch() {
        val library = LibraryInfo("p", "n", listOf(demoFolder("a", false, demoFolder("b", true), demoFolder("c"))))
        assertTrue(visible(demoItem("A", "a"), library))
        assertTrue(visible(demoItem("A", "c"), library))
        assertFalse(visible(demoItem("A", "b"), library))
        assertEquals(listOf("c"), VisibilityPolicy(library).visibleTree(library.folders).single().children.map { it.id })
    }

    @Test
    fun ownerConsent() = runTest {
        eagle.folders = listOf(demoFolder("unknown", null), demoFolder("closed", true))
        val first = connect()
        assertTrue(session.state.value is ConnectionState.Blocked)
        assertNull(session.current(first))
        assertFalse(session.revalidate(first))

        session.allowUnverified(first)
        val ready = session.state.value as ConnectionState.Ready
        val live = session.current(ready.ref)!!
        assertTrue(live.visibility.isVisible(demoItem("A", "unknown")))
        assertFalse(live.visibility.isVisible(demoItem("A", "closed")))

        eagle.path = """X:\Demo\two.library"""
        session.retry()
        assertTrue(session.state.value is ConnectionState.Blocked)

        eagle.path = """X:\Demo\one.library"""
        session.forget()
        connect()
        assertTrue(session.state.value is ConnectionState.Blocked)
    }

    @Test
    fun newlyProtectedFolderEndsTheSession() = runTest {
        eagle.folders = listOf(demoFolder("a"))
        val old = connect()
        eagle.folders = listOf(demoFolder("a"), demoFolder("b"))
        assertTrue(session.revalidate(old))
        eagle.folders = listOf(demoFolder("a", true), demoFolder("b"))
        assertFalse(session.revalidate(old))
        assertNull(session.current(old))
    }

    @Test
    fun lostNetworkKeepsTheLibraryButFailsValidation() = runTest {
        val ref = connect()
        eagle.failure = EagleFailure.TIMEOUT
        assertFalse(session.revalidate(ref))
        assertEquals(ConnectionState.Ready(ref, "one", Problem.COMPUTER_SILENT), session.state.value)
        assertNotNull(session.current(ref))
        eagle.failure = null
        assertTrue(session.revalidate(ref))
    }

    @Test
    fun libraryOutsideTheShareNeedsSetupAndRecovers() = runTest {
        val old = connect()
        eagle.path = """Y:\Other\three.library"""
        session.retry()
        assertEquals(ConnectionState.Unavailable(Problem.OUTSIDE_SHARE), session.state.value)
        assertNull(session.current(old))
        eagle.path = """X:\Demo\one.library"""
        session.retry()
        assertTrue(session.state.value is ConnectionState.Ready)
    }

    @Test
    fun failuresNameTheStepAndSaveNothing() = runTest {
        eagle.failure = EagleFailure.UNAUTHORIZED
        assertEquals(Problem.TOKEN_REJECTED, problemOnConnect())
        assertEquals(listOf(CheckResult(CheckStep.EAGLE, Problem.TOKEN_REJECTED)), (session.state.value as ConnectionState.Input).steps)
        eagle.failure = EagleFailure.REFUSED
        assertEquals(Problem.EAGLE_CLOSED, problemOnConnect())
        eagle.failure = null
        share.failure = SmbFailure.AUTH
        assertEquals(Problem.SMB_LOGIN, problemOnConnect())
        assertEquals(
            listOf(CheckResult(CheckStep.EAGLE, null), CheckResult(CheckStep.PATH, null), CheckResult(CheckStep.FILES, Problem.SMB_LOGIN)),
            (session.state.value as ConnectionState.Input).steps,
        )
        assertTrue(share.isClosed)
        share.failure = null
        eagle.path = """Y:\one.library"""
        assertEquals(Problem.OUTSIDE_SHARE, problemOnConnect())
        assertNull(store.saved)
    }

    @Test
    fun emptyLibraryConnects() = runTest {
        eagle.items = emptyList()
        connect()
        assertTrue(session.state.value is ConnectionState.Ready)
    }

    @Test
    fun failedEditKeepsTheWorkingConnection() = runTest {
        val ref = connect()
        session.edit()
        session.retry()
        assertTrue(session.state.value is ConnectionState.Input)
        share.failure = SmbFailure.DENIED
        assertEquals(Problem.SMB_DENIED, problemOnConnect())
        assertEquals(demoProfile, store.saved?.profile)
        session.cancelEdit()
        assertEquals(ref, (session.state.value as ConnectionState.Ready).ref)
    }

    @Test
    fun startUsesSavedProfile() = runTest {
        session.start()
        assertEquals(ConnectionState.Input(null), session.state.value)

        val lostKey = LibrarySession(MemoryStore(SavedConnection(demoProfile, null)), { _, _ -> eagle }, { _, _ -> share })
        lostKey.start()
        assertEquals(demoProfile, (lostKey.state.value as ConnectionState.Input).saved?.profile)
        assertEquals(0, eagle.libraryCalls)

        val saved = LibrarySession(MemoryStore(SavedConnection(demoProfile, demoCredentials)), { _, _ -> eagle }, { _, _ -> share })
        eagle.failure = EagleFailure.REFUSED
        saved.start()
        assertEquals(ConnectionState.Unavailable(Problem.EAGLE_CLOSED), saved.state.value)
        eagle.failure = null
        saved.retry()
        assertTrue(saved.state.value is ConnectionState.Ready)
    }

    @Test
    fun forgetClosesEverything() = runTest {
        val ref = connect()
        session.forget()
        assertNull(session.current(ref))
        assertNull(store.saved)
        assertTrue(share.isClosed)
        assertEquals(ConnectionState.Input(null), session.state.value)
        session.retry()
        if (session.state.value !is ConnectionState.Input) fail("the connection came back after being forgotten")
    }

    private val disk = mutableMapOf(
        "" to listOf(
            Entry("one.library", 0, false, true), Entry("two.library", 0, false, true),
            Entry("notes", 0, false, true), Entry("link.library", 0, true, true), Entry("file.library", 5, false, false),
        ),
    )
    private val diskSession = LibrarySession(store, { _, _ -> eagle }, { _, _ -> FakeShare(disk) })

    private suspend fun connectDisk(): SessionRef {
        eagle.items = emptyList()
        disk["one.library/images"] = emptyList()
        return diskSession.connect(demoProfile, demoCredentials)
    }

    /** Only what Eaglet can read: another drive, a library deleted from the disk and unrelated folders are not offered. */
    @Test
    fun onlyReachableLibrariesAreOffered() = runTest {
        val ref = connectDisk()
        eagle.recent = listOf("X:/Demo/ONE.library", "X:/Demo/sub/three.library", "X:/Demo/gone.library", "Y:/Other/four.library")
        val found = diskSession.libraries(ref)!!
        assertEquals(listOf("one", "three", "two"), found.map { it.name })
        assertEquals(listOf(true, false, false), found.map { it.isCurrent })
    }

    @Test
    fun switchOnDemand() = runTest {
        val ref = connectDisk()
        // Eagle does not open the library at once.
        eagle.onSwitch = { path ->
            launch {
                delay(3_000)
                eagle.path = path
            }
            WriteResult.UNKNOWN
        }
        assertEquals(SwitchResult.DONE, diskSession.switchTo(ref, """X:\Demo\two.library"""))
        assertNull(diskSession.current(ref))
        assertEquals("two", (diskSession.state.value as ConnectionState.Ready).libraryName)
        assertEquals(1, eagle.switches.size)
    }

    @Test
    fun failedSwitchKeepsTheLibrary() = runTest {
        val ref = connectDisk()
        eagle.onSwitch = { WriteResult.REJECTED }
        assertEquals(SwitchResult.REFUSED, diskSession.switchTo(ref, """X:\Demo\two.library"""))
        eagle.onSwitch = { WriteResult.ACCEPTED }
        assertEquals(SwitchResult.UNKNOWN, diskSession.switchTo(ref, """X:\Demo\two.library"""))
        assertNotNull(diskSession.current(ref))
        assertEquals(2, eagle.switches.size)
    }

    /** A switch in the middle of a write would send it to another library. */
    @Test
    fun noSwitchDuringAWrite() = runTest {
        val ref = connectDisk()
        diskSession.writes.lock()
        assertEquals(SwitchResult.BUSY, diskSession.switchTo(ref, """X:\Demo\two.library"""))
        assertEquals(0, eagle.switches.size)
        diskSession.writes.unlock()
        assertEquals(SwitchResult.DONE, diskSession.switchTo(ref, """X:\Demo\two.library"""))
        assertFalse(diskSession.writes.isLocked)
    }
}
