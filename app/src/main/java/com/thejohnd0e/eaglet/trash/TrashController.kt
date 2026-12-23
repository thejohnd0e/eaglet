package com.thejohnd0e.eaglet.trash

import com.thejohnd0e.eaglet.eagle.EagleBuild
import com.thejohnd0e.eaglet.eagle.EagleException
import com.thejohnd0e.eaglet.eagle.Item
import com.thejohnd0e.eaglet.eagle.WriteResult
import com.thejohnd0e.eaglet.library.LibrarySession
import com.thejohnd0e.eaglet.library.LiveLibrary
import com.thejohnd0e.eaglet.library.SessionRef
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

enum class TrashResult {
    /** Eagle accepted the write, and reading again confirmed it. */
    DONE,

    /** Nothing was sent: the library or the file is no longer what the owner saw. */
    CHANGED,

    /** Nothing changed: there is no connection, or Eagle refused. */
    REFUSED,

    /** Nothing was sent: the trash was not tested on this build of Eagle. */
    UNSUPPORTED,

    /** The write was sent but its outcome cannot be confirmed. It must not be repeated. */
    UNKNOWN,

    /** Another operation is running, or there is nothing to undo. */
    IGNORED,
}

/** [done] are the files with a confirmed outcome. [failed] is the one where everything stopped with [result]. */
class TrashOutcome(val result: TrashResult, val done: List<Item> = emptyList(), val failed: Item? = null)

/**
 * The only place where Eaglet changes a library. Each confirmation by the owner means at most one write
 * per file. Files go one by one, and the first failed or unclear outcome stops the rest. Between the last
 * check and the write the library may still be switched on the PC: Eagle does not let a request name it.
 */
