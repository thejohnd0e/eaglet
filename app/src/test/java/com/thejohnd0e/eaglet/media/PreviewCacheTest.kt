package com.thejohnd0e.eaglet.media

import com.thejohnd0e.eaglet.library.SessionKey
import com.thejohnd0e.eaglet.library.demoItem
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PreviewCacheTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val dir by lazy { File(temp.root, "previews") }
    private val session = SessionKey("p", "h", "s", """x:\demo\one.library""")

    private fun bytes(size: Int) = ByteArray(size) { it.toByte() }

    @Test
    fun isolation() {
        val item = demoItem("A1")
        val keyA = PreviewCache.key(session, item, 512)
        assertEquals(keyA, PreviewCache.key(session, item.copy(name = "another name"), 512))
        listOf(
            PreviewCache.key(session.copy(root = """x:\demo\two.library"""), item, 512),
            PreviewCache.key(session.copy(profileId = "p2"), item, 512),
            PreviewCache.key(session, item.copy(id = "A2"), 512),
            PreviewCache.key(session, item.copy(lastModified = 5), 512),
            PreviewCache.key(session, item.copy(size = 11), 512),
            PreviewCache.key(session, item, 1024),
        ).forEach { keyB -> assertNotEquals(keyA, keyB) }
        assertTrue(keyA.matches(Regex("[0-9a-f]{64}")))
    }

    @Test
    fun leastRecentlyUsedLeavesFirst() {
        val cache = PreviewCache(dir, limit = 100)
        listOf("a", "b", "c").forEach { cache.write(it, bytes(30)) }
        cache.read("a")
        cache.write("d", bytes(30))
        assertNull(cache.read("b"))
        assertArrayEquals(bytes(30), cache.read("a"))
        assertEquals(90, cache.bytes)
        assertEquals(90, dir.listFiles()!!.sumOf { it.length() })
    }

    @Test
    fun neverExceedsLimit() {
        val cache = PreviewCache(dir, limit = 1000)
        repeat(200) {
            cache.write("k${it % 37}", bytes(1 + it * 13 % 400))
            assertTrue(cache.bytes <= 1000)
            assertEquals(cache.bytes, dir.listFiles()!!.sumOf { file -> file.length() })
        }
        cache.write("huge", bytes(1001))
        assertNull(cache.read("huge"))
    }

    @Test
    fun survivesRestartAndDropsUnfinished() {
        PreviewCache(dir, 100).apply { write("a", bytes(40)); write("b", bytes(40)) }
        File(dir, "a").setLastModified(2_000)
        File(dir, "b").setLastModified(1_000)
        File(dir, "c.part").writeBytes(bytes(10))
        val cache = PreviewCache(dir, 100)
        assertEquals(80, cache.bytes)
        assertFalse(File(dir, "c.part").exists())
        cache.write("d", bytes(40))
        assertNull(cache.read("b"))
        assertArrayEquals(bytes(40), cache.read("a"))
        assertEquals(40, PreviewCache(dir, 50).bytes)
    }

    @Test
    fun unwantedAndClearedAreGone() {
        val cache = PreviewCache(dir, 100)
        cache.write("a", bytes(10)) { false }
        assertNull(cache.read("a"))
        cache.write("a", bytes(10))
        cache.clear()
        assertNull(cache.read("a"))
        assertEquals(0L to 0, cache.bytes to dir.listFiles()!!.size)
    }

    @Test
    fun fileRemovedBySystemIsAMiss() {
        val cache = PreviewCache(dir, 100)
        cache.write("a", bytes(10))
        File(dir, "a").delete()
        assertNull(cache.read("a"))
        assertEquals(0, cache.bytes)
    }
}
