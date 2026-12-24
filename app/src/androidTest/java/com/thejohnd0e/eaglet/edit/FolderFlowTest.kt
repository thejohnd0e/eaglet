package com.thejohnd0e.eaglet.edit

import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import com.thejohnd0e.eaglet.connection.SavedConnection
import com.thejohnd0e.eaglet.eagle.EagleBuild
import com.thejohnd0e.eaglet.eagle.EagleFailure
import com.thejohnd0e.eaglet.eagle.WriteResult
import com.thejohnd0e.eaglet.gallery.Galleries
import com.thejohnd0e.eaglet.gallery.GalleryViewModel
import com.thejohnd0e.eaglet.library.FakeEagle
import com.thejohnd0e.eaglet.library.LibrarySession
import com.thejohnd0e.eaglet.library.MemoryStore
import com.thejohnd0e.eaglet.library.StubShare
import com.thejohnd0e.eaglet.library.demoCredentials
import com.thejohnd0e.eaglet.library.demoFolder
import com.thejohnd0e.eaglet.library.demoItem
import com.thejohnd0e.eaglet.library.demoProfile
import com.thejohnd0e.eaglet.ui.EagletApp
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class FolderFlowTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val eagle = FakeEagle().apply {
        folders = listOf(demoFolder("a"), demoFolder("b", false, demoFolder("inner")), demoFolder("c"), demoFolder("locked", true))
        items = List(4) { demoItem("I$it", "a", name = "N$it").copy(modificationTime = 100L - it) }
    }
    private val session = LibrarySession(MemoryStore(SavedConnection(demoProfile, demoCredentials)), { _, _ -> eagle }, { _, _ -> StubShare() })
    private val galleries = Galleries(session)
    private lateinit var gallery: GalleryViewModel

    @After
    fun cleanUp() = galleries.delete()

    private fun launch(folder: String? = null) {
        compose.setContent {
            EagletApp(session, galleries.exports, EditController(session, System::currentTimeMillis) { 60_000 }) { galleries.create().also { gallery = it } }
        }
        waitUntil { compose.onAllNodesWithContentDescription("N0.png").fetchSemanticsNodes().isNotEmpty() }
        if (folder != null) compose.runOnIdle { gallery.selectFolder(folder) }
        compose.waitForIdle()
    }

    private fun waitUntil(condition: () -> Boolean) {
        compose.waitUntil(5_000, condition)
        compose.waitForIdle()
    }

    private fun count(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size
    private fun waitText(text: String) = waitUntil { count(text) > 0 }
    private fun hold(tile: String) = compose.onNodeWithContentDescription(tile).performTouchInput { longClick() }
    private fun tap(description: String) = compose.onNodeWithContentDescription(description).performClick()
    private fun picked() = compose.runOnIdle { gallery.ui.value.picked }

    private fun inPicker(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(isDialog()) and !hasSetTextAction())

    private fun choose(folder: String) {
        waitText("Search folders")
        // A recent folder is in the tree as well.
        compose.onAllNodes(hasText(folder) and hasAnyAncestor(isDialog())).onFirst().performClick()
    }

    @Test
    fun selectedFilesMoveAndComeBack() {
        launch("a")
        waitText("one · 4 items")
        hold("N0.png")
        tap("N2.png")
        tap("Move to Folder")
        choose("Folder b")
        waitText("2 items moved to “Folder b”")
        waitText("one · 2 items")
        assertEquals(listOf("I0" to listOf("b"), "I2" to listOf("b")), eagle.filed)
        assertEquals(emptySet<String>(), picked())
        compose.onNodeWithText("Undo").performClick()
        waitText("one · 4 items")
        assertEquals(listOf("I0" to listOf("a"), "I2" to listOf("a")), eagle.filed.drop(2))
        assertEquals(0, eagle.writes.size)
    }

    /** As in Eagle: outside a folder there is nothing to leave. */
    @Test
    fun fromAllTheFolderIsOnlyAdded() {
        launch()
        hold("N1.png")
        tap("Select All")
        waitText("4 selected")
        compose.onNodeWithContentDescription("Select All").assertIsNotEnabled()
        tap("Add to Folder")
        choose("Folder c")
        waitText("4 items added to “Folder c”")
        waitText("one · 4 items")
        assertEquals(List(4) { "I$it" to listOf("a", "c") }, eagle.filed)
        hold("N1.png")
        tap("Add to Folder")
        choose("Folder c")
        waitText("Already in “Folder c”.")
        assertEquals(4, eagle.filed.size)
    }

    @Test
    fun pickerSearchesRemembersAndHidesLockedFolders() {
        launch("a")
        hold("N0.png")
        tap("Move to Folder")
        waitText("Search folders")
        assertEquals(0, count("Folder locked"))
        assertEquals(0, count("Folder inner"))
        assertEquals(0, count("Recent"))
        compose.onNodeWithText("Search folders").performTextInput("INN")
        waitText("Folder inner")
        inPicker("Folder c").assertDoesNotExist()
        inPicker("Folder inner").performClick()
        waitText("1 item moved to “Folder inner”")
        hold("N1.png")
        tap("Move to Folder")
        waitText("Recent")
        // Its branch is collapsed: this is the one among the recent folders.
        inPicker("Folder inner").assertIsDisplayed().performClick()
        waitUntil { eagle.filed.size == 2 }
        assertEquals("I1" to listOf("inner"), eagle.filed.last())
        waitUntil { runBlocking { galleries.positions.recentFolders(gallery.ui.value.ref!!.key) } == listOf("inner") }
    }

    @Test
    fun cancelChangesNothing() {
        launch("a")
        hold("N0.png")
        tap("Move to Folder")
        waitText("Search folders")
        inPicker("Cancel").performClick()
        compose.waitForIdle()
        assertEquals(setOf("I0"), picked())
        assertEquals(0, eagle.filed.size)
    }

    @Test
    fun viewerGoesOnToTheNextFileAndUndoReturns() {
        launch("a")
        tap("N1.png")
        waitText("2 of 4")
        compose.onNodeWithText("Folder…").performClick()
        choose("Folder c")
        waitText("2 of 3")
        compose.onNodeWithText("N2").assertIsDisplayed()
        compose.onNodeWithText("Undo").performClick()
        waitText("2 of 4")
        compose.onNodeWithText("N1").assertIsDisplayed()
        assertEquals(listOf("I1" to listOf("c"), "I1" to listOf("a")), eagle.filed)
    }

    @Test
    fun partialResultKeepsTheRestSelected() {
        launch("a")
        hold("N0.png")
        tap("Select All")
        eagle.beforeWrite = { if (eagle.filed.size == 2) { eagle.writeResult = WriteResult.REJECTED; eagle.applies = false } }
        tap("Move to Folder")
        choose("Folder b")
        waitText("Done: 1 of 4.")
        compose.onNodeWithText("Close").performClick()
        waitText("3 selected")
        assertEquals(setOf("I1", "I2", "I3"), picked())
        assertEquals(2, eagle.filed.size)
    }

    @Test
    fun otherEagleAndLostConnectionAreRefused() {
        eagle.build = EagleBuild("5.0.0", "1")
        launch("a")
        hold("N0.png")
        tap("Move to Folder")
        choose("Folder b")
        waitText("Folders have not been tested with the version of Eagle")
        compose.onNodeWithText("Close").performClick()
        eagle.failure = EagleFailure.TIMEOUT
        runBlocking { session.retry() }
        waitText("Connection lost")
        compose.onNodeWithContentDescription("Move to Folder").assertIsNotEnabled()
        assertEquals(0, eagle.filed.size)
    }

    @Test
    fun switchedLibraryClosesThePicker() {
        launch("a")
        hold("N0.png")
        tap("Move to Folder")
        waitText("Search folders")
        eagle.path = """X:\Demo\two.library"""
        runBlocking { session.retry() }
        waitUntil { count("Search folders") == 0 }
        assertEquals(0, eagle.filed.size)
    }

    private fun center(tile: String): Offset = compose.onNodeWithContentDescription(tile).fetchSemanticsNode().boundsInRoot.center

    /** Hold a tile and draw over the next ones without lifting the finger. */
    @Test
    fun sweepSelectsARunAndBackDeselects() {
        launch()
        val places = List(4) { center("N$it.png") }
        compose.onRoot().performTouchInput {
            down(places[0])
            advanceEventTime(800)
            moveTo(places[1])
            moveTo(places[3])
        }
        compose.waitForIdle()
        assertEquals(setOf("I0", "I1", "I2", "I3"), picked())
        compose.onRoot().performTouchInput { moveTo(places[1]) }
        compose.waitForIdle()
        assertEquals(setOf("I0", "I1"), picked())
        compose.onRoot().performTouchInput { up() }
        // The lifted finger is not a tap.
        waitText("2 selected")
        // From a selected tile the same movement deselects.
        compose.onRoot().performTouchInput {
            down(places[0])
            advanceEventTime(800)
            moveTo(places[1])
            up()
        }
        compose.waitForIdle()
        assertEquals(emptySet<String>(), picked())
    }

    /** Near the edge the grid scrolls by itself and goes on selecting. */
    @Test
    fun sweepScrollsAtTheEdge() {
        eagle.items = List(300) { demoItem("I$it", "a", name = "N$it").copy(modificationTime = 1_000L - it) }
        launch()
        val start = center("N0.png")
        // While the finger is at the edge the grid never stops, so the clock is moved by hand.
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput {
            down(start)
            advanceEventTime(800)
            moveTo(Offset(center.x, bottom - 30))
        }
        compose.mainClock.advanceTimeBy(1_500)
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val selected = picked()
        assertTrue("${selected.size}", selected.size > 30)
        assertTrue(compose.runOnIdle { gallery.grid.firstVisibleItemIndex } > 0)
        // One run without gaps.
        assertEquals(List(selected.size) { "I$it" }.toSet(), selected)
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(selected.size, picked().size)
    }

    /** The first row is within the edge zone: a trembling finger must neither scroll nor select more. */
    @Test
    fun tremblingFingerAtTheEdgeHoldsOneTile() {
        eagle.items = List(300) { demoItem("I$it", "a", name = "N$it").copy(modificationTime = 1_000L - it) }
        launch()
        compose.runOnIdle { gallery.grid.requestScrollToItem(100) }
        compose.waitForIdle()
        val first = compose.runOnIdle { gallery.grid.firstVisibleItemIndex }
        val place = center("N$first.png")
        compose.onRoot().performTouchInput {
            down(place)
            advanceEventTime(800)
            repeat(6) { moveBy(Offset(if (it % 2 == 0) 3f else -3f, -1f)) }
            up()
        }
        compose.waitForIdle()
        assertEquals(setOf("I$first"), picked())
        assertEquals(first, compose.runOnIdle { gallery.grid.firstVisibleItemIndex })
    }

    @Test
    fun plainScrollingSelectsNothing() {
        eagle.items = List(300) { demoItem("I$it", "a", name = "N$it").copy(modificationTime = 1_000L - it) }
        launch()
        hold("N0.png")
        compose.onRoot().performTouchInput {
            down(center)
            repeat(5) { moveBy(Offset(0f, -120f)) }
            up()
        }
        compose.waitForIdle()
        assertTrue(compose.runOnIdle { gallery.grid.firstVisibleItemIndex } > 0)
        assertEquals(setOf("I0"), picked())
    }
}
