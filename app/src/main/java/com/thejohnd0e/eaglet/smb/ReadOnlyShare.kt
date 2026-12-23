package com.thejohnd0e.eaglet.smb

import com.thejohnd0e.eaglet.connection.isSafeSegment
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A checked path inside one SMB share. Every segment is a plain name without separators. */
data class SharePath(val share: String, val segments: List<String>) {
    init {
        require(isSafeSegment(share) && segments.all(::isSafeSegment)) { "Invalid SMB path" }
    }

    val relative: String get() = segments.joinToString("/")

    fun child(name: String) = SharePath(share, segments + name)
}

data class Entry(val name: String, val size: Long, val isLink: Boolean, val isDirectory: Boolean = false)

enum class SmbFailure { FORBIDDEN_ADDRESS, UNREACHABLE, AUTH, DENIED, MISSING, LINK, IO }

/** Without the cause: SMBJ messages contain network paths. */
class SmbException(val failure: SmbFailure) : IOException("SMB: $failure")

/**
 * Read-only access to a share. The methods block and must be called on the IO dispatcher. Links and
 * junctions in any segment of a path are refused with [SmbFailure.LINK].
 */
interface ReadOnlyShare : Closeable {
    fun list(dir: SharePath): List<Entry>

    fun open(path: SharePath): InputStream
}

/** Reads a file and closes it in any case; cancelling interrupts a read in progress. */
suspend fun <T> ReadOnlyShare.read(
    path: SharePath,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    block: (InputStream) -> T,
): T = withContext(dispatcher) {
    open(path).use { stream ->
        try {
            coroutineScope {
                val closer = launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        try {
                            stream.close()
                        } catch (_: IOException) {
                        }
                    }
                }
                try {
                    block(stream)
                } finally {
                    closer.cancel()
                }
            }
        } catch (e: IOException) {
            // Reading may have failed because cancelling closed the file.
            ensureActive()
            throw e
        }
    }
}
