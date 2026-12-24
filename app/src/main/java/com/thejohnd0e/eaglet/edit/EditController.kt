package com.thejohnd0e.eaglet.edit

import com.thejohnd0e.eaglet.eagle.EagleApi
import com.thejohnd0e.eaglet.eagle.EagleBuild
import com.thejohnd0e.eaglet.eagle.EagleException
import com.thejohnd0e.eaglet.eagle.Item
import com.thejohnd0e.eaglet.eagle.WriteResult
import com.thejohnd0e.eaglet.library.LibrarySession
import com.thejohnd0e.eaglet.library.LiveLibrary
import com.thejohnd0e.eaglet.library.SessionRef
import com.thejohnd0e.eaglet.library.findFolder
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

enum class EditResult {
    /** Eagle accepted the write, and reading again confirmed it. */
    DONE,

    /** Nothing was sent: the library or the file is no longer what the owner saw. */
    CHANGED,

    /** Nothing changed: there is no connection, or Eagle refused. */
    REFUSED,

    /** Nothing was sent: such a change was not tested on this build of Eagle. */
    UNSUPPORTED,

    /** The write was sent but its outcome cannot be confirmed. It must not be repeated. */
    UNKNOWN,

    /** Another operation is running, or there is nothing to undo. */
    IGNORED,
}

/**
 * [done] are the files whose change is confirmed, as they are now. [failed] is the one where everything stopped with
 * [result].
 */
class EditOutcome(val result: EditResult, val done: List<Item> = emptyList(), val failed: Item? = null)

/**
 * The only place where Eaglet changes a library. Each request of the owner means at most one write per file. Files go
 * one by one, and the first failed or unclear outcome stops the rest. Between the last check and the write the library
 * may still be switched on the PC: Eagle does not let a request name it.
 */
