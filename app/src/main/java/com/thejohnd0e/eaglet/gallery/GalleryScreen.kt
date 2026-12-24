package com.thejohnd0e.eaglet.gallery

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.thejohnd0e.eaglet.R
import com.thejohnd0e.eaglet.connection.ForgetDialog
import com.thejohnd0e.eaglet.connection.problemText
import com.thejohnd0e.eaglet.eagle.Item
import com.thejohnd0e.eaglet.library.CatalogPhase
import com.thejohnd0e.eaglet.library.SessionRef
import com.thejohnd0e.eaglet.library.ViewOptions
import com.thejohnd0e.eaglet.library.findFolder
import com.thejohnd0e.eaglet.media.MediaLoader
import com.thejohnd0e.eaglet.media.MediaResult
import com.thejohnd0e.eaglet.media.isPhoto
import kotlin.math.abs
import kotlinx.coroutines.launch

/** The layout follows Eagle: sections in a sidebar on the left, a row of actions on top. On a narrow screen the sidebar slides over. */
@Composable
fun GalleryScreen(
    vm: GalleryViewModel,
    onOpen: (String) -> Unit,
    onSettings: () -> Unit,
    onForget: () -> Unit,
    onAbout: (() -> Unit)? = null,
    /** `null` when nothing can be deleted, so there is no point in selecting either. */
    onTrash: ((List<Item>) -> Unit)? = null,
    onFile: ((List<Item>) -> Unit)? = null,
    onLibraries: () -> Unit = {},
    /** The Trash section; `null` when there is none. */
    bin: (@Composable (navigation: @Composable () -> Unit, onBack: () -> Unit) -> Unit)? = null,
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    var isTrash by rememberSaveable { mutableStateOf(false) }
    val showsTrash = isTrash && bin != null

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Not maxWidth: it is not updated when only the screen density changes.
        val width = with(LocalDensity.current) { constraints.maxWidth.toDp() }
        val isWide = width >= 720.dp
        val isPinned = isWide && ui.view.showsSidebar && !ui.view.hidesSidebar
        // Over the files, not beside them: their width stays, and the rows do not move under the finger when the sidebar leaves.
        val isOver = isWide && ui.view.showsSidebar && ui.view.hidesSidebar
        fun hide() {
            if (isWide) vm.view(vm.ui.value.view.copy(showsSidebar = false)) else scope.launch { drawer.close() }
        }
        val sidebar = @Composable {
            Sidebar(
                vm, ui, showsTrash,
                onTrash = if (bin == null) null else ({ isTrash = true }),
                onLibraries = onLibraries,
                onFiles = { isTrash = false },
                onHide = { hide() },
                onDone = { scope.launch { drawer.close() } },
            )
        }
        // The button is always in the top left corner: a docked sidebar has it inside.
        val navigation = @Composable {
            if (isPinned) {
                Spacer(Modifier.width(8.dp))
            } else {
                IconButton({ if (isWide) vm.view(ui.view.copy(showsSidebar = true)) else scope.launch { drawer.open() } }) {
                    Icon(painterResource(R.drawable.ic_sidebar), stringResource(R.string.sidebar_show))
                }
            }
        }
        LaunchedEffect(isWide) { if (isWide) drawer.snapTo(DrawerValue.Closed) }
        ModalNavigationDrawer(
            drawerContent = {
                ModalDrawerSheet(Modifier.width(300.dp)) {
                    // A hidden sidebar must not be read aloud or take up frames.
                    if (drawer.isOpen || drawer.targetValue == DrawerValue.Open) sidebar()
                }
            },
            drawerState = drawer,
            // Opened by the button: the gesture from the edge belongs to the system's Back.
            gesturesEnabled = drawer.isOpen,
        ) {
            Scaffold(contentWindowInsets = WindowInsets.safeDrawing) { padding ->
                Box(Modifier.padding(padding).fillMaxSize()) {
                    Row(Modifier.fillMaxSize()) {
                        if (isPinned) {
                            Surface(Modifier.width(SIDEBAR).fillMaxHeight(), color = MaterialTheme.colorScheme.surfaceContainerLow) { sidebar() }
                        }
                        Box(Modifier.weight(1f).fillMaxHeight().onTouch { if (isOver) hide() }) {
                            if (showsTrash) {
                                bin(navigation) { isTrash = false }
                            } else {
                                Files(vm, ui, if (isPinned) width - SIDEBAR else width, isWide, isPinned, navigation, onOpen, onSettings, onForget, onAbout, onTrash, onFile, onLibraries)
                            }
                        }
                    }
                    if (isWide && ui.view.hidesSidebar) {
                        AnimatedVisibility(ui.view.showsSidebar, enter = slideInHorizontally { -it }, exit = slideOutHorizontally { -it }) {
                            Surface(Modifier.width(SIDEBAR).fillMaxHeight(), color = MaterialTheme.colorScheme.surfaceContainerLow, shadowElevation = 8.dp) { sidebar() }
                        }
                    }
                }
                // Back goes to the last handler, and the sidebar is above everything. So it is here, after the sections, and set anew with them.
                key(showsTrash) { BackHandler(enabled = drawer.isOpen || isOver) { hide() } }
            }
        }
    }
}

