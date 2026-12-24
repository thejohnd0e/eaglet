package com.thejohnd0e.eaglet.gallery

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** Selecting a run of tiles without lifting the finger. A tile starts it with its own long press. */
internal class SweepState(private val onReach: (String) -> Unit) {
    private var last: Any? = null
    private var isActive = false
    internal var finger = Offset.Zero

    /** Pixels per second while the finger is near the edge. */
    internal var speed by mutableFloatStateOf(0f)

    fun start(id: String) {
        last = id
        isActive = true
    }

    internal fun end() {
        isActive = false
        speed = 0f
    }

    internal fun isRunning() = isActive

    /** The key of the tile under the finger is its item's ID. Between tiles nothing changes. */
    internal fun reach(grid: LazyGridState, side: Int) {
        val x = finger.x.roundToInt() - side
        val y = finger.y.roundToInt()
        val key = grid.layoutInfo.visibleItemsInfo.firstOrNull {
            x >= it.offset.x && x < it.offset.x + it.size.width && y >= it.offset.y && y < it.offset.y + it.size.height
        }?.key
        if (key == null || key == last) return
        last = key
        onReach(key as String)
    }
}

/** Follows the finger after the long press and scrolls the grid while it is near the top or the bottom. */
internal fun Modifier.sweep(sweep: SweepState, grid: LazyGridState, side: Dp): Modifier = composed {
    val sidePx = with(LocalDensity.current) { side.roundToPx() }
    LaunchedEffect(sweep, sweep.speed != 0f) {
        var before = 0L
        while (sweep.speed != 0f) {
            val now = withFrameNanos { it }
            if (before != 0L) {
                grid.scrollBy(sweep.speed * ((now - before) / 1e9f).coerceAtMost(0.05f))
                sweep.reach(grid, sidePx)
            }
            before = now
        }
    }
    pointerInput(sweep, grid, sidePx) {
        val edge = EDGE.toPx()
        awaitEachGesture {
            // Before the tiles: once a sweep has begun, neither they nor scrolling get the movement.
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            sweep.end()
            // Where the finger was when the tile was held.
            var start = down.position
            var isMoving = false
            try {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                    if (sweep.isRunning()) {
                        val at = change.position
                        // A finger that only holds a tile trembles, and near the edge the grid would run away from under it.
                        if ((at - start).getDistance() > viewConfiguration.touchSlop) isMoving = true
                        if (isMoving) {
                            sweep.finger = at
                            sweep.reach(grid, sidePx)
                            val depth = when {
                                at.y < edge && at.y < start.y -> at.y - edge
                                at.y > size.height - edge && at.y > start.y -> at.y - (size.height - edge)
                                else -> 0f
                            }
                            sweep.speed = (depth / edge).coerceIn(-1f, 1f) * SPEED.toPx()
                        }
                        change.consume()
                    } else {
                        start = change.position
                    }
                    if (!change.pressed) break
                }
            } finally {
                sweep.end()
            }
        }
    }
}

private val EDGE = 72.dp
private val SPEED = 1400.dp
