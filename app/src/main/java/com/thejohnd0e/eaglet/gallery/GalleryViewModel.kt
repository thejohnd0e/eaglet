package com.thejohnd0e.eaglet.gallery

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.thejohnd0e.eaglet.eagle.Folder
import com.thejohnd0e.eaglet.eagle.Item
import com.thejohnd0e.eaglet.library.CatalogPhase
import com.thejohnd0e.eaglet.library.CatalogRepository
import com.thejohnd0e.eaglet.library.ConnectionState
import com.thejohnd0e.eaglet.library.LibrarySession
import com.thejohnd0e.eaglet.library.Position
import com.thejohnd0e.eaglet.library.PositionStore
import com.thejohnd0e.eaglet.library.Problem
import com.thejohnd0e.eaglet.library.Selection
import com.thejohnd0e.eaglet.library.SessionRef
import com.thejohnd0e.eaglet.library.SortKey
import com.thejohnd0e.eaglet.library.Unsorted
import com.thejohnd0e.eaglet.library.ViewOptions
import com.thejohnd0e.eaglet.library.folderCounts
import com.thejohnd0e.eaglet.library.indexIn
import com.thejohnd0e.eaglet.library.ownCounts
import com.thejohnd0e.eaglet.library.select
import com.thejohnd0e.eaglet.library.within
import com.thejohnd0e.eaglet.media.MediaLoader
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The place the grid must take together with the new list. Compared by reference. */
class Anchor(val index: Int, val offset: Int)

data class GalleryState(
    val ref: SessionRef? = null,
    val libraryName: String = "",
    /** The current selection, in order. */
    val items: List<Item> = emptyList(),
    /** Every item of the library that may be shown: the filters are built from them. */
    val all: List<Item> = emptyList(),
    val tree: List<Folder> = emptyList(),
    val counts: Map<String, Int> = emptyMap(),
    val ownCounts: Map<String, Int> = emptyMap(),
    val unsortedCounts: Map<Unsorted, Int> = emptyMap(),
    val selection: Selection = Selection(),
    val view: ViewOptions = ViewOptions(),
    val phase: CatalogPhase = CatalogPhase.LOADING,
    /** Why the list was not loaded to the end. */
    val loadProblem: Problem? = null,
    /** The connection is lost: what is shown may be outdated. */
    val connectionProblem: Problem? = null,
    val isRefreshing: Boolean = false,
    /** Changes when it is worth asking again for the thumbnails that failed. */
    val attempt: Int = 0,
    val anchor: Anchor? = null,
    /** Selected items. Always a part of [items]: what a search or filter hides does not stay selected. */
    val picked: Set<String> = emptySet(),
    /** The folders files were last put into, the newest first. Some may be gone or locked by now. */
    val recentFolders: List<String> = emptyList(),
)

