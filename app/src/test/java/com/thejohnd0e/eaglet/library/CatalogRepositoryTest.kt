package com.thejohnd0e.eaglet.library

import com.thejohnd0e.eaglet.eagle.EagleException
import com.thejohnd0e.eaglet.eagle.EagleFailure
import com.thejohnd0e.eaglet.eagle.Page
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogRepositoryTest {
    private val eagle = FakeEagle()
    private val session = LibrarySession(MemoryStore(), { _, _ -> eagle }, { _, _ -> StubShare() })
    private val repository = CatalogRepository(session)

    private suspend fun connect() = session.connect(demoProfile, demoCredentials).also { eagle.pageRequests.clear() }

    private fun items(count: Int) = List(count) { demoItem("I$it") }

    @Test
    fun pages() = runBlocking {
        eagle.items = items(1201)
        val states = repository.catalog(connect()).toList()
        assertEquals(listOf(0, 200, 1200), eagle.pageRequests.map { it.first })
        assertEquals(listOf(200, 1000, 1000), eagle.pageRequests.map { it.second })
        assertEquals(listOf(200, 1200, 1201), states.map { it.items.size })
        assertEquals(listOf(CatalogPhase.LOADING, CatalogPhase.LOADING, CatalogPhase.COMPLETE), states.map { it.phase })
    }

    @Test
    fun firstPageArrivesBeforeTheRest() = runBlocking {
        eagle.items = items(30_000)
        assertEquals(200, repository.catalog(connect()).first().items.size)
        assertEquals(1, eagle.pageRequests.size)
    }

    @Test
    fun thirtyThousandItems() = runBlocking {
        eagle.items = items(30_000)
        val finalIds = repository.catalog(connect()).toList().last().also { assertEquals(CatalogPhase.COMPLETE, it.phase) }.items.map { it.id }
        assertEquals(30_000, finalIds.distinct().size)
        assertEquals(31, eagle.pageRequests.size)
    }

    @Test
    fun offsetFollowsActualCount() = runBlocking {
        val all = items(500)
        val ref = connect()
        eagle.pages = { offset, limit -> Page(all.drop(offset).take(150), 500, offset, limit) }
        assertEquals(500, repository.catalog(ref).toList().last().items.size)
        assertEquals(listOf(0, 150, 300, 450), eagle.pageRequests.map { it.first })
    }

    @Test
    fun emptyMiddlePageStops() = runBlocking {
        val all = items(500)
        val ref = connect()
        eagle.pages = { offset, limit -> Page(if (offset == 0) all.take(limit) else emptyList(), 500, offset, limit) }
        val last = repository.catalog(ref).toList().last()
        assertEquals(CatalogPhase.INCOMPLETE to 200, last.phase to last.items.size)
        assertEquals(2, eagle.pageRequests.size)
    }

    @Test
    fun repeatedPageStops() = runBlocking {
        val all = items(200)
        val ref = connect()
        eagle.pages = { offset, limit -> Page(all, 900, offset, limit) }
        val last = repository.catalog(ref).toList().last()
        assertEquals(CatalogPhase.INCOMPLETE to 200, last.phase to last.items.size)
        assertEquals(2, eagle.pageRequests.size)
    }

    /** An item was added on the PC during the walk: the pages moved and one item came twice. */
    @Test
    fun shiftedPagesAreDeduplicatedAndMarkedIncomplete() = runBlocking {
        val before = items(300)
        val after = listOf(demoItem("NEW")) + before
        val ref = connect()
        eagle.pages = { offset, limit -> (if (offset == 0) before else after).let { Page(it.drop(offset).take(limit), it.size, offset, limit) } }
        val last = repository.catalog(ref).toList().last()
        assertEquals(last.items.map { it.id }.distinct(), last.items.map { it.id })
        assertEquals(CatalogPhase.INCOMPLETE, last.phase)
    }

    @Test
    fun hiddenItemsNeverAppear() = runBlocking {
        eagle.folders = listOf(demoFolder("open"), demoFolder("closed", true, demoFolder("inner")))
        eagle.items = listOf(
            demoItem("A", "open"), demoItem("B", "open", "closed"), demoItem("C", "inner"),
            demoItem("D", isDeleted = true), demoItem("E"),
        )
        val states = repository.catalog(connect()).toList()
        assertTrue(states.all { state -> state.items.all { it.id in setOf("A", "E") } })
        assertEquals(CatalogPhase.COMPLETE, states.last().phase)
    }

    @Test
    fun switchedLibraryEndsTheStream() = runBlocking {
        eagle.items = items(1201)
        val ref = connect()
        eagle.pages = { offset, limit ->
            if (offset > 0) runBlocking {
                eagle.pages = null
                eagle.path = """X:\Demo\two.library"""
                session.retry()
            }
            Page(eagle.items.drop(offset).take(limit), 1201, offset, limit)
        }
        val states = repository.catalog(ref).toList()
        assertEquals(listOf(200), states.map { it.items.size })
        assertEquals(CatalogPhase.LOADING, states.single().phase)
    }

    @Test
    fun switchNoticedOnlyAtTheEnd() = runBlocking {
        val ref = connect()
        eagle.pages = { offset, limit -> Page(eagle.items, 1, offset, limit).also { eagle.path = """X:\Demo\two.library""" } }
        assertEquals(emptyList<CatalogState>(), repository.catalog(ref).toList())
    }

    @Test
    fun failureKeepsWhatIsLoaded() = runBlocking {
        eagle.items = items(1201)
        val ref = connect()
        eagle.pages = { offset, limit ->
            if (offset > 0) throw EagleException(EagleFailure.TIMEOUT)
            Page(eagle.items.take(limit), 1201, offset, limit)
        }
        val last = repository.catalog(ref).toList().last()
        assertEquals(CatalogPhase.INCOMPLETE to Problem.COMPUTER_SILENT, last.phase to last.problem)
        assertEquals(200, last.items.size)
    }

    @Test
    fun emptyLibraryIsComplete() = runBlocking {
        eagle.items = emptyList()
        assertEquals(listOf(CatalogState(emptyList(), CatalogPhase.COMPLETE)), repository.catalog(connect()).toList())
    }
}