class EditController(
    private val session: LibrarySession,
    val now: () -> Long,
    /** How long undo is offered after a change, accessibility settings included. */
    val undoWindowMs: () -> Long = { UNDO_MS },
) {
    /** A confirmed change. [folders] are the former ones, `null` when the file went to the trash. */
    private class Change(val item: Item, val folders: List<String>? = null)

    private class Last(val ref: SessionRef, val changes: List<Change>, val until: Long)

    private var last: Last? = null

    /**
     * Moves [items] to the trash. They are the items as the owner saw them when asking for it. [isStopped] is checked
     * between files, [onProgress] gets the number already done.
     */
    suspend fun trash(
        ref: SessionRef,
        items: List<Item>,
        isStopped: () -> Boolean = { false },
        onProgress: (Int) -> Unit = {},
    ): EditOutcome = exclusively {
        val changes = mutableListOf<Change>()
        val outcome = each(items, isStopped, onProgress) { item ->
            discard(ref, item).also { if (it == EditResult.DONE) changes += Change(item) }
        }
        finish(ref, outcome, changes)
    }

    /**
     * Puts [items] into the folder [target] and takes them out of [leaving]. Their other folders stay. Files that are
     * already where they should be are passed over without a write and are not in [EditOutcome.done].
     */
    suspend fun file(
        ref: SessionRef,
        items: List<Item>,
        target: String,
        leaving: Set<String>,
        isStopped: () -> Boolean = { false },
        onProgress: (Int) -> Unit = {},
    ): EditOutcome = exclusively {
        val changes = mutableListOf<Change>()
        val outcome = each(items, isStopped, onProgress) { item ->
            val folders = (item.folders.filter { it !in leaving } + target).distinct()
            if (folders.toSet() == item.folders.toSet()) return@each EditResult.DONE
            refile(ref, item, folders, target).also {
                if (it == EditResult.DONE) changes += Change(item.copy(folders = folders), item.folders)
            }
        }
        finish(ref, outcome, changes)
    }

    private fun finish(ref: SessionRef, outcome: EditOutcome, changes: List<Change>): EditOutcome {
        last = if (changes.isEmpty()) null else Last(ref, changes, now() + undoWindowMs())
        return EditOutcome(outcome.result, changes.map { it.item }, outcome.failed)
    }

    /** Undoes only the last change, only in the same library and only once. */
    suspend fun undo(onProgress: (Int) -> Unit = {}): EditOutcome = exclusively {
        val target = last ?: return@exclusively EditOutcome(EditResult.IGNORED)
        if (now() > target.until) {
            last = null
            return@exclusively EditOutcome(EditResult.IGNORED)
        }
        // Until something is sent, undo may be tried again, for example after a lost connection.
        verified(target.ref) { return@exclusively EditOutcome(it, failed = target.changes.first().item) }
        last = null
        val changes = target.changes.associateBy { it.item.id }
        val outcome = each(target.changes.map { it.item }, { false }, onProgress) { item ->
            val before = changes.getValue(item.id).folders
            if (before != null) {
                refile(target.ref, item, before)
            } else {
                // The usual list may lack a deleted item, so its absence is no obstacle.
                discard(verified(target.ref) { return@each it }, item.id, isDeleted = false)
            }
        }
        EditOutcome(outcome.result, outcome.done.map { item -> changes.getValue(item.id).folders?.let { item.copy(folders = it) } ?: item }, outcome.failed)
    }

    /** Restores items picked in the trash: the same checks and one write per file. */
    suspend fun restore(ref: SessionRef, items: List<Item>, onProgress: (Int) -> Unit = {}): EditOutcome = exclusively {
        last = null
        each(items, { false }, onProgress) { putBack(ref, it) }
    }

    private suspend fun putBack(ref: SessionRef, item: Item): EditResult {
        val live = verified(ref) { return it }
        val fresh = read(live, { return it }) { itemOrTrashed(item.id) }
        val isExpected = fresh != null && fresh.isDeleted == true && isSame(fresh, item) && live.visibility.isOpen(fresh)
        return if (isExpected) discard(live, item.id, isDeleted = false) else EditResult.CHANGED
    }

    private suspend fun discard(ref: SessionRef, item: Item): EditResult {
        val live = verified(ref) { return it }
        val fresh = read(live, { return it }) { item(item.id) }
        if (fresh == null || !isSame(fresh, item) || !live.visibility.isVisible(fresh)) return EditResult.CHANGED
        return discard(live, item.id, isDeleted = true)
    }

    /**
     * Eagle does not return items in the trash even by ID. Absence alone proves nothing, but here Eagle has already
     * returned this item with the deleted flag.
     */
    private suspend fun discard(live: LiveLibrary, id: String, isDeleted: Boolean) =
        write(live, id, { if (it == null) isDeleted else it.isDeleted == isDeleted }) { setDeleted(id, isDeleted) }

    /** [target] must still be a folder that is not locked. */
    private suspend fun refile(ref: SessionRef, item: Item, folders: List<String>, target: String? = null): EditResult {
        val live = verified(ref) { return it }
        val fresh = read(live, { return it }) { item(item.id) }
        val isExpected = fresh != null && isSame(fresh, item) && live.visibility.isVisible(fresh) &&
            fresh.folders.toSet() == item.folders.toSet()
        val isKnown = target == null || findFolder(live.visibility.visibleTree(live.info.folders), target) != null
        if (!isExpected || !isKnown || !live.visibility.isOpen(item.copy(folders = folders))) return EditResult.CHANGED
        val wanted = folders.toSet()
        return write(live, item.id, { it?.folders?.toSet() == wanted }) { setFolders(item.id, folders) }
    }

    private suspend fun each(
        items: List<Item>,
        isStopped: () -> Boolean,
        onProgress: (Int) -> Unit,
        action: suspend (Item) -> EditResult,
    ): EditOutcome {
        val done = mutableListOf<Item>()
        for (item in items) {
            if (isStopped()) break
            val result = action(item)
            if (result != EditResult.DONE) return EditOutcome(result, done, item)
            done += item
            onProgress(done.size)
        }
        return EditOutcome(EditResult.DONE, done)
    }

    private suspend fun exclusively(block: suspend () -> EditOutcome): EditOutcome {
        if (!session.writes.tryLock()) return EditOutcome(EditResult.IGNORED)
        return try {
            block()
        } finally {
            session.writes.unlock()
        }
    }

    private suspend inline fun verified(ref: SessionRef, refuse: (EditResult) -> Nothing): LiveLibrary {
        if (session.current(ref) == null) refuse(EditResult.CHANGED)
        val isConfirmed = session.revalidate(ref)
        val live = session.current(ref) ?: refuse(EditResult.CHANGED)
        if (!isConfirmed) refuse(EditResult.REFUSED)
        return live
    }

    /** The item as Eagle has it right before the write. */
    private suspend inline fun read(live: LiveLibrary, refuse: (EditResult) -> Nothing, request: EagleApi.() -> Item?): Item? = try {
        if (live.api.build() !in verifiedBuilds) refuse(EditResult.UNSUPPORTED)
        live.api.request()
    } catch (_: EagleException) {
        refuse(EditResult.REFUSED)
    }

    /** A write that has begun is followed to its reply: Eagle could not cancel it anyway. */
    private suspend fun write(
        live: LiveLibrary,
        id: String,
        isApplied: (Item?) -> Boolean,
        send: suspend EagleApi.() -> WriteResult,
    ): EditResult {
        if (session.current(live.ref) == null) return EditResult.CHANGED
        return withContext(NonCancellable) {
            when (live.api.send()) {
                WriteResult.REJECTED -> EditResult.REFUSED
                WriteResult.UNKNOWN -> EditResult.UNKNOWN
                WriteResult.ACCEPTED -> if (confirm(live, id, isApplied)) EditResult.DONE else EditResult.UNKNOWN
            }
        }
    }

    /** Reading is safe to repeat. The library is checked once more after the read. */
    private suspend fun confirm(live: LiveLibrary, id: String, isApplied: (Item?) -> Boolean): Boolean {
        repeat(CHECKS) { attempt ->
            if (attempt > 0) delay(CHECK_PAUSE_MS)
            val isDone = try {
                isApplied(live.api.item(id))
            } catch (_: EagleException) {
                false
            }
            if (isDone) return session.revalidate(live.ref)
        }
        return false
    }

    /** Without `lastModified`: Eagle changes it by itself, even a few seconds after an undo. */
    private fun isSame(fresh: Item, seen: Item) = fresh.name == seen.name && fresh.ext == seen.ext &&
        fresh.size == seen.size && fresh.mtime == seen.mtime && fresh.btime == seen.btime &&
        fresh.modificationTime == seen.modificationTime

    companion object {
        const val UNDO_MS = 8_000L

        /** Builds on which these changes and undoing them were checked live. */
        val verifiedBuilds = setOf(EagleBuild("4.0.0", "20260401"))
        private const val CHECKS = 3
        private const val CHECK_PAUSE_MS = 300L
    }
}
