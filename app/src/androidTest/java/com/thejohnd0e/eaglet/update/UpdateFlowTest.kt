package com.thejohnd0e.eaglet.update

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsToggleable
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import com.thejohnd0e.eaglet.connection.SavedConnection
import com.thejohnd0e.eaglet.gallery.Galleries
import com.thejohnd0e.eaglet.library.FakeEagle
import com.thejohnd0e.eaglet.library.LibrarySession
import com.thejohnd0e.eaglet.library.MemoryStore
import com.thejohnd0e.eaglet.library.StubShare
import com.thejohnd0e.eaglet.library.demoCredentials
import com.thejohnd0e.eaglet.library.demoProfile
import com.thejohnd0e.eaglet.ui.EagletApp
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Fake GitHub, the real dialogs. Nothing is installed. */
class UpdateFlowTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(context.cacheDir, "update-${UUID.randomUUID()}")
    private val scope = CoroutineScope(Job() + Dispatchers.Main)
    private val prefs = SharedUpdatePrefs(context.getSharedPreferences("updates-${dir.name}", 0))
    private val sha = "a".repeat(64)

    private val network = object : UpdateNetwork {
        override fun text(url: String) = "$sha  Eaglet-9.9.9.apk\n"
        override fun location(url: String) = "https://github.com/thejohnd0e/eaglet/releases/tag/v9.9.9"
        override fun download(url: String, to: File, maxBytes: Long, onProgress: (Long, Long) -> Unit): String {
            to.writeText("PK")
            return sha
        }
    }
    private val updater by lazy { Updater(network, { }, dir, "0.2.0", prefs, scope, Dispatchers.IO) }

    @After
    fun cleanUp() {
        scope.cancel()
        dir.deleteRecursively()
        context.deleteSharedPreferences("updates-${dir.name}")
    }

    private fun launch(saved: SavedConnection?) {
        val session = LibrarySession(MemoryStore(saved), { _, _ -> FakeEagle() }, { _, _ -> StubShare() })
        val galleries = Galleries(session)
        compose.setContent { EagletApp(session, galleries.exports, updater = updater) { galleries.create() } }
    }

    private fun waitText(text: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    @Test
    fun aboutFindsANewVersionAndLaterPutsItOff() {
        launch(SavedConnection(demoProfile, demoCredentials))
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("More").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText("About Eaglet").performClick()
        compose.onNodeWithText("Version 0.2.0").assertIsDisplayed()
        compose.onNodeWithText("eaglet-app.pages.dev").performScrollTo().assertIsDisplayed()
        compose.onNode(isToggleable() and hasText("Check automatically")).performScrollTo().assertIsToggleable().assertIsOn().performClick()
        assertEquals(false, prefs.auto)
        compose.onNodeWithText("Check for Updates").performScrollTo().performClick()
        waitText("Install 9.9.9")
        compose.onNodeWithText("Close").performClick()
        waitText("Eaglet 9.9.9 is downloaded and ready to install.")
        compose.onNodeWithText("Later").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Update available").fetchSemanticsNodes().isEmpty() }
        assertEquals("9.9.9", prefs.snoozedVersion)
    }

    /** A newer version may be what fixes the connection, so it is offered without one. */
    @Test
    fun updatesWorkWithoutAConnection() {
        launch(null)
        waitText("About Eaglet")
        compose.onNodeWithText("About Eaglet").performScrollTo().assertIsDisplayed()
        compose.runOnUiThread { updater.check() }
        waitText("Update available")
        compose.onNodeWithText("Install").assertIsDisplayed()
    }

    @Test
    fun onlyANewerEagletPasses() {
        val check = PackageApkCheck(context)
        val same = assertThrows(IOException::class.java) { check.verify(File(context.packageCodePath)) }
        assertTrue(same.message, same.message!!.contains("not newer"))
        val other = InstrumentationRegistry.getInstrumentation().context.packageCodePath
        assertThrows(IOException::class.java) { check.verify(File(other)) }
        val broken = File(context.cacheDir, "broken-${UUID.randomUUID()}.apk").apply { writeText("PK") }
        assertThrows(IOException::class.java) { check.verify(broken) }
        broken.delete()
    }
}