private val SIDEBAR = 264.dp

/**
 * Reports a touch or a wheel scroll but does not consume it: the file opens and the list scrolls as usual.
 * Always installed: if the handler is removed in the middle of a gesture, Compose cuts the gesture off too.
 */
@Composable
private fun Modifier.onTouch(onTouch: () -> Unit): Modifier {
    val latest by rememberUpdatedState(onTouch)
    return pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val type = awaitPointerEvent(PointerEventPass.Initial).type
                if (type == PointerEventType.Press || type == PointerEventType.Scroll) latest()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Files(
    vm: GalleryViewModel,
    ui: GalleryState,
    width: Dp,
    isWide: Boolean,
    isPinned: Boolean,
    navigation: @Composable () -> Unit,
    onOpen: (String) -> Unit,
    onSettings: () -> Unit,
    onForget: () -> Unit,
    onAbout: (() -> Unit)?,
    onTrash: ((List<Item>) -> Unit)?,
    onFile: ((List<Item>) -> Unit)?,
    onLibraries: () -> Unit,
) {
    var isSearching by rememberSaveable { mutableStateOf(false) }
    var showsFilters by rememberSaveable { mutableStateOf(false) }
    var showsView by rememberSaveable { mutableStateOf(false) }
    val showsSearch = isSearching || vm.search.text.isNotEmpty()
    // A narrow row has no room for the slider; there it is in the view panel.
    val showsSlider = width >= 580.dp

    BackHandler(enabled = ui.picked.isNotEmpty() || showsSearch || ui.selection.folderId != null || ui.selection.unsorted != null) {
        if (ui.picked.isNotEmpty()) {
            vm.clearPicked()
        } else if (showsSearch) {
            isSearching = false
            vm.search.edit { replace(0, length, "") }
        } else {
            vm.selectFolder(null)
        }
    }

    Column(Modifier.fillMaxSize()) {
        if (ui.picked.isNotEmpty() && onTrash != null) {
            PickedBar(ui.picked.size, vm::clearPicked) {
                val files = { ui.items.filter { it.id in ui.picked } }
                // Without a connection nothing may be written.
                val canWrite = ui.connectionProblem == null
                val hasRoom = width >= 580.dp
                IconButton(vm::pickAll, enabled = ui.picked.size < ui.items.size) {
                    Icon(painterResource(R.drawable.ic_select_all), stringResource(R.string.action_pick_all))
                }
                if (onFile != null) {
                    PickedAction(R.drawable.ic_to_folder, folderAction(ui), hasRoom, canWrite) { onFile(files()) }
                }
                PickedAction(R.drawable.ic_trash, R.string.action_trash, hasRoom, canWrite, MaterialTheme.colorScheme.error) { onTrash(files()) }
            }
        } else {
            val title = ui.selection.folderId?.let { findFolder(ui.tree, it)?.name }
                ?: stringResource(ui.selection.unsorted?.let(::unsortedTitle) ?: R.string.all_files)
            // While the sidebar is on screen, the library is named in it.
            val subtitle = if (isPinned) countText(ui) else stringResource(R.string.gallery_summary, ui.libraryName, countText(ui))
            Toolbar(navigation, title, subtitle, onLibraries.takeUnless { isPinned }) {
                if (showsSlider) SizeSlider(vm, ui, Modifier.width(200.dp))
                Box {
                    val sort = stringResource(R.string.sort_title, sortText(ui.selection.sort, ui.selection.descending))
                    IconButton({ showsView = true }) { Icon(painterResource(R.drawable.ic_order), sort) }
                    ViewPanel(vm, ui, isOpen = showsView, isPopup = isWide, showsSlider = !showsSlider) { showsView = false }
                }
                FilterButton(ui) { showsFilters = true }
                IconButton({ isSearching = true }) { Icon(painterResource(R.drawable.ic_search), stringResource(R.string.action_search)) }
                More(vm::refresh, onLibraries, onSettings, onForget, onAbout)
            }
        }
        if (showsSearch) {
            SearchField(vm) { isSearching = false }
        }
        Notice(ui, vm::refresh)
        PullToRefreshBox(ui.isRefreshing, vm::refresh, Modifier.fillMaxWidth().weight(1f)) {
            if (ui.items.isEmpty()) {
                Empty(ui, vm::resetFilters)
            } else {
                Grid(vm, ui, onOpen, canPick = onTrash != null)
            }
        }
    }
    if (showsFilters) FilterSheet(vm, ui) { showsFilters = false }
}

/** The top row. [onTitle] is `null` when the title cannot be tapped. */
@Composable
internal fun Toolbar(
    navigation: @Composable () -> Unit,
    title: String,
    subtitle: String,
    onTitle: (() -> Unit)? = null,
    actions: @Composable () -> Unit = {},
) = Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    navigation()
    val label = stringResource(R.string.libraries_change)
    Column(Modifier.weight(1f).then(if (onTitle != null) Modifier.clickable(onClickLabel = label, role = Role.Button, onClick = onTitle) else Modifier).padding(horizontal = 4.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    actions()
}

/** As in Eagle: from a folder files are moved, from the other sections they are only added to one. */
@StringRes
internal fun folderAction(ui: GalleryState) = if (ui.selection.folderId != null) R.string.folder_move else R.string.folder_add

/** What to do with the selected files. A narrow row has no room for the name. */
@Composable
private fun PickedAction(
    @DrawableRes icon: Int,
    @StringRes text: Int,
    hasRoom: Boolean,
    isEnabled: Boolean,
    color: Color = MaterialTheme.colorScheme.primary,
    onClick: () -> Unit,
) = if (hasRoom) {
    TextButton(onClick, Modifier.heightIn(min = 48.dp), enabled = isEnabled, colors = ButtonDefaults.textButtonColors(contentColor = color)) {
        Icon(painterResource(icon), null)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(text))
    }
} else {
    IconButton(onClick, enabled = isEnabled, colors = IconButtonDefaults.iconButtonColors(contentColor = color)) {
        Icon(painterResource(icon), stringResource(text))
    }
}

/** Replaces the title while something is selected. */
@Composable
internal fun PickedBar(count: Int, onClear: () -> Unit, action: @Composable () -> Unit) =
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClear) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.action_unpick_all)) }
        Text(
            stringResource(R.string.picked, count),
            Modifier.weight(1f).padding(horizontal = 8.dp).semantics {
                heading()
                liveRegion = LiveRegionMode.Polite
            },
            style = MaterialTheme.typography.titleLarge,
        )
        action()
    }

