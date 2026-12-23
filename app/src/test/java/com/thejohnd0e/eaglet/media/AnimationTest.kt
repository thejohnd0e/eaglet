package com.thejohnd0e.eaglet.media

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimationTest {
    private fun build(block: DataOutputStream.() -> Unit) =
        ByteArrayOutputStream().also { DataOutputStream(it).block() }.toByteArray()

    private fun gif(frames: Int) = build {
        writeBytes("GIF89a")
        write(byteArrayOf(1, 0, 1, 0, 0x80.toByte(), 0, 0))
        write(ByteArray(6) { 0x2C })
        repeat(frames) {
            write(byteArrayOf(0x21, 0xF9.toByte(), 4, 0, 0, 0, 0, 0))
            write(byteArrayOf(0x2C, 0, 0, 0, 0, 1, 0, 1, 0, 0, 2, 2, 0x2C, 1, 0))
        }
        write(0x3B)
    }

    private fun webp(flags: Int) = build {
        writeBytes("RIFF"); writeInt(0); writeBytes("WEBPVP8X"); writeInt(0x0A000000); write(flags); write(ByteArray(9))
    }

    private fun png(vararg chunks: String) = build {
        write(0x89); writeBytes("PNG\r\n\u001a\n")
        chunks.forEach { writeInt(5); writeBytes(it); write(ByteArray(9)) }
    }

    private fun check(bytes: ByteArray) = isAnimated(bytes.inputStream())

    @Test
    fun gif() {
        assertFalse(check(gif(1)))
        assertTrue(check(gif(2)))
        assertFalse(check(gif(2).copyOf(30)))
    }

    @Test
    fun webpAndPng() {
        assertEquals(listOf(true, false), listOf(0x12, 0x10).map { check(webp(it)) })
        assertTrue(check(png("IHDR", "acTL", "IDAT")))
        assertFalse(check(png("IHDR", "IDAT", "acTL")))
    }

    @Test
    fun others() {
        assertFalse(check(ByteArray(0)))
        assertFalse(check(ByteArray(500) { 0x21 }))
    }

    @Test
    fun sampling() {
        assertEquals(1, ImageDecoder.sampleSize(640, 480, 512))
        assertEquals(4, ImageDecoder.sampleSize(4000, 3000, 1000))
        assertEquals(2, ImageDecoder.sampleSize(6000, 8000, 4096))
        assertEquals(1, ImageDecoder.sampleSize(10, 10, 512))
    }
}