class TrashController(
    private val session: LibrarySession,
    private val now: () -> Long,
    /** How long undo is offered after a move, accessibility settings included. */
    val undoWindowMs: () -> Long = { UNDO_MS },
) {
    private class Last(val ref: SessionRef, val items: List<Item>, val until: Long)

    private var last: Last? = null

    /**
     * [items] are the items as the owner saw them in the confirmation. [isStopped] is checked between files,
     * [onProgress] gets the number already moved.
     */
    suspend fun confirm(
        ref: SessionRef,
        items: List<Item>,
        isStopped: () -> Boolean = { false },
        onProgress: (Int) -> Unit = {},
    ): TrashOutcome = exclusively {
        last = null
        each(items, isStopped, onProgress) { move(ref, it) }.also {
            if (it.done.isNotEmpty()) last = Last(ref, it.done, now() + undoWindowMs())
        }
    }

    /** Undoes only the last confirmed move, only in the same library and only once. */
    suspend fun undo(onProgress: (Int) -> Unit = {}): TrashOutcome = exclusively {
        val target = last ?: return@exclusively TrashOutcome(TrashResult.IGNORED)
        if (now() > target.until) {
            last = null
            return@exclusively TrashOutcome(TrashResult.IGNORED)
        }
        // Until something is sent, undo may be tried again, for example after a lost connection.
        verified(target.ref) { return@exclusively TrashOutcome(it, failed = target.items.first()) }
        last = null
        each(target.items, { false }, onProgress) { item ->
            // The usual list may lack a deleted item, so its absence is no obstacle.
            write(verified(target.ref) { return@each it }, item.id, deleted = false)
        }
    }

    /** Restores items picked in the trash: the same checks and one write per file. */
    suspend fun restore(ref: SessionRef, items: List<Item>, onProgress: (Int) -> Unit = {}): TrashOutcome = exclusively {
        last = null
        each(items, { false }, onProgress) { putBack(ref, it) }
    }

    private suspend fun putBack(ref: SessionRef, item: Item): TrashResult {
        val live = verified(ref) { return it }
        val fresh = try {
            if (live.api.build() !in verifiedBuilds) return TrashResult.UNSUPPORTED
            live.api.itemOrTrashed(item.id)
        } catch (_: EagleException) {
            return TrashResult.REFUSED
        }
        val isExpected = fresh != null && fresh.isDeleted == true && isSame(fresh, item) && live.visibility.isOpen(fresh)
        return if (isExpected) write(live, item.id, deleted = false) else TrashResult.CHANGED
    }

    private suspend fun move(ref: SessionRef, item: Item): TrashResult {
        val live = verified(ref) { return it }
        val fresh = try {
            if (live.api.build() !in verifiedBuilds) return TrashResult.UNSUPPORTED
            live.api.item(item.id)
        } catch (_: EagleException) {
            return TrashResult.REFUSED
        }
        if (fresh == null || !isSame(fresh, item) || !live.visibility.isVisible(fresh)) return TrashResult.CHANGED
        return write(live, item.id, deleted = true)
    }

    private suspend fun each(
        items: List<Item>,
        isStopped: () -> Boolean,
        onProgress: (Int) -> Unit,
        action: suspend (Item) -> TrashResult,
    ): TrashOutcome {
        val done = mutableListOf<Item>()
        for (item in items) {
            if (isStopped()) break
            val result = action(item)
            if (result != TrashResult.DONE) return TrashOutcome(result, done, item)
            done += item
            onProgress(done.size)
        }
        return TrashOutcome(TrashResult.DONE, done)
    }

    private suspend fun exclusively(block: suspend () -> TrashOutcome): TrashOutcome {
        if (!session.writes.tryLock()) return TrashOutcome(TrashResult.IGNORED)
        return try {
            block()
        } finally {
            session.writes.unlock()
        }
    }

    private suspend inline fun verified(ref: SessionRef, refuse: (TrashResult) -> Nothing): LiveLibrary {
        if (session.current(ref) == null) refuse(TrashResult.CHANGED)
        val isConfirmed = session.revalidate(ref)
        val live = session.current(ref) ?: refuse(TrashResult.CHANGED)
        if (!isConfirmed) refuse(TrashResult.REFUSED)
        return live
    }

    /** A write that has begun is followed to its reply: Eagle could not cancel it anyway. */
    private suspend fun write(live: LiveLibrary, id: String, deleted: Boolean): TrashResult {
        if (session.current(live.ref) == null) return TrashResult.CHANGED
        return withContext(NonCancellable) {
            when (live.api.setDeleted(id, deleted)) {
                WriteResult.REJECTED -> TrashResult.REFUSED
                WriteResult.UNKNOWN -> TrashResult.UNKNOWN
                WriteResult.ACCEPTED -> if (isApplied(live, id, deleted)) TrashResult.DONE else TrashResult.UNKNOWN
            }
        }
    }

    /**
     * Reading is safe to repeat. Eagle does not return items in the trash even by ID. Absence alone proves
     * nothing, but here Eagle has already returned this item with the deleted flag, and the library is
     * checked once more after the read.
     */
    private suspend fun isApplied(live: LiveLibrary, id: String, deleted: Boolean): Boolean {
        repeat(CHECKS) { attempt ->
            if (attempt > 0) delay(CHECK_PAUSE_MS)
            val isDeleted = try {
                live.api.item(id).let { if (it == null) true else it.isDeleted }
            } catch (_: EagleException) {
                null
            }
            if (isDeleted == deleted) return session.revalidate(live.ref)
        }
        return false
    }

    /** Without `lastModified`: Eagle changes it by itself, even a few seconds after an undo. */
    private fun isSame(fresh: Item, seen: Item) = fresh.name == seen.name && fresh.ext == seen.ext &&
        fresh.size == seen.size && fresh.mtime == seen.mtime && fresh.btime == seen.btime &&
        fresh.modificationTime == seen.modificationTime

    companion object {
        const val UNDO_MS = 8_000L

        /** Builds on which moving to the trash and restoring were checked live. */
        val verifiedBuilds = setOf(EagleBuild("4.0.0", "20260401"))
        private const val CHECKS = 3
        private const val CHECK_PAUSE_MS = 300L
    }
}
