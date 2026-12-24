package com.thejohnd0e.eaglet.connection

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import com.thejohnd0e.eaglet.eagle.EagleFailure
import com.thejohnd0e.eaglet.gallery.Galleries
import com.thejohnd0e.eaglet.library.FakeEagle
import com.thejohnd0e.eaglet.library.LibrarySession
import com.thejohnd0e.eaglet.library.MemoryStore
import com.thejohnd0e.eaglet.library.StubShare
import com.thejohnd0e.eaglet.library.demoCredentials
import com.thejohnd0e.eaglet.library.demoFolder
import com.thejohnd0e.eaglet.library.demoProfile
import com.thejohnd0e.eaglet.smb.SmbFailure
import com.thejohnd0e.eaglet.ui.EagletApp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

/** Fake Eagle and SMB, the real form. */
class ConnectionTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val eagle = FakeEagle()
    private val share = StubShare()
    private val store = MemoryStore()
    private var used: Credentials? = null

    private val session = LibrarySession(store, { _, credentials -> eagle.also { used = credentials } }, { _, _ -> share })
    private val galleries = Galleries(session)

    @After
    fun cleanUp() = galleries.delete()

    private fun launch() = compose.setContent { EagletApp(session, galleries.exports, newGallery = galleries::create) }

    private fun field(label: String, text: String) = compose.onNodeWithText(label).performScrollTo().performTextInput(text)

    /** Not a touch: the keyboard may still be opening after [field], and the button moves with it. */
    private fun click(text: String) = compose.onNodeWithText(text).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)

    private fun waitFor(text: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        compose.onNodeWithText(text, substring = true).assertIsDisplayed()
    }

    private fun fillAndCheck() {
        waitFor("Connect to Eagle")
        field("Computer IP address", "192.168.0.5")
        field("Eagle API token", "demo-token")
        field("Folder on the computer", """X:\Demo""")
        field("Network share name", "demo")
        field("SMB user", "demo-user")
        field("SMB password", "demo-pass")
        click("Check connection")
    }

    @Test
    fun rejectedTokenHasItsOwnHint() {
        eagle.failure = EagleFailure.UNAUTHORIZED
        launch()
        fillAndCheck()
        waitFor("the token was rejected")
        compose.onNodeWithText("Check connection").assertIsEnabled()
        assertNull(store.saved)
    }

    @Test
    fun smbLoginHasItsOwnHint() {
        share.failure = SmbFailure.AUTH
        launch()
        fillAndCheck()
        waitFor("did not accept the user or password")
        compose.onNodeWithText("Eagle: OK").assertExists()
        compose.onNodeWithText("Folder mapping: OK").assertExists()
        assertNull(store.saved)
    }

    @Test
    fun emptyLibraryConnectsAndSaves() {
        eagle.items = emptyList()
        launch()
        fillAndCheck()
        waitFor("The library has no files yet")
        assertEquals("demo-pass", store.saved?.credentials?.password)
    }

    @Test
    fun badFieldsAreNamedBeforeAnyRequest() {
        launch()
        waitFor("Connect to Eagle")
        field("Computer IP address", "8.8.8.8")
        click("Check connection")
        compose.onNodeWithText("Enter a home network address", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Share name only", substring = true).performScrollTo().assertIsDisplayed()
        assertEquals(0, eagle.libraryCalls)
    }

    @Test
    fun changedHostDoesNotGetOldSecrets() {
        store.saved = SavedConnection(demoProfile, demoCredentials)
        eagle.failure = EagleFailure.REFUSED
        launch()
        waitFor("Library is not available")
        click("Preferences")
        waitFor("Connect to Eagle")
        assertEquals(2, compose.onAllNodesWithText("Saved.", substring = true).fetchSemanticsNodes().size)
        field("Computer IP address", "1")
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithText("Saved.", substring = true).fetchSemanticsNodes().size)
        click("Check connection")
        waitFor("the port is closed")
        assertEquals("", used?.token + used?.password)
    }

    @Test
    fun unverifiableLibraryIsHiddenUntilAllowed() {
        store.saved = SavedConnection(demoProfile, demoCredentials)
        eagle.folders = listOf(demoFolder("f", null))
        launch()
        waitFor("Library “one” is hidden")
        click("Show library")
        waitFor("Show the whole library?")
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Library “one” is hidden").assertIsDisplayed()
        click("Show library")
        waitFor("Show the whole library?")
        compose.onNode(hasText("Show library") and hasAnyAncestor(isDialog())).performClick()
        waitFor("one · 1 item")
    }

    @Test
    fun forgetAsksFirst() {
        store.saved = SavedConnection(demoProfile, demoCredentials)
        launch()
        waitFor("one · 1 item")
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText("Forget connection").performClick()
        waitFor("Forget connection?")
        compose.onNode(hasText("Forget connection") and hasAnyAncestor(isDialog())).performClick()
        waitFor("Connect to Eagle")
        assertNull(store.saved)
    }
}
