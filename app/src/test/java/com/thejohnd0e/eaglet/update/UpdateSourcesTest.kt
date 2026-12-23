package com.thejohnd0e.eaglet.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateSourcesTest {
    @Test
    fun versionsCompareByNumbersAndPreReleasesComeFirst() {
        assertTrue(UpdateSources.compare("0.10", "0.9.1") > 0)
        assertTrue(UpdateSources.compare("0.9.1", "0.9") > 0)
        assertEquals(0, UpdateSources.compare("0.6", "0.6.0"))
        assertTrue(UpdateSources.compare("0.6.0", "0.6.0-beta1") > 0)
        assertTrue(UpdateSources.compare("0.6.0-beta2", "0.6.0-beta1") > 0)
        assertTrue(UpdateSources.compare("0.6.0-beta1", "0.6.0-alpha3") > 0)
        assertTrue(UpdateSources.compare("0.6.0-beta1", "0.5.2") > 0)
    }

    @Test
    fun theLatestTagComesFromTheRedirect() {
        assertEquals("v0.6.1", UpdateSources.githubTag("https://github.com/thejohnd0e/eaglet/releases/tag/v0.6.1"))
        assertNull(UpdateSources.githubTag("https://github.com/thejohnd0e/eaglet/releases"))
        assertNull(UpdateSources.githubTag(null))
    }

    @Test
    fun theFeedGivesTheHighestVersionPreReleasesToo() {
        val feed = """
            <link href="https://github.com/thejohnd0e/eaglet/releases/tag/v0.6.0"/>
            <link href="https://github.com/thejohnd0e/eaglet/releases/tag/v0.7.0-beta1"/>
            <link href="https://github.com/thejohnd0e/eaglet/releases/tag/v0.6.1"/>
            <link href="https://github.com/thejohnd0e/eaglet/releases/tag/notes"/>
        """
        assertEquals("v0.7.0-beta1", UpdateSources.newestTag(feed))
        assertNull(UpdateSources.newestTag("<feed/>"))
    }

    @Test
    fun tagsNameVersions() {
        assertEquals("0.6.0", UpdateSources.versionOf("v0.6.0"))
        assertEquals("0.6.0-beta1", UpdateSources.versionOf("0.6.0-beta1"))
        assertNull(UpdateSources.versionOf("latest"))
    }

    @Test
    fun theApkAndItsHashComeFromTheSums() {
        val sha = "A".repeat(64)
        val sums = "${"b".repeat(64)}  Eaglet-0.6.1.aab\n$sha *Eaglet-0.6.1.apk\n"
        val release = UpdateSources.release("v0.6.1", "0.6.1", sums)!!
        assertEquals("https://github.com/thejohnd0e/eaglet/releases/download/v0.6.1/Eaglet-0.6.1.apk", release.apkUrl)
        assertEquals("a".repeat(64), release.sha256)
        assertNull(UpdateSources.release("v0.6.1", "0.6.1", "nothing here"))
    }
}
