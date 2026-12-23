package com.thejohnd0e.eaglet.smb

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.msfscc.fileinformation.FileBasicInformation
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2Dialect
import com.hierynomus.mssmb2.SMB2MessageCommandCode
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.protocol.commons.EnumWithValue.EnumUtils
import com.hierynomus.protocol.transport.TransportException
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.session.SMB2GuestSigningRequiredException
import com.hierynomus.smbj.share.Directory
import com.hierynomus.smbj.share.DiskEntry
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.File
import com.thejohnd0e.eaglet.connection.Credentials
import com.thejohnd0e.eaglet.connection.EndpointPolicy
import com.thejohnd0e.eaglet.connection.Profile
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.EnumSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.SocketFactory

/**
 * SMB 2/3 through SMBJ (it has no SMB1). Asks for read rights only. Simultaneous operations share one
 * connection; one that has been idle is replaced, because the server may have forgotten it.
 */
class SmbjShare internal constructor(
    private val profile: Profile,
    private val credentials: Credentials,
    private val port: Int,
    /** Replaced only in tests, where the server listens on loopback. */
    private val isAllowed: (String, Int) -> Boolean,
) : ReadOnlyShare {

    constructor(profile: Profile, credentials: Credentials) : this(profile, credentials, 445, EndpointPolicy::isAllowed)

    private val lock = Any()
    private var current: Link? = null
    private var closed = false

    override fun list(dir: SharePath): List<Entry> = operation { link ->
        try {
            (link.openChecked(dir.segments, directory = true) as Directory).use { directory ->
                directory.list().filter { it.fileName != "." && it.fileName != ".." }.map {
                    Entry(
                        name = it.fileName,
                        size = it.endOfFile,
                        isLink = EnumUtils.isSet(it.fileAttributes, FileAttributes.FILE_ATTRIBUTE_REPARSE_POINT),
                        isDirectory = EnumUtils.isSet(it.fileAttributes, FileAttributes.FILE_ATTRIBUTE_DIRECTORY),
                    )
                }
            }
        } finally {
            release(link)
        }
    }

    /** The connection is busy until the stream is closed. */
    override fun open(path: SharePath): InputStream = operation { link ->
        try {
            BufferedInputStream(SmbStream(link, link.openChecked(path.segments, directory = false) as File), BUFFER)
        } catch (e: Throwable) {
            release(link)
            throw e
        }
    }

    override fun close() {
        val link = synchronized(lock) {
            closed = true
            current.also { current = null }
        }
        link?.disconnect()
    }

    /** Reading is safe to repeat, so when an old connection breaks, try once more on a new one. */
    private fun <T> operation(block: (Link) -> T): T {
        val (first, reused) = acquire()
        return try {
            block(first)
        } catch (e: Exception) {
            val failure = classify(e)
            if (failure != SmbFailure.UNREACHABLE) throw SmbException(failure)
            drop(first)
            if (!reused) throw SmbException(failure)
            val (second, _) = acquire()
            try {
                block(second)
            } catch (again: Exception) {
                if (classify(again) == SmbFailure.UNREACHABLE) drop(second)
                throw SmbException(classify(again))
            }
        }
    }

    private fun acquire(): Pair<Link, Boolean> = synchronized(lock) {
        if (closed) throw SmbException(SmbFailure.UNREACHABLE)
        if (profile.share.isEmpty() || !isAllowed(profile.host, port)) throw SmbException(SmbFailure.FORBIDDEN_ADDRESS)
        current?.let { link ->
            if (link.isUsable()) {
                link.users++
                return Pair(link, true)
            }
            current = null
            link.disconnect()
        }
        val link = Link()
        try {
            link.connect()
        } catch (e: Exception) {
            link.disconnect()
            throw SmbException(classify(e))
        }
        link.users = 1
        current = link
        Pair(link, false)
    }

    private fun release(link: Link) = synchronized(lock) {
        link.users--
        link.idleSince = System.nanoTime()
    }

    private fun drop(link: Link) {
        synchronized(lock) { if (current === link) current = null }
        link.disconnect()
    }

    private inner class Link {
        var users = 0
        var idleSince = 0L
        private val sockets: MutableSet<Socket> = ConcurrentHashMap.newKeySet()
        private val verified: MutableSet<String> = ConcurrentHashMap.newKeySet()
        private val client = SMBClient(
            SmbConfig.builder()
                .withDialects(
                    SMB2Dialect.SMB_3_1_1, SMB2Dialect.SMB_3_0_2, SMB2Dialect.SMB_3_0,
                    SMB2Dialect.SMB_2_1, SMB2Dialect.SMB_2_0_2,
                )
                .withMultiProtocolNegotiate(false)
                .withDfsEnabled(false)
                .withSocketFactory(TimeoutSocketFactory(sockets))
                .withTimeout(IO_TIMEOUT_S, TimeUnit.SECONDS)
                .withSoTimeout(IO_TIMEOUT_S, TimeUnit.SECONDS)
                .build(),
        )
        private lateinit var disk: DiskShare

        fun isUsable() = disk.isConnected &&
            (users > 0 || System.nanoTime() - idleSince < TimeUnit.SECONDS.toNanos(MAX_IDLE_S))

        fun connect() {
            val auth = if (credentials.username.isEmpty()) {
                AuthenticationContext.guest()
            } else {
                AuthenticationContext(credentials.username, credentials.password.toCharArray(), credentials.domain.ifEmpty { null })
            }
            val share = client.connect(profile.host, port).authenticate(auth).connectShare(profile.share)
            disk = share as? DiskShare ?: throw SmbException(SmbFailure.MISSING)
        }

        /** Sockets first: a polite close over a dead connection would wait for a timeout. */
        fun disconnect() {
            sockets.forEach(::closeQuietly)
            closeQuietly(client)
        }

        /**
         * SMBJ follows symbolic links by itself. So every directory of the path, from the top down, and the
         * target are opened as they are, without following, and checked before reading.
         */
        fun openChecked(segments: List<String>, directory: Boolean): DiskEntry {
            for (depth in 1 until segments.size) {
                val parent = segments.take(depth).joinToString("\\")
                if (parent !in verified) openAsIs(parent, directory = true).close().also { remember(parent) }
            }
            val path = segments.joinToString("\\")
            return openAsIs(path, directory).also { if (directory) remember(path) }
        }

        private fun remember(path: String) {
            if (verified.size >= MAX_VERIFIED) verified.clear()
            verified += path
        }

        private fun openAsIs(path: String, directory: Boolean): DiskEntry {
            val entry = disk.open(
                path,
                EnumSet.of(AccessMask.GENERIC_READ),
                null,
                SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN,
                EnumSet.of(
                    SMB2CreateOptions.FILE_OPEN_REPARSE_POINT,
                    if (directory) SMB2CreateOptions.FILE_DIRECTORY_FILE else SMB2CreateOptions.FILE_NON_DIRECTORY_FILE,
                ),
            )
            try {
                val attributes = entry.getFileInformation(FileBasicInformation::class.java).fileAttributes
                if (EnumUtils.isSet(attributes, FileAttributes.FILE_ATTRIBUTE_REPARSE_POINT)) throw SmbException(SmbFailure.LINK)
                return entry
            } catch (e: Throwable) {
                closeQuietly(entry)
                throw e
            }
        }
    }

    private inner class SmbStream(private val link: Link, private val file: File) : InputStream() {
        private val open = AtomicBoolean(true)
        private var position = 0L

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            val count = try {
                file.read(buffer, position, offset, length)
            } catch (e: Exception) {
                val failure = classify(e)
                if (failure == SmbFailure.UNREACHABLE) drop(link)
                throw SmbException(failure)
            }
            if (count > 0) position += count
            return count
        }

        override fun close() {
            if (!open.compareAndSet(true, false)) return
            closeQuietly(file)
            release(link)
        }
    }

    /** The default SMBJ factory connects without a timeout: a computer that is off would hold it for minutes. */
    private class TimeoutSocketFactory(private val opened: MutableSet<Socket>) : SocketFactory() {
        override fun createSocket(): Socket = Socket()
        override fun createSocket(host: String, port: Int) = connect(InetSocketAddress(host, port), null)
        override fun createSocket(host: InetAddress, port: Int) = connect(InetSocketAddress(host, port), null)
        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int) =
            connect(InetSocketAddress(host, port), InetSocketAddress(localHost, localPort))
        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int) =
            connect(InetSocketAddress(address, port), InetSocketAddress(localAddress, localPort))

        private fun connect(address: InetSocketAddress, local: InetSocketAddress?): Socket {
            val socket = Socket()
            try {
                local?.let(socket::bind)
                socket.connect(address, CONNECT_TIMEOUT_MS)
                opened += socket
                return socket
            } catch (e: Exception) {
                closeQuietly(socket)
                throw e
            }
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 5_000
        const val IO_TIMEOUT_S = 15L
        const val MAX_IDLE_S = 20L
        const val MAX_VERIFIED = 256
        const val BUFFER = 64 * 1024

        fun closeQuietly(resource: AutoCloseable) {
            try {
                resource.close()
            } catch (_: Exception) {
            }
        }
    }
}

