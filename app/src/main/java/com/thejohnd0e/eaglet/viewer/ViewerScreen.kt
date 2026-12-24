package com.thejohnd0e.eaglet.viewer

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.thejohnd0e.eaglet.R
import com.thejohnd0e.eaglet.connection.problemText
import com.thejohnd0e.eaglet.eagle.Item
import com.thejohnd0e.eaglet.gallery.fileName
import com.thejohnd0e.eaglet.library.SessionRef
import com.thejohnd0e.eaglet.media.MediaLoader
import com.thejohnd0e.eaglet.media.MediaResult
import com.thejohnd0e.eaglet.media.isPhoto
import java.util.Locale
import kotlin.math.abs

private val ViewerBackground = Color(0xFF0F1012)

/** What is known about the file on screen. The picture itself is not kept here, or every viewed one would stay in memory. */
private enum class Shown { FILE, FIRST_FRAME, NO_PREVIEW, FAILED }

private fun shown(result: MediaResult): Shown = when (result) {
    is MediaResult.Image -> if (result.isAnimated) Shown.FIRST_FRAME else Shown.FILE
    is MediaResult.Failed -> Shown.FAILED
    MediaResult.NoPreview -> Shown.NO_PREVIEW
    is MediaResult.Cover, MediaResult.Outdated -> Shown.FILE
}

/** Actions whose handler is `null` are not shown. */
@Composable
fun ViewerScreen(vm: ViewerViewModel, onReturn: (String) -> Unit, onExternal: ((Item) -> Unit)?, onTrash: ((Item) -> Unit)?, onFile: ((Item) -> Unit)?) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val item = ui.item ?: return
    val ref = ui.ref ?: return
    var showsPanels by rememberSaveable { mutableStateOf(true) }
    var showsInfo by rememberSaveable { mutableStateOf(false) }
    val zoom = remember(item.id) { ZoomState() }
    val results = remember(ref) { mutableStateMapOf<String, Shown>() }

    BackHandler { onReturn(item.id) }
    BackHandler(enabled = zoom.isZoomed) { zoom.reset() }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // On a low screen the panels lie over the picture, or it would have almost no room.
        val isLow = maxHeight < 480.dp
        Scaffold(
            containerColor = ViewerBackground,
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = { if (showsPanels) TopPanel(ui, { onReturn(item.id) }, { showsPanels = false }) },
            bottomBar = {
                if (showsPanels) {
                    BottomPanel(vm, ui, ref, item, results[item.id], { showsInfo = true }, onExternal?.let { { it(item) } }, onTrash?.let { { it(item) } }, onFile?.let { { it(item) } })
                }
            },
        ) { padding ->
            Pages(vm, ui, ref, zoom, showsPanels, if (isLow || !showsPanels) PaddingValues() else padding, results) { showsPanels = !showsPanels }
        }
    }
    if (showsInfo) InfoSheet(ui, item, onExternal?.let { { showsInfo = false; it(item) } }) { showsInfo = false }
}

@Composable
private fun Pages(
    vm: ViewerViewModel,
    ui: ViewerState,
    ref: SessionRef,
    zoom: ZoomState,
    showsPanels: Boolean,
    padding: PaddingValues,
    results: MutableMap<String, Shown>,
    onTap: () -> Unit,
) {
    val items by rememberUpdatedState(ui.items)
    val pager = rememberPagerState(initialPage = ui.index) { items.size }
    val selected = ui.item?.id
    // The list the pager has already moved to. While it differs, the page was not changed by the owner.
    var synced by remember { mutableStateOf<List<Item>?>(null) }
    // The chosen ID matters more than the page number: the list may have changed.
    LaunchedEffect(selected, ui.items) {
        if (items.getOrNull(pager.currentPage)?.id != selected || pager.currentPageOffsetFraction != 0f) {
            if (abs(ui.index - pager.currentPage) <= 1) pager.animateScrollToPage(ui.index) else pager.scrollToPage(ui.index)
        }
        synced = ui.items
    }
    LaunchedEffect(pager) {
        var isFirst = true
        snapshotFlow { pager.settledPage }.collect { page ->
            if (!isFirst && synced === items) items.getOrNull(page)?.let { vm.selectId(it.id) }
            isFirst = false
        }
    }
    HorizontalPager(
        state = pager,
        key = { items.getOrNull(it)?.id ?: it },
        userScrollEnabled = !zoom.isZoomed,
        modifier = Modifier.fillMaxSize().padding(padding),
    ) { page ->
        val item = items.getOrNull(page) ?: return@HorizontalPager
        val own = if (item.id == selected) zoom else remember(item.id) { ZoomState() }
        PageContent(vm.media, ref, item, own, showsPanels, onTap) { results[item.id] = shown(it) }
    }
}

