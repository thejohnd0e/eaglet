package com.thejohnd0e.eaglet.gallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class JustifiedTest {
    private val random = Random(7)
    private val ratios = FloatArray(5000) { 0.35f + random.nextFloat() * 3.6f }

    private fun rows(layout: Justified) = (0 until layout.size).groupBy { layout.rowStart(it) }.values.toList()

    @Test
    fun fullRowsFillTheWidthAndKeepProportions() {
        for (width in listOf(300, 1041, 1800)) for (target in listOf(150, 400, 900)) {
            val layout = justify(ratios, width, target, 12)
            val rows = rows(layout)
            assertEquals(ratios.indices.toList(), rows.flatten())
            rows.forEachIndexed { number, row ->
                val height = layout[row.first()].height
                assertTrue(row.all { layout[it].height == height && layout[it].width > 0 })
                val used = row.sumOf { layout.span(it) }
                if (number < rows.lastIndex) assertEquals(width, used) else assertTrue(used <= width)
                row.forEach { assertTrue("$it", abs(layout[it].width - ratios[it] * height) <= 1 + ratios[it]) }
            }
        }
    }

    @Test
    fun heightStaysNearTheWish() {
        val layout = justify(ratios, 1800, 300, 12)
        val heights = rows(layout).dropLast(1).map { layout[it.first()].height }
        assertTrue(heights.average() in 270.0..330.0)
        assertTrue(heights.all { it in 180..480 })
    }

    @Test
    fun shortLastRowIsNotStretched() {
        val layout = justify(floatArrayOf(1f, 1f), 1800, 300, 12)
        assertEquals(300, layout[0].height)
        assertEquals(300, layout[0].width)
        assertEquals(0, justify(FloatArray(0), 1800, 300, 12).size)
    }
}
