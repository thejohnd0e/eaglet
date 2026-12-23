package com.thejohnd0e.eaglet.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import com.thejohnd0e.eaglet.eagle.EagleFailure
import com.thejohnd0e.eaglet.eagle.Item
import com.thejohnd0e.eaglet.library.FakeEagle
import com.thejohnd0e.eaglet.library.LibrarySession
import com.thejohnd0e.eaglet.library.MemoryStore
import com.thejohnd0e.eaglet.library.Problem
import com.thejohnd0e.eaglet.library.SessionRef
import com.thejohnd0e.eaglet.library.demoCredentials
import com.thejohnd0e.eaglet.library.demoFolder
import com.thejohnd0e.eaglet.library.demoItem
import com.thejohnd0e.eaglet.library.demoProfile
import com.thejohnd0e.eaglet.smb.Entry
import com.thejohnd0e.eaglet.smb.FakeShare
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaLoaderTest {
    private val root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "media-${UUID.randomUUID()}")
    private val incoming = File(root, "incoming")
    private val previews = File(root, "previews")
    private val cache = PreviewCache(previews)
    private val dirs = mutableMapOf<String, List<Entry>>()
    private val share = FakeShare(dirs)
    private val eagle = FakeEagle().apply { items = emptyList() }
    private val loader: MediaLoader by lazy { MediaLoader(session, cache, incoming) }
    private val session: LibrarySession =
        LibrarySession(MemoryStore(), { _, _ -> eagle }, { _, _ -> share }, onForget = { loader.clear() })

    init {
        dirs["one.library/images"] = emptyList()
    }

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    private fun connect(): SessionRef = runBlocking { session.connect(demoProfile, demoCredentials) }

    private fun dir(id: String) = "one.library/images/$id.info"

    /** Puts an item's files in place; [sizes] overrides the size without making the contents. */
    private fun put(id: String, vararg files: Pair<String, ByteArray>, sizes: Map<String, Long> = emptyMap()) {
        dirs[dir(id)] = files.map { (name, data) -> Entry(name, data.size.toLong(), false) } + sizes.map { Entry(it.key, it.value, false) }
        files.forEach { (name, data) -> share.contents["${dir(id)}/$name"] = data }
    }

    private fun item(id: String, ext: String = "png"): Item = demoItem(id, name = id).copy(ext = ext)

    private fun image(width: Int, height: Int, format: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.BLUE)
        canvas.drawRect(0f, 0f, width / 2f, height.toFloat(), Paint().apply { color = Color.RED })
        return ByteArrayOutputStream().also { bitmap.compress(format, 95, it) }.toByteArray()
    }

    private fun bitmapOf(result: MediaResult) = when (result) {
        is MediaResult.Image -> result.bitmap
        is MediaResult.Cover -> result.bitmap
        else -> throw AssertionError("no picture: $result")
    }

    private fun size(result: MediaResult) = bitmapOf(result).let { it.width to it.height }

    @Test
    fun largeFallback() = runBlocking {
        put("A1", sizes = mapOf("A1.png" to 500L * 1024 * 1024))
        eagle.thumbnails["A1"] = """X:\Demo\one.library\images\A1.info\A1.png"""
        val ref = connect()
        assertEquals(MediaResult.NoPreview, loader.preview(ref, item("A1"), 300))
        assertEquals(MediaResult.NoPreview, loader.original(ref, item("A1"), 2000))
        assertEquals(0, share.opens)
    }

    @Test
    fun understatedSizeStopsAtTheLimit() = runBlocking {
        put("A1", sizes = mapOf("A1.png" to 10L))
        var served = 0L
        share.stream = {
            object : InputStream() {
                override fun read() = 0
                override fun read(b: ByteArray, off: Int, len: Int) = len.also { served += it }
            }
        }
        assertEquals(MediaResult.NoPreview, loader.preview(connect(), item("A1"), 300))
        assertTrue("read $served", served <= 17L * 1024 * 1024)
    }

    @Test
    fun previewIsScaledAndCached() = runBlocking {
        put("A1", "A1.png" to image(10, 10), "A1_thumbnail.png" to image(1500, 900))
        val ref = connect()
        assertEquals(512 to 307, size(loader.preview(ref, item("A1"), 300)))
        assertEquals(1 to 1, share.opens to previews.listFiles()!!.size)
        assertEquals(512 to 307, size(loader.preview(ref, item("A1"), 500)))
        // A new loader does not remember the picture and takes it from the disk.
        assertEquals(512 to 307, size(MediaLoader(session, cache, incoming).preview(ref, item("A1"), 300)))
        assertEquals(1, share.opens)
        assertTrue(cache.bytes in 1..256L * 1024 * 1024)
        loader.preview(ref, item("A1").copy(lastModified = 7), 300)
        assertEquals(2, share.opens)
        assertEquals(0, incoming.listFiles()!!.size)
    }

    @Test
    fun damagedCacheEntryIsReplaced() = runBlocking {
        put("A1", "A1.png" to image(40, 20))
        val ref = connect()
        loader.preview(ref, item("A1"), 300)
        previews.listFiles()!!.single().writeBytes(ByteArray(20))
        assertEquals(40 to 20, size(MediaLoader(session, cache, incoming).preview(ref, item("A1"), 300)))
        assertEquals(2, share.opens)
    }

    @Test
    fun coversAndTiles() = runBlocking {
        put("V1", "V1.mp4" to ByteArray(50), "V1_thumbnail.png" to image(64, 32))
        put("V2", "V2.mp4" to ByteArray(50))
        eagle.thumbnails["V2"] = """X:\Demo\one.library\images\V2.info\V2.mp4"""
        val ref = connect()
        assertTrue(loader.preview(ref, item("V1", "mp4"), 300) is MediaResult.Cover)
        assertTrue(loader.original(ref, item("V1", "mp4"), 300) is MediaResult.Cover)
        assertEquals(1, share.opens)
        assertEquals(MediaResult.NoPreview, loader.preview(ref, item("V2", "mp4"), 300))
        assertEquals(1, share.opens)
    }

    @Test
    fun brokenImageIsATileAndAskedOnce() = runBlocking {
        put("A1", "A1.png" to ByteArray(300) { 7 })
        val ref = connect()
        repeat(2) { assertEquals(MediaResult.NoPreview, loader.preview(ref, item("A1"), 300)) }
        assertEquals(1, share.opens)
        assertEquals(0L, cache.bytes)
        put("A1", "A1.png" to image(8, 8))
        loader.retryMisses()
        assertEquals(8 to 8, size(loader.preview(ref, item("A1"), 300)))
    }

    @Test
    fun cutOffFileIsAnErrorNotAPicture() = runBlocking {
        val whole = image(400, 400, Bitmap.CompressFormat.JPEG)
        put("A1", sizes = mapOf("A1.jpg" to whole.size.toLong()))
        share.contents["${dir("A1")}/A1.jpg"] = whole.copyOf(whole.size / 2)
        val ref = connect()
        assertEquals(MediaResult.Failed(Problem.SMB_ERROR), loader.preview(ref, item("A1", "jpg"), 300))
        assertEquals(0L, cache.bytes)
        share.contents["${dir("A1")}/A1.jpg"] = whole
        assertEquals(400 to 400, size(loader.preview(ref, item("A1", "jpg"), 300)))
    }

    @Test
    fun exifRotation() = runBlocking {
        val file = File(root, "turned.jpg").apply { parentFile!!.mkdirs(); writeBytes(image(80, 40, Bitmap.CompressFormat.JPEG)) }
        ExifInterface(file).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        put("A1", "A1.jpg" to file.readBytes())
        val ref = connect()
        for (result in listOf(loader.preview(ref, item("A1", "jpg"), 300), loader.original(ref, item("A1", "jpg"), 300))) {
            assertEquals(40 to 80, size(result))
            val bitmap = bitmapOf(result)
            assertTrue(Color.red(bitmap.getPixel(20, 10)) > 200)
            assertTrue(Color.blue(bitmap.getPixel(20, 70)) > 200)
        }
    }

    @Test
    fun originalFitsTheScreen() = runBlocking {
        put("A1", "A1.png" to image(3000, 1500), "A1_thumbnail.png" to image(30, 15))
        val result = loader.original(connect(), item("A1"), 1000)
        assertEquals(1000 to 500, size(result))
        assertEquals(false, (result as MediaResult.Image).isAnimated)
        assertEquals(0L, cache.bytes)
        assertEquals(0, incoming.listFiles()!!.size)
    }

    @Test
    fun fourReadsAtMost() = runBlocking {
        val ids = List(12) { "P$it" }
        val picture = image(8, 8)
        ids.forEach { put(it, sizes = mapOf("$it.png" to picture.size.toLong())) }
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val full = CountDownLatch(4)
        share.stream = {
            object : InputStream() {
                val data = picture.inputStream()
                var started = false
                override fun read() = data.read()
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (!started) {
                        started = true
                        peak.accumulateAndGet(active.incrementAndGet(), ::maxOf)
                        full.countDown()
                        full.await(5, TimeUnit.SECONDS)
                        Thread.sleep(50)
                    }
                    return data.read(b, off, len)
                }
                override fun close() {
                    if (started) active.decrementAndGet()
                    started = false
                }
            }
        }
        val ref = connect()
        val results = ids.map { async(Dispatchers.Default) { loader.preview(ref, item(it), 300) } }.awaitAll()
        assertTrue(results.all { it is MediaResult.Image })
        assertEquals(4, peak.get())
    }

    @Test
    fun cancellationStopsReading() = runBlocking {
        put("A1", sizes = mapOf("A1.png" to 1000L))
        val reading = CountDownLatch(1)
        val closed = CountDownLatch(1)
        share.stream = {
            object : InputStream() {
                override fun read(): Int {
                    reading.countDown()
                    closed.await(10, TimeUnit.SECONDS)
                    throw IOException("closed")
                }
                override fun read(b: ByteArray, off: Int, len: Int) = read()
                override fun close() = closed.countDown()
            }
        }
        val ref = connect()
        val job = launch(Dispatchers.Default) { loader.preview(ref, item("A1"), 300) }
        assertTrue(reading.await(5, TimeUnit.SECONDS))
        withTimeout(2_000) { job.cancelAndJoin() }
        assertEquals(0L, closed.count)
        assertEquals(0L to 0, cache.bytes to incoming.listFiles()!!.size)
    }

    @Test
    fun switchedOrHiddenIsOutdated() = runBlocking {
        put("A1", "A1.png" to image(8, 8))
        eagle.folders = listOf(demoFolder("closed", true))
        val ref = connect()
        assertEquals(MediaResult.Outdated, loader.preview(ref, item("A1").copy(folders = listOf("closed")), 300))
        assertEquals(0, share.opens)
        share.contents.clear()
        share.stream = {
            runBlocking { eagle.path = """X:\Demo\two.library"""; session.retry() }
            image(8, 8).inputStream()
        }
        assertEquals(MediaResult.Outdated, loader.preview(ref, item("A1"), 300))
        assertEquals(0L, cache.bytes)
        assertEquals(MediaResult.Outdated, loader.original(ref, item("A1"), 300))
    }

    @Test
    fun oldThumbnailCallIsOptional() = runBlocking {
        put("A1", "A1.psd" to ByteArray(9), "A1_thumbnail.png" to image(8, 8))
        val ref = connect()
        eagle.failure = EagleFailure.UNAUTHORIZED
        assertTrue(loader.preview(ref, item("A1", "psd"), 300) is MediaResult.Cover)
        eagle.failure = EagleFailure.TIMEOUT
        assertEquals(MediaResult.Failed(Problem.COMPUTER_SILENT), loader.preview(ref, item("A2"), 300))
    }

    @Test
    fun forgetClearsEverything() = runBlocking {
        put("A1", "A1.png" to image(8, 8))
        val ref = connect()
        loader.preview(ref, item("A1"), 300)
        session.forget()
        assertEquals(0, previews.listFiles()!!.size)
        assertEquals(MediaResult.Outdated, loader.preview(ref, item("A1"), 300))
    }
}