/** First what is already loaded, then the thumbnail, then the original. */
@Composable
private fun PageContent(
    media: MediaLoader,
    ref: SessionRef,
    item: Item,
    zoom: ZoomState,
    showsPanels: Boolean,
    onTap: () -> Unit,
    onResult: (MediaResult) -> Unit,
) {
    val window = LocalWindowInfo.current.containerSize
    val edge = maxOf(window.width, window.height) * 2
    var attempt by remember(item) { mutableIntStateOf(0) }
    val report by rememberUpdatedState(onResult)
    val preview by produceState(peekAny(media, ref, item), ref, item, attempt) {
        if (isPhoto(item.ext) && value?.bitmap == null) value = media.preview(ref, item, 512)
    }
    val final by produceState<MediaResult?>(null, ref, item, edge, attempt) {
        value = null
        value = (if (isPhoto(item.ext)) media.original(ref, item, edge) else media.preview(ref, item, 1024)).also { report(it) }
    }
    val bitmap = final?.bitmap ?: preview?.bitmap
    val name = fileName(item)
    val action = stringResource(if (showsPanels) R.string.viewer_hide else R.string.viewer_show)
    val zoomed = stringResource(R.string.viewer_zoomed)
    Box(
        Modifier.fillMaxSize().semantics {
            contentDescription = name
            if (zoom.isZoomed) stateDescription = zoomed
            onClick(action) {
                onTap()
                true
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            ZoomableImage(bitmap, zoom, onTap)
        } else {
            Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { onTap() } })
            if (final == MediaResult.NoPreview) TypeTile(item)
        }
        if (final == null) {
            val loading = stringResource(R.string.viewer_loading)
            CircularProgressIndicator(
                Modifier.align(if (bitmap == null) Alignment.Center else Alignment.BottomEnd).padding(16.dp).size(24.dp)
                    .semantics { contentDescription = loading },
                strokeWidth = 2.dp,
            )
        }
        (final as? MediaResult.Failed)?.let { failed ->
            Failure(failed, Modifier.align(if (bitmap == null) Alignment.Center else Alignment.BottomCenter)) { attempt++ }
        }
    }
}

@Composable
private fun TypeTile(item: Item) = Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
    Text(
        item.ext.uppercase().ifEmpty { stringResource(R.string.viewer_no_extension) },
        style = MaterialTheme.typography.displaySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(stringResource(R.string.viewer_no_preview), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Failure(failed: MediaResult.Failed, modifier: Modifier, onRetry: () -> Unit) = Column(
    modifier.background(ViewerBackground.copy(alpha = 0.8f)).padding(16.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(8.dp),
) {
    val reason = failed.problem?.let { problemText(it) } ?: stringResource(R.string.viewer_device_problem)
    Text(stringResource(R.string.viewer_failed, reason), textAlign = TextAlign.Center)
    Button(onRetry, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.action_retry)) }
}

@Composable
private fun TopPanel(ui: ViewerState, onBack: () -> Unit, onHide: () -> Unit) = Row(
    Modifier.fillMaxWidth().background(ViewerBackground.copy(alpha = 0.7f))
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).padding(horizontal = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    IconButton(onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.viewer_back)) }
    Text(stringResource(R.string.viewer_position, ui.index + 1, ui.items.size), Modifier.weight(1f), textAlign = TextAlign.Center)
    IconButton(onHide) { Icon(painterResource(R.drawable.ic_zoom), stringResource(R.string.viewer_hide)) }
}

