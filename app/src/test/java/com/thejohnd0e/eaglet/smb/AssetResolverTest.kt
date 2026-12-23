package com.thejohnd0e.eaglet.smb

import com.thejohnd0e.eaglet.connection.Profile
import com.thejohnd0e.eaglet.eagle.Item
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AssetResolverTest {
    private val profile = Profile("p1", "192.168.0.5", 41595, """F:\LIB_Demo""", "Eagle", "")
    private val library = """F:\LIB_Demo\test.library"""
    private val dir = "test.library/images/A1.info"
    private val prefix = "F:/LIB_Demo/test.library/images/A1.info/"
    private lateinit var share: FakeShare

    private fun item(name: String, ext: String = "png", id: String = "A1") =
        Item(id, name, ext, null, null, null, null, null, null, null, emptyList(), emptyList(), false)

    private fun file(name: String) = Entry(name, 10, isLink = false)

    private fun resolve(item: Item, thumbnail: String?, vararg entries: Entry): Assets {
        share = FakeShare(mapOf(dir to entries.toList() + file("metadata.json")))
        return runBlocking { AssetResolver(profile, library, share).resolve(item, thumbnail) }
            .also { assertEquals(0, share.opens) }
    }

    private fun check(original: String?, preview: String?, actual: Assets) =
        assertEquals(listOf(original, preview), listOf(actual.original, actual.preview).map { it?.segments?.last() })

    @Test
    fun literalPlus() {
        val entries = arrayOf(file("Forêt + 1.png"), file("Forêt + 1_thumbnail.png"))
        check("Forêt + 1.png", "Forêt + 1_thumbnail.png", resolve(item("Forêt + 1"), prefix + "Forêt%20+%201_thumbnail.png", *entries))
        check("Forêt + 1.png", "Forêt + 1_thumbnail.png", resolve(item("Forêt + 1"), prefix + "Forêt + 1_thumbnail.png", *entries))
        assertEquals("$dir/Forêt + 1.png", resolve(item("Forêt + 1"), null, *entries).original?.relative)
    }

    @Test
    fun literalPercentInName() {
        check("a%20b.png", "a%20b_thumbnail.png", resolve(item("a%20b"), prefix + "a%20b_thumbnail.png", file("a%20b.png"), file("a%20b_thumbnail.png")))
        check("100% cotton.png", "100% cotton.png", resolve(item("100% cotton"), prefix + "100% cotton.png", file("100% cotton.png")))
    }

    @Test
    fun twoCandidatesAreRefused() {
        val assets = resolve(item("x"), prefix + "a%20b.png", file("a%20b.png"), file("a b.png"), file("x.png"))
        assertNull(assets.preview)
        assertEquals("x.png", assets.original?.segments?.last())
    }

    @Test
    fun doubleEncodingIsDecodedOnce() {
        check("x.png", null, resolve(item("x"), prefix + "a%2520b.png", file("x.png"), file("a b.png")))
        check("x.png", "a%20b.png", resolve(item("x"), prefix + "a%2520b.png", file("x.png"), file("a%20b.png")))
        check("x.png", null, resolve(item("x"), prefix + "..%252fb.png", file("x.png"), file("b.png")))
    }

    @Test
    fun previewCanBeTheOriginal() {
        check("Forêt.jpg", "Forêt.jpg", resolve(item("Forêt", "jpg"), prefix + "For%C3%AAt.jpg", file("Forêt.jpg")))
        check("Other.jpg", "Other.jpg", resolve(item("Forêt", "jpg"), prefix + "Other.jpg", file("Other.jpg")))
    }

    @Test
    fun thumbnailApiUnavailable() {
        check("Forêt.psd", "Forêt_thumbnail.png", resolve(item("Forêt", "psd"), null, file("Forêt.psd"), file("Forêt_thumbnail.png")))
        check("Forêt.png", null, resolve(item("Forêt"), null, file("Forêt.png")))
        check("a.png", null, resolve(item("a"), null, file("a.png"), file("b_thumbnail.png"), file("c_thumbnail.png")))
    }

    @Test
    fun originalFallbackMustBeUnique() {
        check("b.PNG", "b_thumbnail.png", resolve(item("a?b"), null, file("b.PNG"), file("b_thumbnail.png"), file("b.txt")))
        check(null, null, resolve(item("a"), null, file("b.png"), file("c.png")))
        check("a.png", null, resolve(item("a"), null, file("a.png"), file("c.png")))
        check("b.png", "cover.png", resolve(item("a"), prefix + "cover.png", file("b.png"), file("cover.png")))
        check(null, null, resolve(item("a", "json"), null))
        check(null, null, resolve(item("metadata", "json"), null))
    }

    @Test
    fun foreignPreviewPathIsRefused() {
        listOf(
            "F:/LIB_Demo/test.library/images/B9.info/p.png",
            "F:/LIB_Demo/other.library/images/A1.info/p.png",
            "F:/LIB_Demo/test.library/images/A1.info/sub/p.png",
            "F:/LIB_Demo/test.library/images/A1.info/../A1.info/p.png",
            "//192.168.0.9/LIB_Demo/test.library/images/A1.info/p.png",
            prefix + "sub%2fp.png",
            prefix + "%2e%2e%5cp.png",
            prefix + "p.png:stream",
            prefix + "missing.png",
            "https://example.com/p.png",
        ).forEach { path ->
            val assets = resolve(item("a"), path, file("a.png"), file("p.png"))
            assertNull(path, assets.preview)
            assertEquals(path, "a.png", assets.original?.segments?.last())
        }
    }

    @Test
    fun linksAndFoldersAreNotFiles() {
        val link = Entry("a.png", 10, isLink = true)
        val folder = Entry("a.png", 0, isLink = false, isDirectory = true)
        check(null, null, resolve(item("a"), prefix + "a.png", link))
        check(null, null, resolve(item("a"), prefix + "a.png", folder))
    }

    @Test
    fun badIdNeverReachesTheNetwork() {
        listOf("", "..", "A1/../B9", """A1\B9""", "A1.info", "A1:x", "A 1", "A%2f").forEach {
            assertEquals(Assets(null, null), resolve(item("a", id = it), null, file("a.png")))
            assertEquals(0, share.lists)
        }
    }

    @Test
    fun libraryOutsideShareIsRefused() {
        val outside = FakeShare()
        assertThrows(PathRefusedException::class.java) { AssetResolver(profile, """G:\other.library""", outside) }
        assertEquals(0, outside.lists + outside.opens)
    }

    @Test
    fun missingFolderIsNotAnError() {
        assertEquals(Assets(null, null), resolve(item("a", id = "Z9"), null, file("a.png")))
    }

    /** The read hangs until the stream is closed: this is how the network behaves on cancelling. */
    private class HangingStream : InputStream() {
        val reading = CountDownLatch(1)
        val closed = CountDownLatch(1)

        override fun read(): Int {
            reading.countDown()
            check(closed.await(10, TimeUnit.SECONDS)) { "the stream was not closed" }
            throw IOException("closed")
        }

        override fun close() = closed.countDown()
    }

    @Test
    fun cancellationClosesTheFile() = runBlocking {
        val hanging = HangingStream()
        val source = FakeShare().apply { stream = { hanging } }
        val path = SharePath("Eagle", listOf("a.png"))
        val job = async(Dispatchers.Default) { source.read(path) { it.read() } }
        assertTrue(hanging.reading.await(5, TimeUnit.SECONDS))
        withTimeout(5_000) { job.cancelAndJoin() }
        assertEquals(0L, hanging.closed.count)
        assertTrue(job.getCompletionExceptionOrNullSafe() is CancellationException)
    }

    @Test
    fun failedReadClosesTheFile() {
        val hanging = HangingStream()
        val source = FakeShare().apply { stream = { hanging } }
        assertThrows(IOException::class.java) {
            runBlocking { source.read(SharePath("Eagle", listOf("a.png"))) { throw IOException("demo") } }
        }
        assertEquals(0L, hanging.closed.count)
    }

    private suspend fun kotlinx.coroutines.Deferred<*>.getCompletionExceptionOrNullSafe(): Throwable? =
        try {
            await()
            null
        } catch (e: Throwable) {
            e
        }
}
