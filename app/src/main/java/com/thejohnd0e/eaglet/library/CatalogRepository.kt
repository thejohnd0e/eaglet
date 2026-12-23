package com.thejohnd0e.eaglet.library

import com.thejohnd0e.eaglet.eagle.EagleException
import com.thejohnd0e.eaglet.eagle.Item
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

enum class CatalogPhase {
    LOADING,
    COMPLETE,

    /** The walk is over, but some items may be missing: a failure, a repeated page or changes on the PC. */
    INCOMPLETE,
}

/**
 * [items] are only the visible items without repeats, in the order of Eagle's replies. [total] is how many items Eagle
 * counted, hidden ones included: it is only for comparison and is never shown.
 */
data class CatalogState(val items: List<Item>, val phase: CatalogPhase, val problem: Problem? = null, val total: Int = 0)

class CatalogRepository(private val session: LibrarySession) {

    /**
     * The first page is given at once, the others are read one after another. The flow ends without a
     * final state when [ref] is outdated: what was shown for it must go.
     */
    fun catalog(ref: SessionRef): Flow<CatalogState> = flow {
        val seen = HashSet<String>()
        val visible = ArrayList<Item>()
        var offset = 0
        var total = 0
        var isWhole = false
        while (true) {
            val api = (session.current(ref) ?: return@flow).api
            val page = try {
                api.page(offset, if (offset == 0) FIRST_PAGE else NEXT_PAGE)
            } catch (e: EagleException) {
                if (session.current(ref) == null) return@flow
                emit(CatalogState(visible.toList(), CatalogPhase.INCOMPLETE, problemOf(e)))
                return@flow
            }
            // The reply may have come after the library changed.
            val live = session.current(ref) ?: return@flow
            total = page.total
            offset += page.items.size
            val fresh = page.items.filter { seen.add(it.id) }
            fresh.filterTo(visible, live.visibility::isVisible)
            if (offset >= total) {
                isWhole = seen.size == total
                break
            }
            // An empty or fully repeated page: going on would never end.
            if (fresh.isEmpty()) break
            emit(CatalogState(visible.toList(), CatalogPhase.LOADING))
        }
        val isConfirmed = session.revalidate(ref)
        if (session.current(ref) == null) return@flow
        emit(CatalogState(visible.toList(), if (isWhole && isConfirmed) CatalogPhase.COMPLETE else CatalogPhase.INCOMPLETE, total = total))
    }

    /** How many items Eagle has now. `null` when that is unknown or [ref] is outdated. */
    suspend fun total(ref: SessionRef): Int? {
        val api = (session.current(ref) ?: return null).api
        val total = try {
            api.page(0, 1).total
        } catch (_: EagleException) {
            return null
        }
        return total.takeIf { session.current(ref) != null }
    }

    private companion object {
        const val FIRST_PAGE = 200
        const val NEXT_PAGE = 1000
    }
}
