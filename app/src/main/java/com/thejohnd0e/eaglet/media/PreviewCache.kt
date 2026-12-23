package com.thejohnd0e.eaglet.media

import com.thejohnd0e.eaglet.eagle.Item
import com.thejohnd0e.eaglet.library.SessionKey
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * A disk cache of small previews: those not shown for long go first. File names are hashes and say
 * nothing about the library. The methods block.
 */
class PreviewCache(private val dir: File, private val limit: Long = 256L * 1024 * 1024) {
    /** Iterates from the least to the most recently used. */
    private val sizes = LinkedHashMap<String, Long>(64, 0.75f, true)
    private var total = 0L
    private var isLoaded = false

    val bytes: Long @Synchronized get() = load().let { total }

    @Synchronized
    fun read(key: String): ByteArray? {
        load()
        if (sizes[key] == null) return null
        val file = File(dir, key)
        return try {
            file.readBytes().also { file.setLastModified(System.currentTimeMillis()) }
        } catch (_: IOException) {
            // The system may clear the cache on its own.
            remove(key)
            null
        }
    }

    /**
     * [isWanted] is checked under the same lock as [clear]: a late download cannot bring back the files
     * of a forgotten connection. A full disk is not an error, the preview is just not kept.
     */
    @Synchronized
    fun write(key: String, content: ByteArray, isWanted: () -> Boolean = { true }) {
        load()
        if (content.size > limit || !isWanted()) return
        remove(key)
        while (total + content.size > limit) remove(sizes.keys.first())
        val part = File(dir, key + PART)
        try {
            dir.mkdirs()
            part.writeBytes(content)
            Files.move(part.toPath(), File(dir, key).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            sizes[key] = content.size.toLong()
            total += content.size
        } catch (_: IOException) {
            part.delete()
        }
    }

    @Synchronized
    fun remove(key: String) {
        load()
        total -= sizes.remove(key) ?: return
        File(dir, key).delete()
    }

    @Synchronized
    fun clear() {
        dir.listFiles()?.forEach { it.delete() }
        sizes.clear()
        total = 0
        isLoaded = true
    }

    private fun load() {
        if (isLoaded) return
        isLoaded = true
        val (parts, ready) = dir.listFiles().orEmpty().partition { it.name.endsWith(PART) }
        parts.forEach { it.delete() }
        ready.map { Triple(it.name, it.length(), it.lastModified()) }.sortedBy { it.third }.forEach { (name, size, _) ->
            sizes[name] = size
            total += size
        }
        while (total > limit) remove(sizes.keys.first())
    }

    companion object {
        private const val PART = ".part"

        fun key(session: SessionKey, item: Item, edgePx: Int): String {
            val parts = listOf(session.storageId(), item.id, item.ext, item.size, item.mtime, item.lastModified, edgePx)
            return MessageDigest.getInstance("SHA-256").digest(parts.joinToString("\n").toByteArray())
                .joinToString("") { "%02x".format(it) }
        }
    }
}
