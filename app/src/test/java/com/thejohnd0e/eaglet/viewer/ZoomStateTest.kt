package com.thejohnd0e.eaglet.viewer

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomStateTest {
    private val zoom = ZoomState().apply { measure(Size(1000f, 2000f), Size(500f, 500f)) }

    @Test
    fun pointUnderFingersStays() {
        zoom.transform(Offset(800f, 1000f), Offset.Zero, 2f)
        assertEquals(2f, zoom.scale)
        // A point 300 from the middle is now 600 from it: the offset brings it back under the finger.
        assertEquals(Offset(-300f, 0f), zoom.offset)
    }

    @Test
    fun imageDoesNotLeaveTheScreen() {
        zoom.transform(Offset(500f, 1000f), Offset.Zero, 2f)
        zoom.transform(Offset(500f, 1000f), Offset(9000f, 9000f), 1f)
        // A 2000×2000 picture in a 1000×2000 window: it can only be moved sideways.
        assertEquals(Offset(500f, 0f), zoom.offset)
    }

    @Test
    fun scaleHasLimits() {
        zoom.transform(Offset.Zero, Offset.Zero, 0.1f)
        assertFalse(zoom.isZoomed)
        assertEquals(Offset.Zero, zoom.offset)
        zoom.transform(Offset.Zero, Offset.Zero, 100f)
        assertEquals(4f, zoom.scale)
        zoom.reset()
        zoom.measure(Size(1000f, 1000f), Size(8000f, 4000f))
        zoom.transform(Offset.Zero, Offset.Zero, 100f)
        assertEquals(16f, zoom.scale)
    }

    @Test
    fun doubleTapToggles() {
        zoom.toggle(Offset(500f, 1000f))
        assertTrue(zoom.isZoomed)
        zoom.toggle(Offset(500f, 1000f))
        assertFalse(zoom.isZoomed)
    }

    @Test
    fun sizes() {
        assertEquals(listOf("0 B", "999 B", "1.0 KB", "2.9 MB", "500 MB"), listOf(0L, 999L, 1000L, 3_041_389L, 524_288_000L).map(::sizeText))
    }
}
