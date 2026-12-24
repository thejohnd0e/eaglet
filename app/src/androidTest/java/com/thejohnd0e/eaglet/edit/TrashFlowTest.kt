package com.thejohnd0e.eaglet.edit

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import com.thejohnd0e.eaglet.connection.SavedConnection
import com.thejohnd0e.eaglet.eagle.EagleFailure
import com.thejohnd0e.eaglet.eagle.WriteResult
import com.thejohnd0e.eaglet.gallery.Galleries
import com.thejohnd0e.eaglet.gallery.GalleryViewModel
import com.thejohnd0e.eaglet.library.FakeEagle
import com.thejohnd0e.eaglet.library.LibrarySession
import com.thejohnd0e.eaglet.library.MemoryStore
import com.thejohnd0e.eaglet.library.demoCredentials
import com.thejohnd0e.eaglet.library.demoItem
import com.thejohnd0e.eaglet.library.demoProfile
import com.thejohnd0e.eaglet.smb.Entry
import com.thejohnd0e.eaglet.smb.FakeShare
import com.thejohnd0e.eaglet.ui.EagletApp
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class TrashFlowTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val eagle = FakeEagle().apply {
        items = List(3) { demoItem("I$it", name = "N$it").copy(modificationTime = 100L - it) }
    }
    private val share = FakeShare(
        mapOf(
            "" to listOf("one", "two").map { Entry("$it.library", 0, false, true) },
            "one.library/images" to List(3) { Entry("I$it.info", 0, false, true) },
        ),
    )
    private val session = LibrarySession(
        MemoryStore(SavedConnection(demoProfile, demoCredentials)), { _, _ -> eagle }, { _, _ -> share },
    )
    private val galleries = Galleries(session)
    private var window = 60_000L
    private var clock: () -> Long = System::currentTimeMillis

    @After
    fun cleanUp() = galleries.delete()

    private lateinit var gallery: GalleryViewModel

    private fun launch(open: String, isEnabled: Boolean = true) {
        launchGrid(open, isEnabled)
        compose.onNodeWithContentDescription(open).performClick()
        waitText("of ${eagle.items.size}")
    }

    private fun launchGrid(wait: String = "N0.png", isEnabled: Boolean = true) {
        val trash = if (isEnabled) EditController(session, { clock() }) { window } else null
        compose.setContent { EagletApp(session, galleries.exports, trash) { galleries.create().also { gallery = it } } }
        waitUntil { compose.onAllNodesWithContentDescription(wait).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun section(name: String) {
        compose.onNodeWithContentDescription("Show sidebar").performClick()
        compose.onNode(hasText(name) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)).performClick()
        compose.waitForIdle()
    }

    /** In the viewer it has a name; in the narrow selection bar it is only an icon. */
    private fun trashButton() =
        compose.onNode((hasText("Move to Trash") or hasContentDescription("Move to Trash")) and !hasAnyAncestor(isDialog()))

    private fun hold(tile: String) = compose.onNodeWithContentDescription(tile).performTouchInput { longClick() }

    private fun tap(tile: String) = compose.onNodeWithContentDescription(tile).performClick()

    private fun picked() = compose.runOnIdle { gallery.ui.value.picked }

    private fun waitUntil(condition: () -> Boolean) {
        compose.waitUntil(5_000, condition)
        compose.waitForIdle()
    }

    private fun count(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size

    private fun waitText(text: String) = waitUntil { count(text) > 0 }

    private fun confirm(question: String = "will disappear from all folders") {
        trashButton().performClick()
        waitText(question)
        compose.onNode(hasText("Move to Trash") and hasAnyAncestor(isDialog())).performClick()
    }

    @Test
    fun cancel() {
        launch("N1.png")
        trashButton().performClick()
        waitText("“N1.png” will disappear from all folders of the library “one”")
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("2 of 3").assertIsDisplayed()
        assertEquals(0, eagle.writes.size)
    }

    @Test
    fun moveShowsTheNextAndUndoReturns() {
        launch("N1.png")
        confirm()
        waitText("Moved to Eagle Trash")
        waitText("2 of 2")
        compose.onNodeWithText("N2").assertIsDisplayed()
        compose.onNodeWithText("Undo").performClick()
        waitText("2 of 3")
        compose.onNodeWithText("N1").assertIsDisplayed()
        assertEquals(listOf("I1" to true, "I1" to false), eagle.writes)
        assertEquals(0, count("Undo"))
    }

    private fun trashAtOnce() {
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText("Preferences").performClick()
        compose.onNode(isToggleable() and hasText("Move to Trash without asking")).assertIsOff().performClick().assertIsOn()
        compose.onNodeWithText("Close").performClick()
        compose.waitForIdle()
    }

    @Test
    fun withoutAskingTheFileGoesAtOnceAndUndoReturnsIt() {
        launchGrid()
        trashAtOnce()
        tap("N1.png")
        waitText("2 of 3")
        trashButton().performClick()
        waitText("Moved to Eagle Trash")
        waitText("2 of 2")
        assertEquals(0, count("Move to Eagle Trash?"))
        compose.onNodeWithText("Undo").performClick()
        waitText("2 of 3")
        assertEquals(listOf("I1" to true, "I1" to false), eagle.writes)
    }

    /** The button stays under the finger while the next file takes the place of the deleted one. */
    @Test
    fun withoutAskingADoubleTapTakesOneFile() {
        var now = 1_000L
        clock = { now }
        launchGrid()
        trashAtOnce()
        tap("N0.png")
        waitText("1 of 3")
        trashButton().performClick()
        waitText("1 of 2")
        now += 300
        trashButton().performClick()
        compose.waitForIdle()
        assertEquals(listOf("I0" to true), eagle.writes)
        now += 300
        trashButton().performClick()
        waitText("1 of 1")
        assertEquals(listOf("I0" to true, "I1" to true), eagle.writes)
    }

    @Test
    fun withoutAskingSeveralFilesGoAndTheChecksStay() {
        launchGrid()
        trashAtOnce()
        hold("N0.png")
        tap("N1.png")
        tap("N2.png")
        eagle.beforeWrite = { if (eagle.writes.size == 2) { eagle.writeResult = WriteResult.REJECTED; eagle.applies = false } }
        trashButton().performClick()
        waitText("Moved to Trash: 1 of 3.")
        assertEquals(2, eagle.writes.size)
    }

    @Test
    fun lastFileLeavesAnEmptyLibrary() {
        eagle.items = eagle.items.take(1)
        launch("N0.png")
        confirm()
        waitText("The library has no files yet")
        compose.onNodeWithText("Undo").performClick()
        waitText("1 of 1")
    }

    @Test
    fun undoDisappearsInTime() {
        window = 300
        launch("N0.png")
        confirm()
        waitText("1 of 2")
        waitUntil { count("Undo") == 0 }
        assertEquals(1, eagle.writes.size)
    }

    @Test
    fun switchedLibraryClosesTheQuestion() {
        launch("N1.png")
        trashButton().performClick()
        waitText("Move to Eagle Trash?")
        eagle.path = """X:\Demo\two.library"""
        runBlocking { session.retry() }
        waitText("two ·")
        assertEquals(0, count("Move to Eagle Trash?"))
        assertEquals(0, eagle.writes.size)
    }

    @Test
    fun switchedLibraryClosesUndo() {
        launch("N1.png")
        confirm()
        waitText("Undo")
        eagle.path = """X:\Demo\two.library"""
        runBlocking { session.retry() }
        waitText("two ·")
        assertEquals(0, count("Undo"))
        assertEquals(1, eagle.writes.size)
    }

    @Test
    fun unknownResultIsSaidPlainly() {
        launch("N1.png")
        eagle.writeResult = WriteResult.UNKNOWN
        eagle.applies = false
        confirm()
        waitText("The result for “N1.png” is unknown")
        compose.onNodeWithText("Close").performClick()
        compose.waitForIdle()
        assertEquals(0, count("Undo"))
        assertEquals(1, eagle.writes.size)
    }

    @Test
    fun hiddenUntilAccepted() {
        launch("N1.png", isEnabled = false)
        assertEquals(0, count("Move to Trash"))
    }

    @Test
    fun holdSelectsAndTapsToggle() {
        launchGrid()
        hold("N1.png")
        waitText("1 selected")
        compose.onNodeWithContentDescription("N1.png").assertIsSelected()
        compose.onNodeWithContentDescription("N0.png").assertIsNotSelected()
        tap("N0.png")
        waitText("2 selected")
        // In this mode a tap does not open the file.
        assertEquals(0, count("of 3"))
        tap("N1.png")
        waitText("1 selected")
        assertEquals(setOf("I0"), picked())
        tap("N0.png")
        waitText("one · 3 items")
        hold("N2.png")
        waitText("1 selected")
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        waitText("one · 3 items")
        assertEquals(emptySet<String>(), picked())
        tap("N2.png")
        waitText("3 of 3")
        assertEquals(0, eagle.writes.size)
    }

    @Test
    fun severalFilesGoAndComeBack() {
        launchGrid()
        hold("N0.png")
        tap("N2.png")
        waitText("2 selected")
        confirm("Selected: 2 items. They will disappear from all folders of the library “one”")
        waitText("Moved to Eagle Trash: 2 items")
        waitText("one · 1 item")
        assertEquals(listOf("I0" to true, "I2" to true), eagle.writes)
        compose.onNodeWithText("Undo").performClick()
        // We stay in the grid and do not get into the viewer.
        waitText("one · 3 items")
        assertEquals(listOf("I0" to true, "I2" to true, "I0" to false, "I2" to false), eagle.writes)
        assertEquals(emptySet<String>(), picked())
    }

    @Test
    fun partialResultKeepsTheRestSelected() {
        launchGrid()
        hold("N0.png")
        tap("N1.png")
        tap("N2.png")
        eagle.beforeWrite = { if (eagle.writes.size == 2) { eagle.writeResult = WriteResult.REJECTED; eagle.applies = false } }
        confirm("Selected: 3 items")
        waitText("Moved to Trash: 1 of 3.")
        compose.onNodeWithText("Close").performClick()
        waitText("2 selected")
        assertEquals(setOf("I1", "I2"), picked())
        assertEquals(2, eagle.writes.size)
    }

    /** What a search hides must not go to the trash with what is visible. */
    @Test
    fun hiddenFilesAreUnselected() {
        launchGrid()
        compose.onNodeWithContentDescription("Search").performClick()
        waitText("Name or tag")
        hold("N0.png")
        tap("N1.png")
        waitText("2 selected")
        compose.onNodeWithText("Name or tag").performTextInput("N1")
        waitText("1 selected")
        assertEquals(setOf("I1"), picked())
    }

    @Test
    fun noTrashWithoutConnection() {
        launchGrid()
        hold("N0.png")
        trashButton().assertIsEnabled()
        eagle.failure = EagleFailure.TIMEOUT
        runBlocking { session.retry() }
        waitText("Connection lost")
        trashButton().assertIsNotEnabled()
        eagle.failure = null
        eagle.path = """X:\Demo\two.library"""
        runBlocking { session.retry() }
        waitText("two · 3 items")
        assertEquals(emptySet<String>(), picked())
    }

    @Test
    fun binShowsAndRestores() {
        eagle.items = eagle.items.map { if (it.id == "I0") it else it.copy(isDeleted = true) }
        launchGrid()
        section("Trash")
        waitText("one · 2 items")
        compose.onNodeWithContentDescription("N0.png").assertDoesNotExist()
        tap("N1.png")
        waitText("1 selected")
        compose.onNodeWithText("Restore").performClick()
        waitText("Restored: 1 item")
        waitText("one · 1 item")
        assertEquals(listOf("I1" to false), eagle.writes)
        compose.onNodeWithContentDescription("N1.png").assertDoesNotExist()
        section("All")
        waitText("one · 2 items")
        compose.onNodeWithContentDescription("N1.png").assertIsDisplayed()
    }

    @Test
    fun deletedFileAppearsInTheBin() {
        launchGrid()
        section("Trash")
        waitText("Trash is empty")
        section("All")
        hold("N2.png")
        confirm()
        waitText("one · 2 items")
        section("Trash")
        waitUntil { compose.onAllNodesWithContentDescription("N2.png").fetchSemanticsNodes().isNotEmpty() }
        waitText("one · 1 item")
    }

    @Test
    fun libraryIsChangedFromTheHeader() {
        launchGrid()
        compose.onNodeWithText("one · 3 items").performClick()
        waitText("It will also be switched in the Eagle window on the computer.")
        compose.onNodeWithText("two").performClick()
        waitText("two · 3 items")
        assertEquals(1, eagle.switches.size)
        assertEquals(0, count("It will also be switched"))
    }

    @Test
    fun refusedLibraryIsExplained() {
        eagle.onSwitch = { WriteResult.REJECTED }
        launchGrid()
        compose.onNodeWithText("one · 3 items").performClick()
        waitText("It will also be switched")
        compose.onNodeWithText("two").performClick()
        waitText("Eagle refused to open “two”.")
        compose.onNodeWithText("Close").performClick()
        waitText("one · 3 items")
    }
}
