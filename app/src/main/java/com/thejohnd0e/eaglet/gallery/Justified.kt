package com.thejohnd0e.eaglet.gallery

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridLayoutInfo
import androidx.compose.foundation.lazy.grid.LazyGridPrefetchScope
import androidx.compose.foundation.lazy.grid.LazyGridPrefetchStrategy
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.layout.LazyLayoutPrefetchState
import androidx.compose.foundation.lazy.layout.NestedPrefetchScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.thejohnd0e.eaglet.eagle.Item
import com.thejohnd0e.eaglet.library.ViewOptions
import kotlin.math.roundToInt

/** A tile's place in pixels. [gap] is the space on its right, a part of the cell; the last one in a row has none. */
internal class TileSize(val width: Int, val height: Int, val gap: Int)

/** Widths, picture heights and gaps by item number. */
internal class Justified(private val widths: IntArray, private val heights: IntArray, private val gaps: IntArray, private val starts: IntArray) {
    val size get() = widths.size
    operator fun get(index: Int) = TileSize(widths[index], heights[index], gaps[index])
    fun span(index: Int) = widths[index] + gaps[index]

    /** The first item of the same row. */
    fun rowStart(index: Int) = starts[index]
}

/**
 * Eagle's Justified layout: whole pictures, one height per row, every row fills the width.
 * [ratios] are width to height, [target] is the wanted height. The last row is not stretched.
 */
internal fun justify(ratios: FloatArray, width: Int, target: Int, gap: Int): Justified {
    val widths = IntArray(ratios.size)
    val heights = IntArray(ratios.size)
    val gaps = IntArray(ratios.size)
    val starts = IntArray(ratios.size)

    fun place(from: Int, until: Int, height: Float, isFull: Boolean) {
        val count = until - from
        var sum = 0f
        var left = 0
        for (index in from until until) {
            sum += ratios[index]
            val order = index - from
            val isLast = order == count - 1
            // Right edges are counted from the start of the row, so rounding errors do not add up.
            val right = if (isLast && isFull) width else (height * sum + gap * order).roundToInt().coerceIn(left + 1, maxOf(left + 1, width))
            starts[index] = from
            widths[index] = right - left
            heights[index] = height.roundToInt().coerceAtLeast(1)
            gaps[index] = if (isLast) 0 else gap.coerceAtMost((width - right).coerceAtLeast(0))
            left = right + gap
        }
    }

    fun height(count: Int, sum: Float) = (width - gap * (count - 1)) / sum

    var start = 0
    var sum = 0f
    var index = 0
    while (index < ratios.size) {
        sum += ratios[index]
        val count = index - start + 1
        val full = height(count, sum)
        if (full > target) {
            index++
            continue
        }
        // The row is full. Without the last picture its height may be closer to the wanted one.
        val shorter = if (count > 1) height(count - 1, sum - ratios[index]) else Float.MAX_VALUE
        if (shorter - target < target - full) {
            place(start, index, shorter, isFull = true)
            start = index
        } else {
            place(start, index + 1, full, isFull = true)
            index++
            start = index
        }
        sum = 0f
    }
    if (start < ratios.size) place(start, ratios.size, minOf(target.toFloat(), height(ratios.size - start, sum)), isFull = false)
    return Justified(widths, heights, gaps, starts)
}

/** Very long pictures show their middle: otherwise one would fill the screen or shrink to a strip. */
private fun ratio(item: Item): Float {
    val width = item.width ?: return 1f
    val height = item.height ?: return 1f
    return (width.toFloat() / height).coerceIn(0.35f, 4f)
}

/** One-pixel cells: the number of cells a tile takes sets its width. */
private object PixelCells : GridCells {
    override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> = List(availableSize) { 1 }
}