@StringRes
internal fun filesText(count: Int): Int = if (count == 1) R.string.files_one else R.string.files_many

@Composable
internal fun countText(ui: GalleryState): String {
    val count = stringResource(filesText(ui.items.size), ui.items.size)
    return when {
        ui.phase != CatalogPhase.LOADING -> count
        ui.items.isEmpty() -> stringResource(R.string.gallery_loading)
        else -> stringResource(R.string.gallery_loading_count, count)
    }
}

@Composable
private fun More(onRefresh: () -> Unit, onLibraries: () -> Unit, onSettings: () -> Unit, onForget: () -> Unit, onAbout: (() -> Unit)?) {
    var isOpen by remember { mutableStateOf(false) }
    var isForgetting by rememberSaveable { mutableStateOf(false) }
    Box {
        IconButton({ isOpen = true }) { Icon(painterResource(R.drawable.ic_more), stringResource(R.string.action_more)) }
        DropdownMenu(isOpen, { isOpen = false }) {
            @Composable
            fun Action(@StringRes text: Int, action: () -> Unit) = DropdownMenuItem(
                text = { Text(stringResource(text)) },
                onClick = {
                    isOpen = false
                    action()
                },
            )
            Action(R.string.action_refresh, onRefresh)
            Action(R.string.libraries_change, onLibraries)
            Action(R.string.action_settings, onSettings)
            Action(R.string.action_forget) { isForgetting = true }
            if (onAbout != null) Action(R.string.about_title, onAbout)
        }
    }
    if (isForgetting) ForgetDialog(onForget) { isForgetting = false }
}