@Composable
private fun BottomPanel(
    vm: ViewerViewModel,
    ui: ViewerState,
    ref: SessionRef,
    item: Item,
    result: Shown?,
    onInfo: () -> Unit,
    onExternal: (() -> Unit)?,
    onTrash: (() -> Unit)?,
    onFile: (() -> Unit)?,
) = Column(
    Modifier.fillMaxWidth().background(ViewerBackground.copy(alpha = 0.7f))
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)),
    horizontalAlignment = Alignment.CenterHorizontally,
) {
    Text(
        item.name,
        Modifier.padding(horizontal = 16.dp).padding(top = 8.dp),
        style = MaterialTheme.typography.titleMedium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
    Text(
        kind(item, result),
        Modifier.padding(horizontal = 16.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
    Filmstrip(vm.media, ref, ui.items, ui.index, vm::selectId)
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        Tool(R.drawable.ic_left, stringResource(R.string.action_previous), ui.index > 0) { vm.step(-1) }
        Tool(R.drawable.ic_info, stringResource(R.string.action_info), onClick = onInfo)
        if (onExternal != null && (!isPhoto(item.ext) || result == Shown.NO_PREVIEW)) {
            Tool(R.drawable.ic_external, stringResource(R.string.action_open_in), onClick = onExternal)
        }
        if (onFile != null) Tool(R.drawable.ic_to_folder, stringResource(R.string.action_folder), onClick = onFile)
        if (onTrash != null) {
            Tool(R.drawable.ic_trash, stringResource(R.string.action_trash), color = MaterialTheme.colorScheme.error, onClick = onTrash)
        }
        Tool(R.drawable.ic_right, stringResource(R.string.action_next), ui.index < ui.items.lastIndex) { vm.step(1) }
    }
}

/** Says so honestly when what is on screen is not the file itself. */
@Composable
private fun kind(item: Item, result: Shown?): String {
    val type = item.ext.uppercase().ifEmpty { stringResource(R.string.viewer_no_extension) }
    return when {
        !isPhoto(item.ext) || result == Shown.FAILED || result == Shown.NO_PREVIEW ->
            stringResource(R.string.viewer_preview, type)
        result == Shown.FIRST_FRAME -> stringResource(R.string.viewer_first_frame, type)
        else -> type
    }
}

@Composable
private fun RowScope.Tool(
    @DrawableRes icon: Int,
    text: String,
    isEnabled: Boolean = true,
    color: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) = Column(
    Modifier.weight(1f).clickable(enabled = isEnabled, role = Role.Button, onClick = onClick).heightIn(min = 56.dp).padding(vertical = 8.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center,
) {
    val shown = if (isEnabled) color else color.copy(alpha = 0.38f)
    Icon(painterResource(icon), null, tint = shown)
    Text(text, color = shown, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InfoSheet(ui: ViewerState, item: Item, onExternal: (() -> Unit)?, onClose: () -> Unit) = ModalBottomSheet(
    onDismissRequest = onClose,
    sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
) {
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(fileName(item), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        Fact(stringResource(R.string.info_library), ui.libraryName)
        Fact(stringResource(R.string.info_size), item.size?.let(::sizeText) ?: stringResource(R.string.size_unknown))
        if (item.width != null && item.height != null) {
            Fact(stringResource(R.string.info_dimensions), stringResource(R.string.info_dimensions_value, item.width, item.height))
        }
        if (item.tags.isNotEmpty()) Fact(stringResource(R.string.info_tags), item.tags.joinToString(", "))
        if (!isPhoto(item.ext)) Text(stringResource(R.string.info_preview), color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (onExternal != null) {
            TextButton(onExternal, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.action_open_in)) }
        }
    }
}

@Composable
private fun Fact(name: String, value: String) = Column(Modifier.semantics(mergeDescendants = true) {}) {
    Text(name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(value)
}

internal fun sizeText(bytes: Long): String {
    val units = listOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1000 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    val pattern = if (unit == 0 || value >= 100) "%.0f %s" else "%.1f %s"
    return String.format(Locale.US, pattern, value, units[unit])
}
