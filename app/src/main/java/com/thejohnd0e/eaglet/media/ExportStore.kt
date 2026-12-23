package com.thejohnd0e.eaglet.media

import android.webkit.MimeTypeMap
import com.thejohnd0e.eaglet.eagle.EagleException
import com.thejohnd0e.eaglet.eagle.Item
import com.thejohnd0e.eaglet.library.LibrarySession
import com.thejohnd0e.eaglet.library.LiveLibrary
import com.thejohnd0e.eaglet.library.Problem
import com.thejohnd0e.eaglet.library.SessionRef
import com.thejohnd0e.eaglet.library.problemOf
import com.thejohnd0e.eaglet.smb.SmbException
import com.thejohnd0e.eaglet.smb.SmbFailure
import com.thejohnd0e.eaglet.smb.read
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

sealed interface ExportState {
    /** [total] is `null` when the size is unknown. */
    data class Copying(val copied: Long, val total: Long?) : ExportState

    data class Ready(val file: File, val mime: String) : ExportState

    data object NoSpace : ExportState

    /** [problem] is `null` when the copy could not be written on the device. */
    data class Failed(val problem: Problem?) : ExportState

    /** The library changed or the file is hidden: the copy is not needed. */
    data object Outdated : ExportState
}

/**
 * Temporary copies for other apps. The name is random: the original name and path stay inside Eaglet.
 * An unfinished copy is deleted at once, a finished one after a day or when the connection is forgotten.
 */
class ExportStore(
    private val session: LibrarySession,
    private val dir: File,
    private val freeSpace: () -> Long = {
        // For a directory that does not exist, usableSpace is zero.
        dir.mkdirs()
        dir.usableSpace
    },
) {
    private val lock = Any()
    private var isSwept = false

    fun prepare(ref: SessionRef, item: Item): Flow<ExportState> = channelFlow {
        val live = session.current(ref)?.takeIf { it.visibility.isVisible(item) }
        if (live == null) {
            send(ExportState.Outdated)
            return@channelFlow
        }
        send(ExportState.Copying(0, item.size))
        val state = try {
            copy(live, item) { copied, total -> trySend(ExportState.Copying(copied, total)) }
        } catch (e: EagleException) {
            ExportState.Failed(problemOf(e))
        } catch (e: SmbException) {
            ExportState.Failed(problemOf(e))
        } catch (_: IOException) {
            if (freeSpace() < SPARE_BYTES) ExportState.NoSpace else ExportState.Failed(null)
        }
        send(if (session.current(ref) == null) ExportState.Outdated else state)
    }.conflate().flowOn(Dispatchers.IO)

    /** To be called at start. What a former process left unfinished is deleted whatever its age. */
    suspend fun purgeExpired(nowMillis: Long) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val files = dir.listFiles().orEmpty()
            files.filter { it.name.endsWith(PART) && !isSwept || nowMillis - it.lastModified() > LIFETIME_MS }.forEach { it.delete() }
            isSwept = true
        }
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        synchronized(lock) { dir.listFiles()?.forEach { it.delete() } }
        Unit
    }

    private suspend fun copy(live: LiveLibrary, item: Item, onProgress: (Long, Long?) -> Unit): ExportState {
        val assets = live.assets(item)
        val path = assets.original ?: throw SmbException(SmbFailure.MISSING)
        val total = assets.originalSize
        if (freeSpace() < (total ?: 0) + SPARE_BYTES) return ExportState.NoSpace
        dir.mkdirs()
        val name = UUID.randomUUID().toString() + safeExtension(item.ext)
        val part = File(dir, name + PART)
        try {
            val copied = live.share.read(path) { stream ->
                write(stream, part) {
                    onProgress(it, total)
                    session.current(live.ref) != null
                }
            } ?: return ExportState.Outdated
            if (total != null && copied < total) throw SmbException(SmbFailure.IO)
            val ready = File(dir, name)
            // Under one lock with forgetting: a finished copy cannot appear after it.
            synchronized(lock) {
                if (session.current(live.ref) == null) return ExportState.Outdated
                if (!part.renameTo(ready)) throw IOException("The copy was not saved")
            }
            return ExportState.Ready(ready, mimeOf(item.ext))
        } finally {
            part.delete()
        }
    }

    /** `null` when [goOn] asked to stop. */
    private fun write(stream: InputStream, file: File, goOn: (Long) -> Boolean): Long? = file.outputStream().use { output ->
        val buffer = ByteArray(256 * 1024)
        var copied = 0L
        var count = stream.read(buffer)
        while (count >= 0) {
            output.write(buffer, 0, count)
            copied += count
            if (!goOn(copied)) return null
            count = stream.read(buffer)
        }
        copied
    }

    private companion object {
        const val PART = ".part"
        const val LIFETIME_MS = 24L * 60 * 60 * 1000
        const val SPARE_BYTES = 64L * 1024 * 1024
    }
}

private val extensionPattern = Regex("[A-Za-z0-9]{1,16}")

/** To another app the extension often matters more than the type, but only a harmless one gets into the file name. */
internal fun safeExtension(ext: String): String = if (extensionPattern.matches(ext)) ".${ext.lowercase()}" else ""

internal fun mimeOf(ext: String): String =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase()) ?: "application/octet-stream"
