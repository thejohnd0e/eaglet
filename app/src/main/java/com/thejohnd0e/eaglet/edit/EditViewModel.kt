package com.thejohnd0e.eaglet.edit

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.thejohnd0e.eaglet.R
import com.thejohnd0e.eaglet.eagle.Folder
import com.thejohnd0e.eaglet.eagle.Item
import com.thejohnd0e.eaglet.gallery.GalleryViewModel
import com.thejohnd0e.eaglet.gallery.fileName
import com.thejohnd0e.eaglet.gallery.filesText
import com.thejohnd0e.eaglet.library.ConnectionState
import com.thejohnd0e.eaglet.library.Problem
import com.thejohnd0e.eaglet.library.SessionRef
import com.thejohnd0e.eaglet.library.leaving
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface EditStep {
    /** The owner has not decided yet. */
    data class Asking(val ref: SessionRef, val items: List<Item>, val fromViewer: Boolean) : EditStep

    /** The owner is choosing a folder. A file leaves the folders in [leaving]. */
    data class Choosing(val ref: SessionRef, val items: List<Item>, val fromViewer: Boolean, val leaving: Set<String>) : EditStep

    data class Busy(val done: Int, val total: Int, @param:StringRes val progress: Int, val canStop: Boolean = false) : EditStep

    /** [folder] is where the files went, `null` for the trash. */
    data class Undoable(
        val ref: SessionRef,
        val items: List<Item>,
        val fromViewer: Boolean,
        val folder: String? = null,
        val isMove: Boolean = false,
    ) : EditStep

    data class Restored(val count: Int) : EditStep

    /** [summary] is how many files were done, [name] is the one it stopped at. */
    data class Message(@param:StringRes val summary: Int?, val done: Int, val total: Int, @param:StringRes val text: Int, val name: String) :
        EditStep
}

data class BinState(
    val ref: SessionRef? = null,
    val items: List<Item> = emptyList(),
    val picked: Set<String> = emptySet(),
    val isLoading: Boolean = false,
    val problem: Problem? = null,
)

