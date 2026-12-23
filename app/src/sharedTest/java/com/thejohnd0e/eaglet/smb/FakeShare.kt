package com.thejohnd0e.eaglet.smb

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger

/** A share in memory: the key is a directory relative to the share. */
class FakeShare(private val dirs: Map<String, List<Entry>> = emptyMap()) : ReadOnlyShare {
    private val openCount = AtomicInteger()
    private val listCount = AtomicInteger()
    val opens get() = openCount.get()
    val lists get() = listCount.get()
    /** Contents by path relative to the share; for other files [stream]. */
    val contents = mutableMapOf<String, ByteArray>()
    var stream: () -> InputStream = { ByteArrayInputStream(ByteArray(0)) }

    override fun list(dir: SharePath): List<Entry> {
        listCount.incrementAndGet()
        return dirs[dir.relative] ?: throw SmbException(SmbFailure.MISSING)
    }

    override fun open(path: SharePath): InputStream {
        openCount.incrementAndGet()
        return contents[path.relative]?.let(::ByteArrayInputStream) ?: stream()
    }

    override fun close() = Unit
}