private val authStatuses = setOf(
    0xC000006DL, 0xC000006AL, 0xC0000064L, 0xC000006EL, 0xC000006FL, 0xC0000070L, 0xC0000071L,
    0xC0000072L, 0xC0000193L, 0xC0000224L, 0xC0000234L, 0xC000015BL,
)

// NO_SUCH_FILE, OBJECT_NAME_INVALID, OBJECT_NAME_NOT_FOUND, OBJECT_PATH_NOT_FOUND, DELETE_PENDING,
// FILE_IS_A_DIRECTORY, BAD_NETWORK_NAME, NOT_A_DIRECTORY, NOT_FOUND
private val missingStatuses = setOf(
    0xC000000FL, 0xC0000033L, 0xC0000034L, 0xC000003AL, 0xC0000056L, 0xC00000BAL, 0xC00000CCL, 0xC0000103L, 0xC0000225L,
)
private val deniedStatuses = setOf(0xC0000022L, 0xC00000CAL)
private val unreachableStatuses = setOf(
    0xC00000B5L, 0xC00000BEL, 0xC00000C9L, 0xC0000203L, 0xC000020CL, 0xC000020DL, 0xC000023CL, 0xC000023DL, 0xC000035CL,
)

/** A wrong password and a computer that is off must not look the same. */
private fun classify(error: Throwable): SmbFailure {
    val chain = generateSequence(error) { it.cause }.take(16).toList()
    for (e in chain) {
        when (e) {
            is SmbException -> return e.failure
            is SMB2GuestSigningRequiredException -> return SmbFailure.AUTH
            is SMBApiException -> return when {
                e.statusCode in unreachableStatuses -> SmbFailure.UNREACHABLE
                e.failedCommand == SMB2MessageCommandCode.SMB2_SESSION_SETUP || e.statusCode in authStatuses -> SmbFailure.AUTH
                e.statusCode in missingStatuses -> SmbFailure.MISSING
                e.statusCode in deniedStatuses -> SmbFailure.DENIED
                else -> SmbFailure.IO
            }
            is SocketException, is SocketTimeoutException, is TimeoutException, is EOFException -> return SmbFailure.UNREACHABLE
        }
    }
    return if (chain.any { it is TransportException }) SmbFailure.UNREACHABLE else SmbFailure.IO
}
