package com.thejohnd0e.eaglet.viewer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.thejohnd0e.eaglet.eagle.Item
import com.thejohnd0e.eaglet.gallery.GalleryState
import com.thejohnd0e.eaglet.gallery.GalleryViewModel
import com.thejohnd0e.eaglet.library.SessionRef
import com.thejohnd0e.eaglet.media.MediaLoader
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** [item] is `null` when the viewer is closed. [items] and their order are the same as in the grid. */
data class ViewerState(
    val ref: SessionRef? = null,
    val libraryName: String = "",
    val items: List<Item> = emptyList(),
    val index: Int = -1,
) {
    val item: Item? get() = items.getOrNull(index)
}

/** Pages through the same selection as the grid. The place is an ID, not a number. */
class ViewerViewModel(private val gallery: GalleryViewModel) : ViewModel() {
    private val state = MutableStateFlow(ViewerState())
    val ui: StateFlow<ViewerState> = state.asStateFlow()
    val media: MediaLoader get() = gallery.media

    init {
        viewModelScope.launch { gallery.ui.collect(::follow) }
    }

    fun open(id: String) {
        val shown = gallery.ui.value
        val index = shown.items.indexOfFirst { it.id == id }
        if (index >= 0) state.value = ViewerState(shown.ref, shown.libraryName, shown.items, index)
    }

    fun selectId(id: String) {
        val index = state.value.items.indexOfFirst { it.id == id }
        if (index >= 0) state.value = state.value.copy(index = index)
    }

    /** Does nothing at the ends: there is no way from the last file to the first. */
    fun step(delta: Int) {
        val target = state.value.index + delta
        if (state.value.item != null && target in state.value.items.indices) state.value = state.value.copy(index = target)
    }

    fun close() {
        state.value = ViewerState()
    }

    private fun follow(shown: GalleryState) {
        val before = state.value
        val item = before.item ?: return
        if (shown.ref != before.ref || shown.items.isEmpty()) return close()
        if (shown.items === before.items) return
        val same = shown.items.indexOfFirst { it.id == item.id }
        // The file is gone: the next one takes its place, or the previous one after the last.
        val index = if (same >= 0) same else before.index.coerceAtMost(shown.items.lastIndex)
        state.value = ViewerState(shown.ref, shown.libraryName, shown.items, index)
    }
}
