package com.thejohnd0e.eaglet.trash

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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.thejohnd0e.eaglet.R
import com.thejohnd0e.eaglet.eagle.Item
import com.thejohnd0e.eaglet.gallery.GalleryViewModel
import com.thejohnd0e.eaglet.gallery.fileName
import com.thejohnd0e.eaglet.gallery.filesText
import com.thejohnd0e.eaglet.library.ConnectionState
import com.thejohnd0e.eaglet.library.Problem
import com.thejohnd0e.eaglet.library.SessionRef
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface TrashStep {
    /** The owner has not decided yet. */
    data class Asking(val ref: SessionRef, val items: List<Item>, val fromViewer: Boolean) : TrashStep

    data class Busy(val done: Int, val total: Int, val isUndo: Boolean) : TrashStep

    data class Undoable(val ref: SessionRef, val items: List<Item>, val fromViewer: Boolean) : TrashStep

    data class Restored(val count: Int) : TrashStep

    /** [summary] is how many files were done, [name] is the one it stopped at. */
    data class Message(@param:StringRes val summary: Int?, val done: Int, val total: Int, @param:StringRes val text: Int, val name: String) :
        TrashStep
}

data class BinState(
    val ref: SessionRef? = null,
    val items: List<Item> = emptyList(),
    val picked: Set<String> = emptySet(),
    val isLoading: Boolean = false,
    val problem: Problem? = null,
)