@Composable
private fun SearchField(vm: GalleryViewModel, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    // A field with text already in it also appears after rotation: the keyboard is not opened then.
    LaunchedEffect(Unit) { if (vm.search.text.isEmpty()) focus.requestFocus() }
    OutlinedTextField(
        state = vm.search,
        placeholder = { Text(stringResource(R.string.search_hint)) },
        lineLimits = TextFieldLineLimits.SingleLine,
        trailingIcon = {
            IconButton({
                vm.search.edit { replace(0, length, "") }
                onClose()
            }) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.action_search_close)) }
        },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).focusRequester(focus),
    )
}

@Composable
private fun FilterButton(ui: GalleryState, onClick: () -> Unit) {
    val active = ui.selection.run { tags.size + extensions.size }
    val text = if (active == 0) stringResource(R.string.filters) else stringResource(R.string.filters_active, active)
    IconButton(onClick) {
        BadgedBox({ if (active > 0) Badge { Text(active.toString(), Modifier.clearAndSetSemantics {}) } }) { Icon(painterResource(R.drawable.ic_filter), text) }
    }
}

/** A warning above the grid: what is shown is outdated or incomplete. */
@Composable
private fun Notice(ui: GalleryState, onRefresh: () -> Unit) {
    val lost = ui.connectionProblem
    val failed = ui.loadProblem
    val text = when {
        lost != null -> stringResource(R.string.library_stale, problemText(lost))
        failed != null -> stringResource(R.string.gallery_load_failed, problemText(failed))
        ui.phase == CatalogPhase.INCOMPLETE -> stringResource(R.string.gallery_incomplete)
        else -> return
    }
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f).padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
        TextButton(onRefresh, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.action_retry)) }
    }
}

@Composable
private fun Empty(ui: GalleryState, onReset: () -> Unit) = Column(
    // An empty screen needs scrolling too, or it could not be refreshed by pulling.
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    horizontalAlignment = Alignment.CenterHorizontally,
) {
    when {
        ui.phase == CatalogPhase.LOADING -> CircularProgressIndicator()
        ui.selection.hasFilters -> {
            Text(stringResource(R.string.empty_search))
            Button(onReset, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.filters_reset)) }
        }
        ui.loadProblem != null -> Unit
        ui.selection.folderId != null -> Text(stringResource(R.string.empty_folder))
        ui.selection.unsorted != null && ui.all.isNotEmpty() -> Text(stringResource(R.string.empty_section))
        else -> Text(stringResource(R.string.empty_library), textAlign = TextAlign.Center)
    }
}

@Composable
private fun Grid(vm: GalleryViewModel, ui: GalleryState, onOpen: (String) -> Unit, canPick: Boolean) {
    val ref = ui.ref ?: return
    val anchor = ui.anchor
    // Before this frame is measured: a new list appears in the right place at once.
    SideEffect { if (anchor != null && vm.consume(anchor)) vm.grid.requestScrollToItem(anchor.index, anchor.offset) }
    val sweep = remember(vm) { SweepState(vm::sweepTo) }
    JustifiedGrid(ui.items, vm.grid, ui.view, sweep.takeIf { canPick }) { item, size ->
        val isPicking = ui.picked.isNotEmpty()
        PreviewTile(
            vm.media, ref, item, size, ui.attempt,
            view = ui.view,
            isPicked = if (isPicking) item.id in ui.picked else null,
            onLongClick = if (canPick) {
                {
                    vm.startSweep(item.id)
                    sweep.start(item.id)
                }
            } else {
                null
            },
        ) { if (isPicking) vm.togglePick(item.id) else onOpen(item.id) }
    }
}

