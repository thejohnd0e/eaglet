package com.thejohnd0e.eaglet.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.LruCache
import com.thejohnd0e.eaglet.eagle.EagleException
import com.thejohnd0e.eaglet.eagle.EagleFailure
import com.thejohnd0e.eaglet.eagle.Item
import com.thejohnd0e.eaglet.library.LibrarySession
import com.thejohnd0e.eaglet.library.LiveLibrary
import com.thejohnd0e.eaglet.library.Problem
import com.thejohnd0e.eaglet.library.SessionRef
import com.thejohnd0e.eaglet.library.problemOf
import com.thejohnd0e.eaglet.smb.Assets
import com.thejohnd0e.eaglet.smb.PathRefusedException
import com.thejohnd0e.eaglet.smb.SharePath
import com.thejohnd0e.eaglet.smb.SmbException
import com.thejohnd0e.eaglet.smb.SmbFailure
import com.thejohnd0e.eaglet.smb.read
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

sealed interface MediaResult {
    /** The picture itself. [isAnimated] means only the first frame is shown; known only for an original. */
    data class Image(val bitmap: Bitmap, val isAnimated: Boolean = false) : MediaResult

    /** Eagle's cover for a file the device cannot show itself. */
    data class Cover(val bitmap: Bitmap) : MediaResult

    /** There is nothing to show: a type tile is needed. The file may still open in another app. */
    data object NoPreview : MediaResult

    /** Worth trying again. [problem] is `null` when the cause is the device itself, for example a full disk. */
    data class Failed(val problem: Problem?) : MediaResult

    /** The library changed or the item is hidden: what was shown for this reference must go. */
    data object Outdated : MediaResult
}

