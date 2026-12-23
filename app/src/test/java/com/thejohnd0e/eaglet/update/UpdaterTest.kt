@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.thejohnd0e.eaglet.update

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterTest {
    private val apkBytes = byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4, 1, 2, 3)
    private val sha = MessageDigest.getInstance("SHA-256").digest(apkBytes).joinToString("") { "%02x".format(it) }
    private val dir: File = Files.createTempDirectory("updates").toFile()

    private class Prefs : UpdatePrefs {
        override var auto = true
        override var beta = false
        override var snoozedVersion: String? = null
        override var snoozedAt = 0L
        override var pendingVersion: String? = null
        override var pendingAt = 0L
    }

    private inner class Network : UpdateNetwork {
        var latest: String? = "https://github.com/thejohnd0e/eaglet/releases/tag/v0.7.0"
        var sums = "$sha  Eaglet-0.7.0.apk\n"
        var down = false
        val downloads = mutableListOf<String>()
        val asked = mutableListOf<String>()

        override fun text(url: String): String {
            asked += url
            if (down) throw IOException("offline")
            return if (url.endsWith(UpdateSources.SUMS)) sums else "<link href=\"/releases/tag/v0.8.0-beta1\"/>"
        }

        override fun location(url: String): String? {
            asked += url
            if (down) throw IOException("offline")
            return latest
        }

        /** What the download reports, and what the updater shows after each report. */
        var progress = listOf<Pair<Long, Long>>()
        var onReport: () -> Unit = {}

        override fun download(url: String, to: File, maxBytes: Long, onProgress: (Long, Long) -> Unit): String {
            downloads += url
            onReport()
            progress.forEach { (read, size) -> onProgress(read, size); onReport() }
            to.writeBytes(apkBytes)
            return sha
        }
    }

    private val network = Network()
    private val prefs = Prefs()
    private var refused = false
    private var clock = 1_000_000L

    private fun TestScope.updater(version: String = "0.6.0"): Updater {
        val dispatcher = StandardTestDispatcher(testScheduler)
        // Not backgroundScope: advanceUntilIdle does not wait for its work.
        val scope = CoroutineScope(dispatcher + Job())
        return Updater(network, { if (refused) throw IOException("signed with another key") }, dir, version, prefs, scope, dispatcher) { clock }
    }

    @Test
    fun aNewerVersionIsDownloadedCheckedAndOffered() = runTest {
        val updater = updater()
        updater.check()
        advanceUntilIdle()
        val offer = updater.offer.value!!
        assertEquals("0.7.0", offer.version)
        assertEquals(File(dir, "Eaglet-0.7.0.apk"), offer.apk)
        assertTrue(offer.apk.isFile)
        assertEquals(listOf("https://github.com/thejohnd0e/eaglet/releases/download/v0.7.0/Eaglet-0.7.0.apk"), network.downloads)
        assertEquals(UpdateCheck.Ready(offer), updater.state.value)

        // A second check uses the checked copy.
        updater.check()
        advanceUntilIdle()
        assertEquals(1, network.downloads.size)
    }

    @Test
    fun theSameOrAnOlderVersionIsTheLatest() = runTest {
        val updater = updater("0.7.0")
        updater.check()
        advanceUntilIdle()
        assertEquals(UpdateCheck.Latest, updater.state.value)
        assertNull(updater.offer.value)
        assertTrue(network.downloads.isEmpty())
    }

    @Test
    fun aWrongHashOrSignerIsNeverOffered() = runTest {
        network.sums = "${"0".repeat(64)}  Eaglet-0.7.0.apk\n"
        val updater = updater()
        updater.check()
        advanceUntilIdle()
        assertEquals(UpdateCheck.Failed, updater.state.value)
        assertFalse(File(dir, "Eaglet-0.7.0.apk").exists())

        network.sums = "$sha  Eaglet-0.7.0.apk\n"
        refused = true
        updater.check()
        advanceUntilIdle()
        assertEquals(UpdateCheck.Failed, updater.state.value)
        assertNull(updater.offer.value)
        assertTrue("no half download is left", dir.listFiles()!!.isEmpty())
    }

    @Test
    fun laterPutsTheOfferOffForADayAndACheckByHandBringsItBack() = runTest {
        val updater = updater()
        updater.check()
        advanceUntilIdle()
        updater.later(updater.offer.value!!)
        assertNull(updater.offer.value)

        clock += Updater.PERIOD_MS
        updater.onAppShown()
        advanceTimeBy(Updater.START_DELAY_MS + Updater.PERIOD_MS + Updater.TICK_MS)
        runCurrent()
        assertNull("an automatic check keeps it put off", updater.offer.value)
        updater.onAppHidden()

        updater.check()
        advanceUntilIdle()
        assertEquals("0.7.0", updater.offer.value?.version)
    }

    @Test
    fun automaticChecksRunWhileShownAndOnlyWhenOn() = runTest {
        val updater = updater("0.7.0")
        updater.onAppShown()
        advanceTimeBy(Updater.START_DELAY_MS - 1)
        runCurrent()
        assertTrue("not at once", network.asked.isEmpty())
        advanceTimeBy(2)
        runCurrent()
        assertEquals(1, network.asked.size)

        clock += Updater.PERIOD_MS
        advanceTimeBy(Updater.TICK_MS)
        runCurrent()
        assertEquals("due again after the period", 2, network.asked.size)

        updater.onAppHidden()
        clock += Updater.PERIOD_MS
        advanceTimeBy(Updater.TICK_MS * 2)
        runCurrent()
        assertEquals("nothing while hidden", 2, network.asked.size)

        prefs.auto = false
        updater.setAuto(false)
        updater.onAppShown()
        advanceTimeBy(Updater.START_DELAY_MS + Updater.TICK_MS)
        runCurrent()
        assertEquals("nothing while off", 2, network.asked.size)
        updater.onAppHidden()
    }

    @Test
    fun aFailedCheckIsRetriedSooner() = runTest {
        assertEquals(Updater.PERIOD_MS, Updater.waitAfter(0))
        assertEquals(Updater.RETRY_MS, Updater.waitAfter(1))
        assertEquals(Updater.RETRY_MS * 3, Updater.waitAfter(2))
        assertEquals(Updater.PERIOD_MS, Updater.waitAfter(10))

        network.down = true
        val updater = updater()
        updater.check()
        advanceUntilIdle()
        assertEquals(UpdateCheck.Failed, updater.state.value)
    }

    @Test
    fun preReleasesComeFromTheFeed() = runTest {
        network.sums = "$sha  Eaglet-0.8.0-beta1.apk\n"
        val updater = updater()
        updater.setBeta(true)
        advanceUntilIdle()
        assertEquals("0.8.0-beta1", updater.offer.value?.version)
        assertTrue(network.asked.first().endsWith("releases.atom"))
    }

    @Test
    fun theDownloadShowsItsProgress() = runTest {
        val updater = updater()
        val seen = mutableListOf<UpdateCheck>()
        network.progress = listOf(50L to 200L, 200L to 200L, 300L to -1L)
        network.onReport = { seen += updater.state.value }
        updater.check()
        advanceUntilIdle()
        assertEquals(listOf(null, 25, 100, null).map { UpdateCheck.Downloading("0.7.0", it) }, seen)
        assertTrue(updater.state.value is UpdateCheck.Ready)
    }

    /** The offer, put off and waiting for the permission, as the Install button leaves it. */
    private fun TestScope.waitingForPermission(): UpdateOffer {
        val updater = updater()
        updater.check()
        advanceUntilIdle()
        return updater.offer.value!!.also {
            updater.later(it)
            updater.awaitPermission(it)
        }
    }

    @Test
    fun theInstallGoesOnOnceAfterThePermissionEvenInANewProcess() = runTest {
        val offer = waitingForPermission()
        val restarted = updater()
        assertEquals(offer, restarted.resumeInstall(allowed = true))
        assertNull("only once", restarted.resumeInstall(allowed = true))
        assertNull(restarted.offer.value)
    }

    @Test
    fun withoutThePermissionTheOfferComesBack() = runTest {
        val offer = waitingForPermission()
        val restarted = updater()
        assertNull(restarted.resumeInstall(allowed = false))
        assertEquals(offer, restarted.offer.value)
        assertNull(prefs.snoozedVersion)
        assertNull("nothing waits any more", restarted.resumeInstall(allowed = true))
    }

    @Test
    fun anOldMissingOrBadApkIsNotInstalledAfterThePermission() = runTest {
        waitingForPermission()
        clock += Updater.PENDING_MS
        assertNull("too long ago", updater().resumeInstall(allowed = true))

        waitingForPermission()
        refused = true
        assertNull("signed with another key", updater().resumeInstall(allowed = true))
        refused = false

        waitingForPermission().apk.delete()
        assertNull("the cache was cleared", updater().resumeInstall(allowed = true))
    }

    @Test
    fun oldDownloadsAreCleanedUp() = runTest {
        File(dir, "Eaglet-0.5.0.apk").writeText("old")
        File(dir, "Eaglet-0.7.0.apk.part").writeText("half")
        val updater = updater("0.7.0")
        updater.check()
        advanceUntilIdle()
        assertTrue(dir.listFiles()!!.isEmpty())
    }
}