/** A tile with a thumbnail that loads itself. */
@Composable
internal fun PreviewTile(
    media: MediaLoader,
    ref: SessionRef,
    item: Item,
    size: TileSize,
    attempt: Int,
    isPicked: Boolean?,
    onLongClick: (() -> Unit)?,
    view: ViewOptions = ViewOptions(),
    onClick: () -> Unit,
) {
    val edgePx = maxOf(size.width, size.height)
    val result by produceState(media.peek(ref, item, edgePx), ref, item, edgePx, attempt) {
        if (value !is MediaResult.Image && value !is MediaResult.Cover) value = media.preview(ref, item, edgePx)
    }
    Tile(item, size, result, view, isPicked, onLongClick, onClick)
}

internal fun fileName(item: Item) = if (item.ext.isEmpty()) item.name else "${item.name}.${item.ext}"

/** The whole picture. Only a rounding pixel is cut, and the ends of very long pictures, whose tile is shorter on purpose. */
private fun scale(bitmap: Bitmap, size: TileSize): ContentScale {
    val image = bitmap.width.toFloat() / bitmap.height
    val tile = size.width.toFloat() / size.height
    val isExtreme = image !in 0.35f..4f
    return if (isExtreme || abs(image / tile - 1) < 0.05f) ContentScale.Crop else ContentScale.Fit
}

private val plainExtensions = setOf("jpg", "jpeg", "png")

@Composable
private fun Tile(
    item: Item,
    size: TileSize,
    result: MediaResult?,
    view: ViewOptions,
    /** `null` when nothing is being selected. */
    isPicked: Boolean?,
    onLongClick: (() -> Unit)?,
    onClick: () -> Unit,
) {
    val name = fileName(item)
    val pick = stringResource(if (isPicked == true) R.string.action_unpick else R.string.action_pick)
    val open = stringResource(R.string.action_open)
    val density = LocalDensity.current
    val gap = with(density) { size.gap.toDp() }
    Column(
        Modifier.padding(end = gap, bottom = if (view.hasCaption) 8.dp else 4.dp)
            .combinedClickable(
                onClickLabel = if (isPicked == null) open else pick,
                role = Role.Button,
                onLongClickLabel = pick,
                onLongClick = onLongClick,
                onClick = onClick,
            )
            .semantics(mergeDescendants = true) {
                contentDescription = name
                if (isPicked != null) selected = isPicked
            },
    ) {
        val bitmap = when (result) {
            is MediaResult.Image -> result.bitmap
            is MediaResult.Cover -> result.bitmap
            else -> null
        }
        Box(
            Modifier.fillMaxWidth().height(with(density) { size.height.toDp() }).clip(RoundedCornerShape(4.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant).clearAndSetSemantics {},
        ) {
            if (bitmap != null) {
                Image(remember(bitmap) { bitmap.asImageBitmap() }, null, Modifier.fillMaxSize(), contentScale = scale(bitmap, size))
            } else if (result != null) {
                Text(
                    item.name,
                    Modifier.align(Alignment.Center).padding(8.dp).padding(bottom = 16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // As in Eagle: plain JPG and PNG get no label. Where the picture does not tell the type, there is always one.
            val isPlain = item.ext.lowercase() in plainExtensions
            val needsBadge = view.showsLabel && !isPlain || result != null && bitmap == null || !isPhoto(item.ext) || item.ext.equals("gif", ignoreCase = true)
            if (needsBadge && item.ext.isNotEmpty()) {
                Text(
                    item.ext.uppercase(),
                    Modifier.align(Alignment.TopStart).padding(4.dp)
                        .background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 2.dp),
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (isPicked == true) {
                val color = MaterialTheme.colorScheme.primary
                Box(Modifier.fillMaxSize().background(color.copy(alpha = 0.35f)).border(3.dp, color))
                Icon(
                    painterResource(R.drawable.ic_check),
                    null,
                    Modifier.align(Alignment.TopEnd).padding(6.dp).background(color, CircleShape).padding(4.dp).size(16.dp),
                    tint = MaterialTheme.colorScheme.onPrimary,
                )
            }
        }
        if (view.hasCaption) Caption(item, view)
    }
}