class TrashViewModel(
    private val controller: TrashController,
    private val contents: TrashBin,
    private val gallery: GalleryViewModel,
) : ViewModel() {
    private val mutableBin = MutableStateFlow(BinState())
    val bin: StateFlow<BinState> = mutableBin.asStateFlow()
    private var loading: Job? = null

    private val mutableStep = MutableStateFlow<TrashStep?>(null)
    val step: StateFlow<TrashStep?> = mutableStep.asStateFlow()
    val undoWindowMs: Long get() = controller.undoWindowMs()

    @Volatile
    private var isStopped = false

    private var movedAt: Long? = null

    /** Asks the owner, or goes on at once when the preferences say so. The checks before each write are the same. */
    fun ask(ref: SessionRef, items: List<Item>, fromViewer: Boolean) {
        if (mutableStep.value is TrashStep.Busy || items.isEmpty()) return
        val isAtOnce = gallery.ui.value.view.trashesAtOnce
        // The viewer already shows the next file under the same button: the second tap of a double tap is not meant for it.
        if (isAtOnce && fromViewer && movedAt?.let { controller.now() - it in 0 until DOUBLE_TAP_MS } == true) return
        mutableStep.value = TrashStep.Asking(ref, items, fromViewer)
        if (isAtOnce) confirm()
    }

    /** An operation that has begun cannot be dismissed: the reply comes first. */
    fun close() {
        if (mutableStep.value !is TrashStep.Busy) mutableStep.value = null
    }

    /** Stop after the current file. */
    fun stop() {
        isStopped = true
    }

    fun confirm() {
        val asked = mutableStep.value as? TrashStep.Asking ?: return
        val total = asked.items.size
        isStopped = false
        mutableStep.value = TrashStep.Busy(0, total, isUndo = false)
        viewModelScope.launch {
            val outcome = controller.confirm(asked.ref, asked.items, { isStopped }) {
                mutableStep.value = TrashStep.Busy(it, total, isUndo = false)
            }
            val moved = outcome.done
            if (moved.isNotEmpty()) {
                movedAt = controller.now()
                gallery.drop(moved)
            }
            if (outcome.result != TrashResult.DONE) gallery.refresh()
            mutableStep.value = when (outcome.result) {
                TrashResult.DONE -> if (moved.isEmpty()) null else TrashStep.Undoable(asked.ref, moved, asked.fromViewer)
                TrashResult.IGNORED -> null
                else -> TrashStep.Message(
                    summary = when {
                        moved.isNotEmpty() -> R.string.trash_part
                        outcome.result != TrashResult.UNKNOWN -> R.string.trash_nothing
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

    fun undo(onRestored: (String) -> Unit) {
        val moved = mutableStep.value as? TrashStep.Undoable ?: return
        val total = moved.items.size
        mutableStep.value = TrashStep.Busy(0, total, isUndo = true)
        viewModelScope.launch {
            val outcome = controller.undo { mutableStep.value = TrashStep.Busy(it, total, isUndo = true) }
            val back = outcome.done
            if (moved.fromViewer && back.size == 1) gallery.restore(back.single(), onRestored) else if (back.isNotEmpty()) gallery.restore(back)
            if (outcome.result != TrashResult.DONE) gallery.refresh()
            mutableStep.value = if (outcome.result == TrashResult.DONE) {
                null
            } else {
                TrashStep.Message(
                    summary = if (back.isEmpty()) null else R.string.trash_undo_part,
                    done = back.size,
                    total = total,
                    text = if (outcome.result == TrashResult.UNKNOWN) R.string.trash_unknown else R.string.trash_undo_failed,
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
        if (items.isEmpty() || mutableStep.value is TrashStep.Busy) return
        mutableStep.value = TrashStep.Busy(0, items.size, isUndo = true)
        viewModelScope.launch {
            val outcome = controller.restore(ref, items) { mutableStep.value = TrashStep.Busy(it, items.size, isUndo = true) }
            val back = outcome.done.mapTo(HashSet()) { it.id }
            if (back.isNotEmpty()) gallery.restore(outcome.done.map { it.copy(isDeleted = false) })
            mutableBin.update {
                if (it.ref != ref) it else it.copy(items = it.items.filter { item -> item.id !in back }, picked = it.picked - back)
            }
            if (outcome.result != TrashResult.DONE) {
                gallery.refresh()
                if (mutableBin.value.ref == ref) openBin(ref)
            }
            mutableStep.value = when (outcome.result) {
                TrashResult.DONE -> TrashStep.Restored(back.size)
                TrashResult.IGNORED -> null
                else -> TrashStep.Message(
                    summary = when {
                        back.isNotEmpty() -> R.string.trash_undo_part
                        outcome.result != TrashResult.UNKNOWN -> R.string.trash_nothing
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
            is TrashStep.Asking -> step.ref
            is TrashStep.Undoable -> step.ref
            else -> return
        }
        if (current != ref) mutableStep.value = null
    }

    @StringRes
    private fun reason(result: TrashResult): Int = when (result) {
        TrashResult.CHANGED -> R.string.trash_changed
        TrashResult.UNSUPPORTED -> R.string.trash_unsupported
        TrashResult.UNKNOWN -> R.string.trash_unknown
        else -> R.string.trash_refused
    }

    private companion object {
        const val DOUBLE_TAP_MS = 500L
    }
}

/** The question, waiting for the reply, the notice with undo and the reasons for a refusal, over the grid and the viewer. */
@Composable
internal fun TrashLayer(vm: TrashViewModel, state: ConnectionState.Ready, onRestored: (String) -> Unit) {
    val step by vm.step.collectAsStateWithLifecycle()
    LaunchedEffect(state.ref) { vm.follow(state.ref) }
    when (val current = step) {
        null -> Unit
        is TrashStep.Asking -> AlertDialog(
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
        is TrashStep.Busy -> {
            val canStop = current.total > 1 && !current.isUndo
            Notice(action = if (canStop) ({ NoticeButton(R.string.trash_stop, vm::stop) }) else null) {
                val progress = if (current.isUndo) R.string.trash_undo_progress else R.string.trash_progress
                Text(if (current.total == 1) stringResource(R.string.trash_busy) else stringResource(progress, current.done, current.total))
            }
        }
        is TrashStep.Undoable -> {
            LaunchedEffect(current) {
                delay(vm.undoWindowMs)
                vm.close()
            }
            Notice(action = { NoticeButton(R.string.trash_undo) { vm.undo(onRestored) } }) {
                val count = current.items.size
                Text(
                    if (count == 1) {
                        stringResource(R.string.trash_done)
                    } else {
                        stringResource(R.string.trash_done_many, stringResource(filesText(count), count))
                    },
                )
            }
        }
        is TrashStep.Restored -> {
            LaunchedEffect(current) {
                delay(vm.undoWindowMs / 2)
                vm.close()
            }
            Notice { Text(stringResource(R.string.trash_restored, stringResource(filesText(current.count), current.count))) }
        }
        is TrashStep.Message -> AlertDialog(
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
private fun NoticeButton(@StringRes text: Int, onClick: () -> Unit) =
    TextButton(onClick, Modifier.heightIn(min = 48.dp)) { Text(stringResource(text), color = MaterialTheme.colorScheme.inversePrimary) }

@Composable
private fun Notice(action: @Composable (() -> Unit)? = null, text: @Composable () -> Unit) =
    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(8.dp).padding(bottom = 72.dp), Alignment.BottomCenter) {
        Snackbar(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, action = action, content = text)
    }