class EditViewModel(
    private val controller: EditController,
    private val contents: TrashBin,
    val gallery: GalleryViewModel,
) : ViewModel() {
    private val mutableBin = MutableStateFlow(BinState())
    val bin: StateFlow<BinState> = mutableBin.asStateFlow()
    private var loading: Job? = null

    private val mutableStep = MutableStateFlow<EditStep?>(null)
    val step: StateFlow<EditStep?> = mutableStep.asStateFlow()
    val undoWindowMs: Long get() = controller.undoWindowMs()

    @Volatile
    private var isStopped = false

    private var movedAt: Long? = null

    /** Asks the owner, or goes on at once when the preferences say so. The checks before each write are the same. */
    fun ask(ref: SessionRef, items: List<Item>, fromViewer: Boolean) {
        if (mutableStep.value is EditStep.Busy || items.isEmpty()) return
        val isAtOnce = gallery.ui.value.view.trashesAtOnce
        // The viewer already shows the next file under the same button: the second tap of a double tap is not meant for it.
        if (isAtOnce && fromViewer && movedAt?.let { controller.now() - it in 0 until DOUBLE_TAP_MS } == true) return
        mutableStep.value = EditStep.Asking(ref, items, fromViewer)
        if (isAtOnce) confirm()
    }

    /** An operation that has begun cannot be dismissed: the reply comes first. */
    fun close() {
        if (mutableStep.value !is EditStep.Busy) mutableStep.value = null
    }

    /** Stop after the current file. */
    fun stop() {
        isStopped = true
    }

    fun confirm() {
        val asked = mutableStep.value as? EditStep.Asking ?: return
        val total = asked.items.size
        isStopped = false
        mutableStep.value = EditStep.Busy(0, total, R.string.trash_progress, canStop = true)
        viewModelScope.launch {
            val outcome = controller.trash(asked.ref, asked.items, { isStopped }) {
                mutableStep.value = EditStep.Busy(it, total, R.string.trash_progress, canStop = true)
            }
            val moved = outcome.done
            if (moved.isNotEmpty()) {
                movedAt = controller.now()
                gallery.drop(moved)
            }
            if (outcome.result != EditResult.DONE) gallery.refresh()
            mutableStep.value = when (outcome.result) {
                EditResult.DONE -> if (moved.isEmpty()) null else EditStep.Undoable(asked.ref, moved, asked.fromViewer)
                EditResult.IGNORED -> null
                else -> EditStep.Message(
                    summary = when {
                        moved.isNotEmpty() -> R.string.trash_part
                        outcome.result != EditResult.UNKNOWN -> R.string.trash_nothing
                        else -> null
                    },
                    done = moved.size,
                    total = total,
                    text = reason(outcome.result),
                    name = outcome.failed?.let(::fileName).orEmpty(),
                )
            }
        }
    }

    /** Opens the list of folders. What the files leave is settled now: the section may change before the choice. */
    fun choose(ref: SessionRef, items: List<Item>, fromViewer: Boolean) {
        if (mutableStep.value is EditStep.Busy || items.isEmpty()) return
        val shown = gallery.ui.value
        mutableStep.value = EditStep.Choosing(ref, items, fromViewer, shown.selection.leaving(shown.tree))
    }

    /** Nothing is lost and undo is offered, so there is no question. */
    fun file(folder: Folder) {
        val asked = mutableStep.value as? EditStep.Choosing ?: return
        val total = asked.items.size
        isStopped = false
        mutableStep.value = EditStep.Busy(0, total, R.string.folder_progress, canStop = true)
        gallery.used(folder.id)
        viewModelScope.launch {
            val outcome = controller.file(asked.ref, asked.items, folder.id, asked.leaving, { isStopped }) {
                mutableStep.value = EditStep.Busy(it, total, R.string.folder_progress, canStop = true)
            }
            val filed = outcome.done
            if (filed.isNotEmpty()) gallery.refile(filed)
            if (outcome.result != EditResult.DONE) gallery.refresh()
            mutableStep.value = when (outcome.result) {
                EditResult.DONE -> when {
                    filed.isNotEmpty() -> EditStep.Undoable(asked.ref, filed, asked.fromViewer, folder.name, asked.leaving.isNotEmpty())
                    isStopped -> null
                    else -> EditStep.Message(null, 0, total, R.string.folder_already, folder.name)
                }
                EditResult.IGNORED -> null
                else -> EditStep.Message(
                    summary = when {
                        filed.isNotEmpty() -> R.string.folder_part
                        outcome.result != EditResult.UNKNOWN -> R.string.trash_nothing
                        else -> null
                    },
                    done = filed.size,
                    total = total,
                    text = folderReason(outcome.result),
                    name = outcome.failed?.let(::fileName).orEmpty(),
                )
            }
        }
    }

    fun undo(onRestored: (String) -> Unit) {
        val moved = mutableStep.value as? EditStep.Undoable ?: return
        val total = moved.items.size
        val isFiled = moved.folder != null
        val progress = if (isFiled) R.string.folder_progress else R.string.trash_undo_progress
        mutableStep.value = EditStep.Busy(0, total, progress)
        viewModelScope.launch {
            val outcome = controller.undo { mutableStep.value = EditStep.Busy(it, total, progress) }
            val back = outcome.done
            val single = back.singleOrNull()?.takeIf { moved.fromViewer }
            when {
                single != null -> if (isFiled) gallery.refile(single, onRestored) else gallery.restore(single, onRestored)
                back.isNotEmpty() -> if (isFiled) gallery.refile(back) else gallery.restore(back)
            }
            if (outcome.result != EditResult.DONE) gallery.refresh()
            mutableStep.value = if (outcome.result == EditResult.DONE) {
                null
            } else {
                EditStep.Message(
                    summary = if (back.isEmpty()) null else if (isFiled) R.string.folder_undo_part else R.string.trash_undo_part,
                    done = back.size,
                    total = total,
                    text = when {
                        outcome.result == EditResult.UNKNOWN -> if (isFiled) R.string.folder_unknown else R.string.trash_unknown
                        isFiled -> R.string.folder_undo_failed
                        else -> R.string.trash_undo_failed
                    },
                    name = outcome.failed?.let(::fileName).orEmpty(),
                )
            }
        }
    }

    /** Reads the trash again. The old list stays on screen until the new one is ready. */
    fun openBin(ref: SessionRef) {
        loading?.cancel()
        mutableBin.update { (if (it.ref == ref) it else BinState(ref)).copy(isLoading = true, problem = null) }
        loading = viewModelScope.launch {
            contents.items(ref).collect { page ->
                mutableBin.update {
                    if (it.ref != ref) return@update it
                    val items = if (page.isLoading && it.items.size > page.items.size) it.items else page.items
                    val ids = items.mapTo(HashSet()) { item -> item.id }
                    it.copy(items = items, picked = it.picked intersect ids, isLoading = page.isLoading, problem = page.problem)
                }
            }
        }
    }

    fun toggleInBin(id: String) = mutableBin.update {
        it.copy(picked = if (id in it.picked) it.picked - id else it.picked + id)
    }

    fun clearInBin() = mutableBin.update { it.copy(picked = emptySet()) }

    /** Restores what is picked in the trash. Nothing is lost, so there is no question. */
    fun restorePicked() {
        val shown = mutableBin.value
        val ref = shown.ref ?: return
        val items = shown.items.filter { it.id in shown.picked }
        if (items.isEmpty() || mutableStep.value is EditStep.Busy) return
        mutableStep.value = EditStep.Busy(0, items.size, R.string.trash_undo_progress)
        viewModelScope.launch {
            val outcome = controller.restore(ref, items) { mutableStep.value = EditStep.Busy(it, items.size, R.string.trash_undo_progress) }
            val back = outcome.done.mapTo(HashSet()) { it.id }
            if (back.isNotEmpty()) gallery.restore(outcome.done.map { it.copy(isDeleted = false) })
            mutableBin.update {
                if (it.ref != ref) it else it.copy(items = it.items.filter { item -> item.id !in back }, picked = it.picked - back)
            }
            if (outcome.result != EditResult.DONE) {
                gallery.refresh()
                if (mutableBin.value.ref == ref) openBin(ref)
            }
            mutableStep.value = when (outcome.result) {
                EditResult.DONE -> EditStep.Restored(back.size)
                EditResult.IGNORED -> null
                else -> EditStep.Message(
                    summary = when {
                        back.isNotEmpty() -> R.string.trash_undo_part
                        outcome.result != EditResult.UNKNOWN -> R.string.trash_nothing
                        else -> null
                    },
                    done = back.size,
                    total = items.size,
                    text = reason(outcome.result),
                    name = outcome.failed?.let(::fileName).orEmpty(),
                )
            }
        }
    }

    /** The library changed: the question, the undo and the trash belonged to the former one. */
    fun follow(ref: SessionRef) {
        if (mutableBin.value.ref != ref) {
            loading?.cancel()
            mutableBin.value = BinState()
        }
        val current = when (val step = mutableStep.value) {
            is EditStep.Asking -> step.ref
            is EditStep.Choosing -> step.ref
            is EditStep.Undoable -> step.ref
            else -> return
        }
        if (current != ref) mutableStep.value = null
    }

    @StringRes
    private fun reason(result: EditResult): Int = when (result) {
        EditResult.CHANGED -> R.string.trash_changed
        EditResult.UNSUPPORTED -> R.string.trash_unsupported
        EditResult.UNKNOWN -> R.string.trash_unknown
        else -> R.string.trash_refused
    }

    @StringRes
    private fun folderReason(result: EditResult): Int = when (result) {
        EditResult.CHANGED -> R.string.folder_changed
        EditResult.UNSUPPORTED -> R.string.folder_unsupported
        EditResult.UNKNOWN -> R.string.folder_unknown
        else -> R.string.trash_refused
    }

    private companion object {
        const val DOUBLE_TAP_MS = 500L
    }
}

