package com.thejohnd0e.eaglet.trash

import com.thejohnd0e.eaglet.eagle.EagleException
import com.thejohnd0e.eaglet.eagle.Item
import com.thejohnd0e.eaglet.library.LibrarySession
import com.thejohnd0e.eaglet.library.LiveLibrary
import com.thejohnd0e.eaglet.library.Problem
import com.thejohnd0e.eaglet.library.SessionRef
import com.thejohnd0e.eaglet.library.problemOf
import com.thejohnd0e.eaglet.smb.SmbException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** [problem] means not everything was read. */
data class BinPage(val items: List<Item>, val isLoading: Boolean, val problem: Problem? = null)

/**
 * The contents of Eagle's trash. No Eagle call lists it, so the catalogue is subtracted from the item
 * folders on the disk, and each remaining ID is asked about separately.
 */
class TrashBin(private val session: LibrarySession) {
    /** Ends without a result when [ref] is outdated. */
    fun items(ref: SessionRef): Flow<BinPage> = flow {
        val found = mutableListOf<Item>()
        try {
            val start = session.current(ref) ?: return@flow
            // Together: in a large library each takes seconds.
            val (stored, known) = coroutineScope {
                val stored = async { start.resolver.storedIds() }
                val known = async { catalogIds(ref) }
                stored.await() to known.await()
            }
            val present = known ?: return@flow
            for (ids in stored.filter { it !in present }.chunked(PARALLEL)) {
                val live = session.current(ref) ?: return@flow
                val items = coroutineScope { ids.map { async { live.api.itemOrTrashed(it) } }.awaitAll() }
                items.filterNotNullTo(mutableListOf()).filterTo(found) { it.isDeleted == true && live.visibility.isOpen(it) }
                if (session.current(ref) == null) return@flow
                emit(BinPage(sorted(found), isLoading = true))
            }
            val isConfirmed = session.revalidate(ref)
            if (session.current(ref) == null) return@flow
            emit(BinPage(sorted(found), isLoading = false, problem = if (isConfirmed) null else Problem.COMPUTER_SILENT))
        } catch (e: EagleException) {
            if (session.current(ref) != null) emit(BinPage(sorted(found), isLoading = false, problem = problemOf(e)))
        } catch (e: SmbException) {
            if (session.current(ref) != null) emit(BinPage(sorted(found), isLoading = false, problem = problemOf(e)))
        }
    }

    /** Eagle does not report the time of deletion; the item's last change is the nearest to it. */
    private fun sorted(items: List<Item>) = items.sortedWith(
        compareByDescending<Item> { it.lastModified ?: it.modificationTime ?: 0 }.thenBy { it.id },
    )

    private suspend fun catalogIds(ref: SessionRef): Set<String>? {
        val ids = HashSet<String>()
        var offset = 0
        while (true) {
            val live: LiveLibrary = session.current(ref) ?: return null
            val page = live.api.ids(offset, PAGE)
            page.items.forEach { if (it.isDeleted != true) ids += it.id }
            offset += page.items.size
            if (page.items.isEmpty() || offset >= page.total) return ids
        }
    }

    private companion object {
        const val PAGE = 1000
        const val PARALLEL = 6
    }
}
