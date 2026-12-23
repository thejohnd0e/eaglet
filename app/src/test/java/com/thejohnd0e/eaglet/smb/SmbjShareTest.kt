package com.thejohnd0e.eaglet.smb

import com.thejohnd0e.eaglet.connection.Credentials
import com.thejohnd0e.eaglet.connection.Profile
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

/** Only transport failures. Reading from a real SMB server is not covered here. */
class SmbjShareTest {
    private val loopback = InetAddress.getLoopbackAddress()
    private val profile = Profile("p1", loopback.hostAddress!!, 41595, """F:\""", "demo-share", "")
    private val credentials = Credentials("demo-token", "demo-user", "", "demo-pass")
    private val dir = SharePath("demo-share", listOf("demo-dir"))

    private fun failure(share: ReadOnlyShare): SmbException =
        assertThrows(SmbException::class.java) { share.use { it.list(dir) } }
            .also { assertFalse(it.stackTraceToString().contains("demo-")) }

    private fun acceptAll(server: ServerSocket, onClient: (Socket) -> Unit) {
        thread(isDaemon = true) {
            try {
                while (true) onClient(server.accept())
            } catch (_: IOException) {
                // The server is closed at the end of the test.
            }
        }
    }

    @Test
    fun publicOrLoopbackAddressIsRefused() {
        ServerSocket(0, 1, loopback).use { server ->
            val accepted = AtomicInteger()
            acceptAll(server) { accepted.incrementAndGet() }
            assertEquals(SmbFailure.FORBIDDEN_ADDRESS, failure(SmbjShare(profile, credentials)).failure)
            assertEquals(0, accepted.get())
        }
    }

    @Test
    fun closedPortIsUnreachable() {
        val port = ServerSocket(0, 1, loopback).use { it.localPort }
        assertEquals(SmbFailure.UNREACHABLE, failure(SmbjShare(profile, credentials, port) { _, _ -> true }).failure)
    }

    @Test
    fun serverThatHangsUpIsUnreachable() {
        ServerSocket(0, 5, loopback).use { server ->
            acceptAll(server) { it.close() }
            assertEquals(SmbFailure.UNREACHABLE, failure(SmbjShare(profile, credentials, server.localPort) { _, _ -> true }).failure)
        }
    }

    @Test
    fun closedShareStaysClosed() {
        val share = SmbjShare(profile, credentials, 1) { _, _ -> true }
        share.close()
        assertEquals(SmbFailure.UNREACHABLE, failure(share).failure)
    }
}