/** The question, waiting for the reply, the notice with undo and the reasons for a refusal, over the grid and the viewer. */
@Composable
internal fun EditLayer(vm: EditViewModel, state: ConnectionState.Ready, onRestored: (String) -> Unit) {
    val step by vm.step.collectAsStateWithLifecycle()
    LaunchedEffect(state.ref) { vm.follow(state.ref) }
    when (val current = step) {
        null -> Unit
        is EditStep.Asking -> AlertDialog(
            onDismissRequest = vm::close,
            title = { Text(stringResource(R.string.trash_question)) },
            text = {
                val count = current.items.size
                Text(
                    if (count == 1) {
                        stringResource(R.string.trash_consequence, fileName(current.items.single()), state.libraryName)
                    } else {
                        stringResource(R.string.trash_consequence_many, stringResource(filesText(count), count), state.libraryName)
                    },
                )
            },
            confirmButton = {
                TextButton(vm::confirm, Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.action_trash), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(vm::close, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.action_cancel)) } },
        )
        is EditStep.Choosing -> FolderPicker(vm.gallery, current.items.size, current.leaving.isNotEmpty(), vm::file, vm::close)
        is EditStep.Busy -> {
            // A long run must not end because the device went to sleep.
            if (current.total > 1) KeepAwake()
            Notice(action = if (current.canStop && current.total > 1) ({ NoticeButton(R.string.trash_stop, vm::stop) }) else null) {
                Text(if (current.total == 1) stringResource(R.string.trash_busy) else stringResource(current.progress, current.done, current.total))
            }
        }
        is EditStep.Undoable -> {
            LaunchedEffect(current) {
                delay(vm.undoWindowMs)
                vm.close()
            }
            Notice(action = { NoticeButton(R.string.trash_undo) { vm.undo(onRestored) } }) {
                val count = current.items.size
                val files = stringResource(filesText(count), count)
                Text(
                    when {
                        current.folder != null ->
                            stringResource(if (current.isMove) R.string.folder_moved else R.string.folder_added, files, current.folder)
                        count == 1 -> stringResource(R.string.trash_done)
                        else -> stringResource(R.string.trash_done_many, files)
                    },
                )
            }
        }
        is EditStep.Restored -> {
            LaunchedEffect(current) {
                delay(vm.undoWindowMs / 2)
                vm.close()
            }
            Notice { Text(stringResource(R.string.trash_restored, stringResource(filesText(current.count), current.count))) }
        }
        is EditStep.Message -> AlertDialog(
            onDismissRequest = vm::close,
            text = {
                val summary = current.summary?.let { stringResource(it, current.done, current.total) + "\n\n" }.orEmpty()
                Text(summary + stringResource(current.text, current.name))
            },
            confirmButton = { TextButton(vm::close) { Text(stringResource(R.string.action_close)) } },
        )
    }
}

@Composable
private fun KeepAwake() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}

@Composable
private fun NoticeButton(@StringRes text: Int, onClick: () -> Unit) =
    TextButton(onClick, Modifier.heightIn(min = 48.dp)) { Text(stringResource(text), color = MaterialTheme.colorScheme.inversePrimary) }

@Composable
private fun Notice(action: @Composable (() -> Unit)? = null, text: @Composable () -> Unit) =
    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(8.dp).padding(bottom = 72.dp), Alignment.BottomCenter) {
        Snackbar(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, action = action, content = text)
    }