/** Reads pictures of the open library. [incoming] is the directory of unfinished downloads, cleared at start. */
class MediaLoader(
    private val session: LibrarySession,
    private val cache: PreviewCache,
    private val incoming: File,
) {
    private val permits = Semaphore(MAX_READS)
    private val misses: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val memory = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8 / 1024).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount / 1024 + 1
    }

    init {
        incoming.listFiles()?.forEach { it.delete() }
    }

    /** A ready picture from memory: shown at once, without an empty frame. */
    fun peek(ref: SessionRef, item: Item, edgePx: Int): MediaResult? {
        if (live(ref, item) == null) return null
        return memory[PreviewCache.key(ref.key, item, step(edgePx))]?.let { wrap(item, it) }
    }

    /** A small picture for the grid and the filmstrip. A large file is not read for it. */
    suspend fun preview(ref: SessionRef, item: Item, edgePx: Int): MediaResult {
        val live = live(ref, item) ?: return MediaResult.Outdated
        val edge = step(edgePx)
        val key = PreviewCache.key(ref.key, item, edge)
        memory[key]?.let { return wrap(item, it) }
        if (key in misses) return MediaResult.NoPreview
        return guarded(live) {
            val bitmap = cached(key) ?: permits.withPermit {
                val assets = live.assets(item)
                val (path, size) = when {
                    assets.preview != null && assets.preview != assets.original -> assets.preview to assets.previewSize
                    // A file that is not a picture cannot be its own cover.
                    assets.original != null && isPhoto(item.ext) -> assets.original to assets.originalSize
                    else -> null to null
                }
                if (path == null || (size ?: 0) > MAX_PREVIEW_BYTES) {
                    null
                } else {
                    fetch(live, path, size, MAX_PREVIEW_BYTES) { ImageDecoder.decode(it, edge) }?.also { save(live, key, it) }
                }
            }
            if (bitmap == null) misses += key
            bitmap?.let { remember(live, key, it) }
            bitmap?.let { wrap(item, it) } ?: MediaResult.NoPreview
        }
    }

    /** The file itself scaled to the screen. For types the device cannot show, the cover. */
    suspend fun original(ref: SessionRef, item: Item, edgePx: Int): MediaResult {
        if (!isPhoto(item.ext)) return preview(ref, item, edgePx)
        val live = live(ref, item) ?: return MediaResult.Outdated
        return guarded(live) {
            permits.withPermit {
                val assets = live.assets(item)
                val path = assets.original ?: throw SmbException(SmbFailure.MISSING)
                if ((assets.originalSize ?: 0) > MAX_ORIGINAL_BYTES) return@withPermit MediaResult.NoPreview
                fetch(live, path, assets.originalSize, MAX_ORIGINAL_BYTES) { file ->
                    ImageDecoder.decode(file, edgePx.coerceAtMost(MAX_ORIGINAL_EDGE))
                        ?.let { MediaResult.Image(it, file.inputStream().use(::isAnimated)) }
                } ?: MediaResult.NoPreview
            }
        }
    }

    /** After a manual refresh it is worth looking again for previews that were missing. */
    fun retryMisses() = misses.clear()

    /** Forgets everything about the connection. By then [LibrarySession.current] no longer returns the former reference. */
    suspend fun clear() = withContext(Dispatchers.IO) {
        synchronized(memory) { memory.evictAll() }
        misses.clear()
        cache.clear()
        incoming.listFiles()?.forEach { it.delete() }
        Unit
    }

    private fun step(edgePx: Int) = previewEdges.firstOrNull { it >= edgePx } ?: previewEdges.last()

    private fun live(ref: SessionRef, item: Item): LiveLibrary? =
        session.current(ref)?.takeIf { it.visibility.isOpen(item) }

    private fun isCurrent(live: LiveLibrary) = session.current(live.ref) != null

    private suspend fun guarded(live: LiveLibrary, block: suspend () -> MediaResult): MediaResult {
        val result = try {
            block()
        } catch (e: EagleException) {
            MediaResult.Failed(problemOf(e))
        } catch (e: SmbException) {
            MediaResult.Failed(problemOf(e))
        } catch (e: PathRefusedException) {
            MediaResult.Failed(problemOf(e))
        } catch (_: IOException) {
            MediaResult.Failed(null)
        }
        return if (isCurrent(live)) result else MediaResult.Outdated
    }

    /** Downloads a whole file to a temporary one and hands it to [use]. The file is deleted in any case. `null` when it is over [limit]. */
    private suspend fun <T> fetch(live: LiveLibrary, path: SharePath, size: Long?, limit: Long, use: (File) -> T?): T? =
        withContext(Dispatchers.IO) {
            incoming.mkdirs()
            if (incoming.usableSpace < (size ?: limit) + SPARE_BYTES) throw IOException("Not enough space")
            val file = File.createTempFile("file", null, incoming)
            try {
                val copied = live.share.read(path) { copy(it, file, limit) }
                when {
                    copied == null -> null
                    // A break without an error would give a picture that is half grey.
                    size != null && copied < size -> throw SmbException(SmbFailure.IO)
                    else -> withContext(Dispatchers.Default) { use(file) }
                }
            } finally {
                file.delete()
            }
        }

    private fun copy(stream: InputStream, file: File, limit: Long): Long? = file.outputStream().use { output ->
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) return total
            total += count
            if (total > limit) return null
            output.write(buffer, 0, count)
        }
        @Suppress("UNREACHABLE_CODE")
        total
    }

    private suspend fun cached(key: String): Bitmap? = withContext(Dispatchers.IO) {
        val bytes = cache.read(key) ?: return@withContext null
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: null.also { cache.remove(key) }
    }

    private suspend fun save(live: LiveLibrary, key: String, bitmap: Bitmap) = withContext(Dispatchers.IO) {
        val output = ByteArrayOutputStream()
        @Suppress("DEPRECATION")
        val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
        if (bitmap.compress(format, CACHE_QUALITY, output)) cache.write(key, output.toByteArray()) { isCurrent(live) }
    }

    private fun remember(live: LiveLibrary, key: String, bitmap: Bitmap) {
        synchronized(memory) { if (isCurrent(live)) memory.put(key, bitmap) }
    }

    private fun wrap(item: Item, bitmap: Bitmap) =
        if (isPhoto(item.ext)) MediaResult.Image(bitmap) else MediaResult.Cover(bitmap)

    private companion object {
        const val MAX_READS = 4
        const val MAX_PREVIEW_BYTES = 16L * 1024 * 1024
        const val MAX_ORIGINAL_BYTES = 256L * 1024 * 1024
        const val MAX_ORIGINAL_EDGE = 4096
        const val SPARE_BYTES = 32L * 1024 * 1024
        const val CACHE_QUALITY = 85

        /** Steps, so that a change of columns does not make everything download again. */
        val previewEdges = listOf(256, 512, 1024)
    }
}

private val answered = setOf(EagleFailure.UNAUTHORIZED, EagleFailure.HTTP, EagleFailure.REJECTED, EagleFailure.MALFORMED)

/** The item's files by Eagle's hint, or by the contents of its folder without one. */
internal suspend fun LiveLibrary.assets(item: Item): Assets {
    val thumbnail = try {
        api.thumbnail(item.id)
    } catch (e: EagleException) {
        // The old call may be closed or know nothing about the item: look in its folder instead.
        if (e.failure !in answered) throw e
        null
    }
    return resolver.resolve(item, thumbnail)
}