@Composable
internal fun JustifiedGrid(
    items: List<Item>,
    state: LazyGridState,
    view: ViewOptions,
    /** `null` when tiles cannot be selected by drawing a finger over them. */
    sweep: SweepState? = null,
    tile: @Composable (Item, TileSize) -> Unit,
) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val density = LocalDensity.current
    val side = 8.dp
    val width = constraints.maxWidth - with(density) { side.roundToPx() } * 2
    if (width <= 0 || constraints.maxWidth == Constraints.Infinity) return@BoxWithConstraints
    val target = with(density) { (MIN_ROW + (MAX_ROW - MIN_ROW) * view.size.coerceIn(0f, 1f)).dp.roundToPx() }
    val gap = with(density) { (if (view.hasCaption) 8 else 4).dp.roundToPx() }
    val layout = remember(items, width, target, gap) {
        justify(FloatArray(items.size) { ratio(items[it]) }, width, target, gap)
    }
    val place = remember(state) { Place() }
    SideEffect {
        val old = place.layout
        if (old != null && old !== layout && place.items === items) {
            // Another size means other rows. One item keeps the place, or the list would creep while the
            // slider moves: the grid stops at the start of a row every time.
            val first = state.firstVisibleItemIndex.coerceIn(items.indices)
            if (first != place.index && (place.index !in items.indices || old.rowStart(place.index) != first)) place.index = first
            state.requestScrollToItem(place.index)
        }
        if (place.items !== items) place.index = -1
        place.items = items
        place.layout = layout
    }
    LazyVerticalGrid(
        columns = PixelCells,
        state = state,
        contentPadding = PaddingValues(horizontal = side),
        modifier = Modifier.fillMaxSize().then(if (sweep == null) Modifier else Modifier.sweep(sweep, state, side)),
    ) {
        itemsIndexed(
            items,
            key = { _, item -> item.id },
            span = { index, _ -> GridItemSpan(layout.span(index).coerceIn(1, maxLineSpan)) },
            contentType = { _, _ -> 0 },
        ) { index, item -> tile(item, layout[index]) }
    }
}

/** The item kept at the top while the size changes. */
private class Place {
    var items: List<Item>? = null
    var layout: Justified? = null
    var index = -1
}

/**
 * The grid state for [JustifiedGrid]. The usual one will not do: it keeps the rows around the screen by their numbers,
 * and after a change of size or width the numbers differ, so Compose creates every tile between the old and the new number.
 */
@Suppress("DEPRECATION") // the replacement is that very cache by row number
@OptIn(ExperimentalFoundationApi::class)
internal fun justifiedState() = LazyGridState(prefetchStrategy = NextRow())

/** Prepares one row ahead in the direction of scrolling. */
@Suppress("DEPRECATION")
@OptIn(ExperimentalFoundationApi::class)
private class NextRow : LazyGridPrefetchStrategy {
    private var row = -1
    private var handles = emptyList<LazyLayoutPrefetchState.PrefetchHandle>()

    override fun LazyGridPrefetchScope.onScroll(delta: Float, layoutInfo: LazyGridLayoutInfo) {
        val shown = layoutInfo.visibleItemsInfo
        if (shown.isEmpty()) return
        val isForward = delta < 0
        val next = if (isForward) shown.last().row + 1 else shown.first().row - 1
        val isInside = if (isForward) shown.last().index < layoutInfo.totalItemsCount - 1 else next >= 0
        if (!isInside || next == row) return
        cancel()
        row = next
        handles = scheduleLinePrefetch(next)
    }

    override fun LazyGridPrefetchScope.onVisibleItemsUpdated(layoutInfo: LazyGridLayoutInfo) {
        val shown = layoutInfo.visibleItemsInfo
        // The row is on screen already, or the numbers have changed.
        if (row != -1 && (shown.isEmpty() || row !in shown.first().row - 1..shown.last().row + 1)) cancel()
    }

    override fun NestedPrefetchScope.onNestedPrefetch(firstVisibleItemIndex: Int) = Unit

    private fun cancel() {
        handles.forEach { it.cancel() }
        handles = emptyList()
        row = -1
    }
}

/** The row height in dp at the smallest and the largest size. */
private const val MIN_ROW = 80f
private const val MAX_ROW = 420f
