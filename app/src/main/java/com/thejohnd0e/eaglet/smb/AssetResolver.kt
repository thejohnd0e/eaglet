package com.thejohnd0e.eaglet.smb

import com.thejohnd0e.eaglet.connection.Profile
import com.thejohnd0e.eaglet.connection.isSafeSegment
import com.thejohnd0e.eaglet.eagle.Item
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** `null` when there is no file or it cannot be chosen for certain. */
data class Assets(
    val original: SharePath?,
    val preview: SharePath?,
    /** Sizes from the same directory listing. */
    val originalSize: Long? = null,
    val previewSize: Long? = null,
)

/**
 * Finds an item's files inside `images/<id>.info` without opening them.
 * The constructor throws [PathRefusedException] when the library is outside the configured share.
 */
class AssetResolver(private val profile: Profile, libraryPath: String, private val share: ReadOnlyShare) {
    private val images = mapRoot(profile, libraryPath).child("images")

    /** Checks read access without opening anything. For an empty library the `images` directory is enough. */
    suspend fun checkAccess(item: Item?) {
        val dir = if (item != null && eagleId.matches(item.id)) images.child("${item.id}.info") else images
        withContext(Dispatchers.IO) { share.list(dir) }
    }

    /** IDs of all items that have a folder on the disk, the trash included. */
    suspend fun storedIds(): List<String> = withContext(Dispatchers.IO) { share.list(images) }
        .filter { it.isDirectory && !it.isLink && it.name.endsWith(DIR_SUFFIX) }
        .map { it.name.removeSuffix(DIR_SUFFIX) }
        .filter(eagleId::matches)

    /** [thumbnailPath] is the v1 reply; `null` when that call is not available. Network failures are [SmbException]. */
    suspend fun resolve(item: Item, thumbnailPath: String?): Assets {
        if (!eagleId.matches(item.id)) return NOTHING
        val dir = images.child("${item.id}.info")
        val sizes = withContext(Dispatchers.IO) {
            try {
                share.list(dir)
            } catch (e: SmbException) {
                if (e.failure == SmbFailure.MISSING) emptyList() else throw e
            }
        }.filter { !it.isLink && !it.isDirectory && isSafeSegment(it.name) }.associate { it.name to it.size }
        val files = sizes.keys.toList()

        val preview = if (thumbnailPath != null) namedPreview(dir, thumbnailPath, files) else guessedPreview(item, files)
        val original = original(item, files, preview)
        return Assets(original?.let(dir::child), preview?.let(dir::child), sizes[original], sizes[preview])
    }

    /** The path may come encoded or literal: it is accepted only when both readings give one file. */
    private fun namedPreview(dir: SharePath, path: String, files: List<String>): String? {
        val raw = splitWindowsPath(path)
        val decoded = raw.map { decodeOnce(it) }
        return listOfNotNull(raw, decoded.filterNotNull().takeIf { it.size == raw.size })
            .mapNotNull { mapSegments(profile, it) }
            .filter { samePath(it.segments.dropLast(1), dir.segments) }
            .mapNotNull { find(files, it.segments.last()) }
            .distinct().singleOrNull()
    }

    private fun guessedPreview(item: Item, files: List<String>): String? =
        find(files, "${item.name}$THUMBNAIL_SUFFIX") ?: files.filter(::isThumbnail).singleOrNull()

    private fun original(item: Item, files: List<String>, preview: String?): String? {
        val candidates = files.filterNot { it.equals("metadata.json", ignoreCase = true) }
        find(candidates, if (item.ext.isEmpty()) item.name else "${item.name}.${item.ext}")?.let { return it }
        val sameType = candidates.filter { !isThumbnail(it) && extension(it).equals(item.ext, ignoreCase = true) }
        return sameType.singleOrNull() ?: sameType.filter { it != preview }.singleOrNull()
    }

    private fun find(files: List<String>, name: String): String? =
        files.firstOrNull { it == name } ?: files.filter { it.equals(name, ignoreCase = true) }.singleOrNull()

    private fun isThumbnail(name: String) = name.endsWith(THUMBNAIL_SUFFIX, ignoreCase = true)

    private fun extension(name: String) = name.substringAfterLast('.', "")

    private companion object {
        val NOTHING = Assets(null, null)
        val eagleId = Regex("[A-Za-z0-9_-]+")
        const val DIR_SUFFIX = ".info"
        const val THUMBNAIL_SUFFIX = "_thumbnail.png"
    }
}
