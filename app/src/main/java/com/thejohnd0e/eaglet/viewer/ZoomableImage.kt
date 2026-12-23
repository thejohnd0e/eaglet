package com.thejohnd0e.eaglet.viewer

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.toSize
import kotlin.math.abs

/** The zoom of one file: the next one gets a new state. */
class ZoomState {
    var scale by mutableFloatStateOf(1f)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set
    private var area = Size.Zero
    private var image = Size.Zero

    val isZoomed: Boolean get() = scale > 1.01f

    /** The original replaces a preview of the same proportions, so the zoom is kept. */
    fun measure(area: Size, image: Size) {
        if (area == this.area && image == this.image) return
        this.area = area
        this.image = image
        offset = limit(offset, scale)
    }

    fun reset() {
        scale = 1f
        offset = Offset.Zero
    }

    /** [center] is the point of the screen that stays under the fingers. */
    fun transform(center: Offset, pan: Offset, zoom: Float) {
        val next = (scale * zoom).coerceIn(1f, maxScale())
        val fromMiddle = center - Offset(area.width / 2, area.height / 2)
        offset = limit((offset - fromMiddle) * (next / scale) + fromMiddle + pan, next)
        scale = next
    }

    fun toggle(center: Offset) = if (isZoomed) reset() else transform(center, Offset.Zero, DOUBLE_TAP)

    private fun fitted(): Size {
        if (image.width <= 0 || image.height <= 0) return area
        val ratio = minOf(area.width / image.width, area.height / image.height)
        return Size(image.width * ratio, image.height * ratio)
    }

    /** Small details of a large file must be visible at least pixel for pixel. */
    private fun maxScale(): Float = maxOf(MIN_MAX_SCALE, if (area.width > 0) 2 * image.width / fitted().width else 0f)

    private fun limit(offset: Offset, scale: Float): Offset {
        val shown = fitted()
        val x = ((shown.width * scale - area.width) / 2).coerceAtLeast(0f)
        val y = ((shown.height * scale - area.height) / 2).coerceAtLeast(0f)
        return Offset(offset.x.coerceIn(-x, x), offset.y.coerceIn(-y, y))
    }

    private companion object {
        const val DOUBLE_TAP = 2.5f
        const val MIN_MAX_SCALE = 4f
    }
}

@Composable
internal fun ZoomableImage(bitmap: Bitmap, zoom: ZoomState, onTap: () -> Unit, modifier: Modifier = Modifier) {
    val tap by rememberUpdatedState(onTap)
    val size = Size(bitmap.width.toFloat(), bitmap.height.toFloat())
    var area by remember { mutableStateOf(Size.Zero) }
    SideEffect { if (area != Size.Zero) zoom.measure(area, size) }
    Image(
        bitmap = remember(bitmap) { bitmap.asImageBitmap() },
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = modifier.fillMaxSize().clipToBounds()
            .onSizeChanged { area = it.toSize() }
            .pointerInput(zoom) { detectTapGestures(onDoubleTap = zoom::toggle, onTap = { tap() }) }
            .pointerInput(zoom) { transforms(zoom) }
            .graphicsLayer {
                scaleX = zoom.scale
                scaleY = zoom.scale
                translationX = zoom.offset.x
                translationY = zoom.offset.y
            },
    )
}

/** One finger on a picture that is not zoomed is left alone: that is the paging gesture. */
private suspend fun PointerInputScope.transforms(zoom: ZoomState) = awaitEachGesture {
    var pan = Offset.Zero
    var scale = 1f
    var isStarted = false
    awaitFirstDown(requireUnconsumed = false)
    do {
        val event = awaitPointerEvent()
        val isOurs = event.changes.count { it.pressed } > 1 || zoom.isZoomed
        if (isOurs && event.changes.none { it.isConsumed }) {
            val zoomChange = event.calculateZoom()
            val panChange = event.calculatePan()
            if (!isStarted) {
                scale *= zoomChange
                pan += panChange
                val stretch = abs(1 - scale) * event.calculateCentroidSize(useCurrent = false)
                isStarted = stretch > viewConfiguration.touchSlop || pan.getDistance() > viewConfiguration.touchSlop
            }
            if (isStarted) {
                val center = event.calculateCentroid(useCurrent = false)
                if (center != Offset.Unspecified) zoom.transform(center, panChange, zoomChange)
                event.changes.forEach { if (it.positionChanged()) it.consume() }
            }
        }
    } while (event.changes.any { it.pressed })
}