class GalleryViewModel(
    private val session: LibrarySession,
    private val catalog: CatalogRepository,
    private val positions: PositionStore,
    val media: MediaLoader,
    private val checkMs: Long = 15_000,
) : ViewModel() {
    private class Loaded(
        val ref: SessionRef? = null,
        val items: List<Item> = emptyList(),
        val tree: List<Folder> = emptyList(),
        val phase: CatalogPhase = CatalogPhase.LOADING,
        val problem: Problem? = null,
        /** The number of items in Eagle that the list corresponds to. */
        val total: Int = 0,
    )

    private val state = MutableStateFlow(GalleryState())
    private val loaded = MutableStateFlow(Loaded())
    private val query = MutableStateFlow(Selection())
    private var loading: Job? = null

    /** The place from the last run, until the item it names is loaded. */
    private var restore: Position? = null
    private var applied: Anchor? = null

    val ui: StateFlow<GalleryState> = state.asStateFlow()

    /** Kept here to survive rotation and the way back from the viewer. */
    val grid = justifiedState()
    val search = TextFieldState()

    /** The folder list: what is expanded and the position stay while the same library is open. */
    val folders = LazyListState()
    private val mutableExpanded = MutableStateFlow(emptySet<String>())
    val expanded: StateFlow<Set<String>> = mutableExpanded.asStateFlow()

    fun toggleFolder(id: String) = mutableExpanded.update { it.toggle(id) }

    init {
        viewModelScope.launch {
            // The view first, or the grid would flash without its captions.
            val saved = positions.view()
            state.update { it.copy(view = saved) }
            query.update { it.copy(subfolders = saved.subfolders) }
            session.state.collect(::follow)
        }
        // Not cancelled halfway, or the frequent pages of a large catalogue would never let the screen update.
        viewModelScope.launch { combine(loaded, query, ::Pair).conflate().collect { (data, query) -> show(data, query) } }
        viewModelScope.launch {
            snapshotFlow { search.text.toString() }.collectLatest { text ->
                if (text.isNotEmpty()) delay(SEARCH_PAUSE_MS)
                query.update { it.copy(text = text) }
            }
        }
        viewModelScope.launch { snapshotFlow { grid.isScrollInProgress }.collect { if (it) restore = null } }
        viewModelScope.launch {
            combine(snapshotFlow { grid.firstVisibleItemIndex to grid.firstVisibleItemScrollOffset }, state, ::Pair)
                .collectLatest {
                    delay(SAVE_PAUSE_MS)
                    save()
                }
        }
    }

    fun selectFolder(id: String?) = query.update { it.copy(folderId = id, unsorted = null) }

    fun selectUnsorted(section: Unsorted) = query.update { it.copy(folderId = null, unsorted = section) }

    fun sort(key: SortKey, descending: Boolean) = query.update {
        // Choosing the random order again shuffles again.
        it.copy(sort = key, descending = descending, seed = if (key == SortKey.RANDOM) Random.nextInt() else it.seed)
    }

    /** [isFinal] is `false` while the slider is being moved: too early to save. */
    fun view(options: ViewOptions, isFinal: Boolean = true) {
        state.update { it.copy(view = options) }
        query.update { it.copy(subfolders = options.subfolders) }
        if (isFinal) viewModelScope.launch { positions.saveView(options) }
    }

    fun toggleExtension(name: String) = query.update { it.copy(extensions = it.extensions.toggle(name)) }

    fun toggleTag(name: String) = query.update { it.copy(tags = it.tags.toggle(name)) }

    fun resetFilters() {
        search.clearText()
        query.update { it.copy(text = "", tags = emptySet(), extensions = emptySet()) }
    }

    fun refresh() {
        val ref = state.value.ref ?: return
        if (state.value.isRefreshing) return
        state.update { it.copy(isRefreshing = true) }
        viewModelScope.launch {
            media.retryMisses()
            session.retry()
            // A large catalogue takes long to read: the refresh indicator stays until the end, or it seems that nothing happened.
            if (session.current(ref) != null && loaded.value.ref == ref) load(ref, keepShown = true).join()
            state.update { it.copy(isRefreshing = false, attempt = it.attempt + 1) }
        }
    }

    /**
     * Reads the catalogue again when files were added or removed on the PC. Only their number is compared: it comes in
     * one short reply. Files replaced without changing the number need a manual refresh. To be run in the foreground.
     */
    suspend fun watch(): Nothing {
        var changed: Int? = null
        var tried: Pair<SessionRef, Int>? = null
        while (true) {
            val shown = loaded.value
            val ref = shown.ref
            val total = if (ref == null || loading?.isActive == true) null else catalog.total(ref)
            if (ref == null || total == null || loaded.value !== shown || total == shown.total || tried == ref to total) {
                changed = null
            } else if (total == changed) {
                // The number has settled: otherwise an import would make the catalogue be read endlessly.
                changed = null
                tried = ref to total
                load(ref, keepShown = true)
            } else {
                changed = total
            }
            delay(if (changed == null) checkMs else checkMs / 3)
        }
    }

    /** Selects a tile or clears its selection. */
    fun togglePick(id: String) = state.update {
        if (it.items.any { item -> item.id == id }) it.copy(picked = it.picked.toggle(id)) else it
    }

    fun pickAll() = state.update { it.copy(picked = it.items.mapTo(HashSet()) { item -> item.id }) }

    /** The tile a finger is held on, and what is selected apart from the tiles the finger passes after that. */
    private class Sweep(val from: String, val picked: Set<String>)

    private var sweep: Sweep? = null

    /** Selects or deselects a tile and starts [sweepTo] from it. */
    fun startSweep(id: String) {
        togglePick(id)
        sweep = Sweep(id, state.value.picked)
    }

    /** Everything between the first tile and this one becomes like the first one. Going back undoes it. */
    fun sweepTo(id: String) = state.update {
        val start = sweep ?: return@update it
        val from = it.items.indexOfFirst { item -> item.id == start.from }
        val to = it.items.indexOfFirst { item -> item.id == id }
        if (from < 0 || to < 0) return@update it
        val passed = it.items.subList(minOf(from, to), maxOf(from, to) + 1).mapTo(HashSet()) { item -> item.id }
        it.copy(picked = if (start.from in start.picked) start.picked + passed else start.picked - passed)
    }

    fun clearPicked() = state.update { it.copy(picked = emptySet()) }

    /** The files are confirmed to be in the trash: take them out without reading the whole catalogue again. */
    fun drop(gone: List<Item>) {
        val ids = gone.mapTo(HashSet()) { it.id }
        state.update { it.copy(picked = it.picked - ids) }
        edit { items -> items.filter { it.id !in ids } }
    }

    /** The files are confirmed to be back. */
    fun restore(back: List<Item>) {
        val ids = back.mapTo(HashSet()) { it.id }
        edit { items -> items.filter { it.id !in ids } + back }
    }

    /** The same for one file. [onShown] is called once it is in the selection again. */
    fun restore(item: Item, onShown: (String) -> Unit) {
        restore(listOf(item))
        whenShown(item, onShown)
    }

    /** The files are confirmed to be in other folders. */
    fun refile(items: List<Item>) {
        val filed = items.associateBy { it.id }
        state.update { it.copy(picked = it.picked - filed.keys) }
        edit { all -> all.map { filed[it.id] ?: it } }
    }

    fun refile(item: Item, onShown: (String) -> Unit) {
        refile(listOf(item))
        whenShown(item, onShown)
    }

    /** Puts the folder first among the recent ones. */
    fun used(folderId: String) {
        val ref = state.value.ref ?: return
        val recent = (listOf(folderId) + (state.value.recentFolders - folderId)).take(RECENT_FOLDERS)
        state.update { it.copy(recentFolders = recent) }
        viewModelScope.launch { positions.saveRecentFolders(ref.key, recent) }
    }

    private fun whenShown(item: Item, onShown: (String) -> Unit) {
        val ref = state.value.ref
        viewModelScope.launch {
            val shown = state.first { it.ref != ref || it.all.any { one -> one.id == item.id && one.folders == item.folders } }
            if (shown.ref == ref && shown.items.any { it.id == item.id }) onShown(item.id)
        }
    }

    private fun edit(change: (List<Item>) -> List<Item>) = loaded.update {
        if (it.ref == null) it else change(it.items).let { items ->
            Loaded(it.ref, items, it.tree, it.phase, it.problem, it.total + items.size - it.items.size)
        }
    }

    /** Goes back from the viewer to the tile it stopped at. */
    fun returnTo(itemId: String) {
        val index = state.value.items.indexOfFirst { it.id == itemId }
        if (index < 0) return
        restore = null
        val layout = grid.layoutInfo
        val isInSight = layout.visibleItemsInfo.any {
            it.index == index && it.offset.y >= 0 && it.offset.y + it.size.height <= layout.viewportEndOffset
        }
        if (!isInSight) state.update { it.copy(anchor = Anchor(index, 0)) }
    }

    /** `true` once for each [anchor]: drawing again does not move the grid. */
    internal fun consume(anchor: Anchor): Boolean = (applied !== anchor).also { applied = anchor }

    private fun follow(connection: ConnectionState) {
        if (connection !is ConnectionState.Ready) {
            // The settings form over a working connection resets nothing.
            val ref = loaded.value.ref
            if (ref != null && session.current(ref) == null) reset()
            return
        }
        val before = state.value
        if (before.ref != connection.ref) {
            open(connection)
        } else {
            val isRestored = before.connectionProblem != null && connection.problem == null
            state.update {
                it.copy(
                    libraryName = connection.libraryName,
                    connectionProblem = connection.problem,
                    attempt = if (isRestored) it.attempt + 1 else it.attempt,
                )
            }
            if (isRestored && loaded.value.phase == CatalogPhase.INCOMPLETE) load(connection.ref, keepShown = true)
        }
    }

    private fun reset() {
        loading?.cancel()
        restore = null
        search.clearText()
        val view = state.value.view
        mutableExpanded.value = emptySet()
        folders.requestScrollToItem(0)
        query.value = Selection(subfolders = view.subfolders)
        loaded.value = Loaded()
        state.value = GalleryState(view = view)
    }

    private fun open(connection: ConnectionState.Ready) {
        val ref = connection.ref
        val previous = state.value
        val isSameLibrary = previous.ref?.key == ref.key
        val here = if (isSameLibrary) restore ?: position() else null
        if (!isSameLibrary) reset()
        loading?.cancel()
        // The old items go at once, before the first access to the disk or the network.
        loaded.value = Loaded(ref)
        state.value = GalleryState(
            ref = ref,
            libraryName = connection.libraryName,
            selection = query.value,
            connectionProblem = connection.problem,
            view = previous.view,
            recentFolders = if (isSameLibrary) previous.recentFolders else emptyList(),
        )
        if (!isSameLibrary) {
            viewModelScope.launch {
                val recent = positions.recentFolders(ref.key)
                state.update { if (it.ref == ref && it.recentFolders.isEmpty()) it.copy(recentFolders = recent) else it }
            }
        }
        restore = here
        loading = viewModelScope.launch {
            if (here == null) {
                positions.position(ref.key)?.let { saved ->
                    restore = saved
                    query.value = Selection(
                        folderId = saved.folderId, unsorted = saved.unsorted, sort = saved.sort, descending = saved.descending,
                        seed = saved.seed, subfolders = state.value.view.subfolders,
                    )
                }
            }
            collect(ref, keepShown = false)
        }
    }

    private fun load(ref: SessionRef, keepShown: Boolean): Job {
        loading?.cancel()
        return viewModelScope.launch { collect(ref, keepShown) }.also { loading = it }
    }

    /** During a refresh the old list stays on screen until the new one is ready. */
    private suspend fun collect(ref: SessionRef, keepShown: Boolean) {
        catalog.catalog(ref).collect { next ->
            val live = session.current(ref) ?: return@collect
            val shown = loaded.value
            val isReplacing = keepShown && shown.items.isNotEmpty()
            if (isReplacing && next.phase == CatalogPhase.LOADING) return@collect
            loaded.value = if (isReplacing && next.problem != null) {
                Loaded(ref, shown.items, shown.tree, CatalogPhase.INCOMPLETE, next.problem, shown.total)
            } else {
                Loaded(ref, next.items, live.visibility.visibleTree(live.info.folders), next.phase, next.problem, next.total)
            }
        }
    }

    private suspend fun show(data: Loaded, asked: Selection) {
        val ref = data.ref ?: return
        val isKnown = data.tree.isNotEmpty() || data.phase != CatalogPhase.LOADING || data.items.isNotEmpty()
        val selection = if (isKnown) asked.within(data.tree) else asked
        val before = state.value
        val (items, counts) = withContext(Dispatchers.Default) {
            val counts = if (before.all === data.items && before.tree === data.tree) {
                Triple(before.counts, before.ownCounts, before.unsortedCounts)
            } else {
                Triple(
                    folderCounts(data.items, data.tree),
                    ownCounts(data.items),
                    Unsorted.entries.associateWith { section -> data.items.count { it in section } },
                )
            }
            select(data.items, data.tree, selection) to counts
        }
        // The library may have changed while this was computed.
        if (loaded.value.ref != ref) return
        if (selection != asked) query.compareAndSet(asked, selection)
        val anchor = anchorFor(items, selection, data.phase)
        state.update {
            val picked = if (it.picked.isEmpty()) it.picked else items.mapNotNullTo(HashSet()) { item -> item.id.takeIf(it.picked::contains) }
            it.copy(
                picked = picked,
                items = items, all = data.items, tree = data.tree, counts = counts.first, ownCounts = counts.second, unsortedCounts = counts.third, selection = selection,
                phase = data.phase, loadProblem = data.problem, anchor = anchor,
            )
        }
    }

    private fun anchorFor(items: List<Item>, selection: Selection, phase: CatalogPhase): Anchor {
        val saved = restore
        if (saved != null) {
            // The list was at its start, so that is where to return: new files come above the former first one.
            if (saved.index == 0 && saved.offset == 0) {
                restore = null
                return Anchor(0, 0)
            }
            val isFound = items.any { it.id == saved.itemId }
            if (!isFound && phase == CatalogPhase.LOADING) return Anchor(0, 0)
            restore = null
            return Anchor(saved.indexIn(items) ?: 0, if (isFound) saved.offset else 0)
        }
        val here = position()
        val isTop = here.index == 0 && here.offset == 0
        if (isTop || selection != state.value.selection) return Anchor(0, 0)
        return Anchor(here.indexIn(items) ?: 0, here.offset)
    }

    private fun position(): Position = state.value.let {
        Position(
            folderId = it.selection.folderId,
            itemId = it.items.getOrNull(grid.firstVisibleItemIndex)?.id,
            index = grid.firstVisibleItemIndex,
            offset = grid.firstVisibleItemScrollOffset,
            sort = it.selection.sort,
            descending = it.selection.descending,
            seed = it.selection.seed,
            unsorted = it.selection.unsorted,
        )
    }

    private suspend fun save() {
        val shown = state.value
        val ref = shown.ref ?: return
        if (restore != null || shown.phase == CatalogPhase.LOADING || session.current(ref) == null) return
        // The grid has not taken its place yet, and its index belongs to the former list.
        if (shown.anchor != null && shown.anchor !== applied) return
        positions.savePosition(ref.key, position())
    }

    private fun Set<String>.toggle(value: String) = if (value in this) this - value else this + value

    private companion object {
        const val SEARCH_PAUSE_MS = 250L
        const val SAVE_PAUSE_MS = 400L
        const val RECENT_FOLDERS = 5
    }
}
