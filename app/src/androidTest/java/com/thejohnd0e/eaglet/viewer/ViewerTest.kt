package com.thejohnd0e.eaglet.viewer

import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.os.Debug
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import com.thejohnd0e.eaglet.connection.SavedConnection
import com.thejohnd0e.eaglet.eagle.Item
import com.thejohnd0e.eaglet.gallery.Galleries
import com.thejohnd0e.eaglet.gallery.GalleryViewModel
import com.thejohnd0e.eaglet.library.CatalogPhase
import com.thejohnd0e.eaglet.library.FakeEagle
import com.thejohnd0e.eaglet.library.LibrarySession
import com.thejohnd0e.eaglet.library.MemoryStore
import com.thejohnd0e.eaglet.library.demoCredentials
import com.thejohnd0e.eaglet.library.demoItem
import com.thejohnd0e.eaglet.library.demoProfile
import com.thejohnd0e.eaglet.smb.Entry
import com.thejohnd0e.eaglet.smb.FakeShare
import com.thejohnd0e.eaglet.ui.EagletApp
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ViewerTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val dirs = mutableMapOf("one.library/images" to emptyList<Entry>())
    private val share = FakeShare(dirs)
    private val eagle = FakeEagle().apply { items = emptyList() }
    private val session = LibrarySession(MemoryStore(SavedConnection(demoProfile, demoCredentials)), { _, _ -> eagle }, { _, _ -> share })
    private val galleries = Galleries(session)
    private lateinit var gallery: GalleryViewModel

    @After
    fun cleanUp() = galleries.delete()

    private val picture = ByteArrayOutputStream().also {
        Bitmap.createBitmap(60, 40, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF336699.toInt()) }.compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()

    /** The first item is the newest: the grid order matches the numbers. */
    private fun put(count: Int, ext: (Int) -> String = { "png" }) {
        eagle.items = List(count) { item(it, ext(it)) }
        eagle.items.forEach {
            val dir = "one.library/images/${it.id}.info"
            val name = "${it.name}.${it.ext}"
            dirs[dir] = listOf(Entry(name, picture.size.toLong(), false))
            share.contents["$dir/$name"] = picture
        }
    }

    private fun item(number: Int, ext: String): Item =
        demoItem("I$number", name = "N$number").copy(ext = ext, modificationTime = 10_000L - number, width = 60, height = 40, tags = listOf("forest"))

    private fun launch(open: String) {
        compose.setContent { EagletApp(session, galleries.exports) { galleries.create().also { gallery = it } } }
        waitUntil { compose.onAllNodesWithContentDescription(open).fetchSemanticsNodes().isNotEmpty() && gallery.ui.value.phase == CatalogPhase.COMPLETE }
        compose.onNodeWithContentDescription(open).performClick()
        waitImage(open)
    }

    private fun waitUntil(condition: () -> Boolean) {
        compose.waitUntil(5_000, condition)
        compose.waitForIdle()
    }

    /** The original is loaded, not only the thumbnail. */
    private fun waitImage(name: String) {
        waitUntil {
            compose.onAllNodesWithContentDescription(name).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithContentDescription("Loading original", useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun waitText(text: String) = waitUntil { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun back() {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()
    }

    private val isZoomed = hasStateDescription("Zoomed in")
    private val isNotZoomed = SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription)

    @Test
    fun navigation() {
        put(3)
        launch("N1.png")
        compose.onNodeWithText("2 of 3").assertIsDisplayed()
        val image = compose.onNodeWithContentDescription("N1.png")
        image.performTouchInput { pinch(center - Offset(50f, 0f), center - Offset(300f, 0f), center + Offset(50f, 0f), center + Offset(300f, 0f)) }
        compose.waitForIdle()
        image.assert(isZoomed)
        image.performTouchInput { swipeLeft() }
        compose.waitForIdle()
        compose.onNodeWithText("2 of 3").assertIsDisplayed()
        back()
        image.assert(isNotZoomed)
        image.performTouchInput { swipeLeft() }
        waitText("3 of 3")
        waitImage("N2.png")
        compose.onNodeWithContentDescription("N2.png").assert(isNotZoomed).performTouchInput { swipeLeft() }
        compose.waitForIdle()
        compose.onNodeWithText("3 of 3").assertIsDisplayed()
        compose.onNode(hasText("Next") and hasClickAction()).assertIsNotEnabled()

        compose.onNodeWithContentDescription("N2.png").performTouchInput { click(center) }
        waitUntil { compose.onAllNodesWithText("3 of 3").fetchSemanticsNodes().isEmpty() }
        assertEquals(0, compose.onAllNodesWithContentDescription("Thumbnail: N2.png").fetchSemanticsNodes().size)
        compose.onNodeWithContentDescription("N2.png").performTouchInput { click(center) }
        waitText("3 of 3")
        compose.onNodeWithContentDescription("Thumbnail: N2.png").assertIsDisplayed()
        back()
        waitText("one · 3 items")
        compose.onNodeWithContentDescription("N2.png").assertIsDisplayed()
    }

    @Test
    fun doubleTapZoomsAndSwipeRightGoesBack() {
        put(3)
        launch("N1.png")
        val image = compose.onNodeWithContentDescription("N1.png")
        image.performTouchInput { doubleClick() }
        waitUntil { compose.onAllNodes(isZoomed).fetchSemanticsNodes().isNotEmpty() }
        image.performTouchInput { doubleClick() }
        waitUntil { compose.onAllNodes(isZoomed).fetchSemanticsNodes().isEmpty() }
        image.performTouchInput { swipeRight() }
        waitText("1 of 3")
        compose.onNode(hasText("Previous") and hasClickAction()).assertIsNotEnabled()
    }

    @Test
    fun stripAndArrowsShareOneSelection() {
        put(40)
        launch("N0.png")
        compose.onNodeWithContentDescription("Thumbnail: N3.png").performClick()
        waitText("4 of 40")
        repeat(3) { compose.onNode(hasText("Next") and hasClickAction()).performClick() }
        waitText("7 of 40")
        waitImage("N6.png")
        compose.onNodeWithContentDescription("Thumbnail: N6.png").assertIsDisplayed()
        compose.onNodeWithText("N6").assertIsDisplayed()
    }

    /** The former 56 dp were too small: on an ordinary screen they are twice as large. */
    @Test
    fun filmstripIsLargeEnough() {
        put(5)
        launch("N1.png")
        val density = compose.activity.resources.displayMetrics.density
        val size = compose.onNodeWithContentDescription("Thumbnail: N1.png").fetchSemanticsNode().size
        assertEquals(size.width, size.height)
        assertTrue("${size.height / density}", size.height / density >= 111f)
    }

    @Test
    fun returnsToATileBeyondTheFirstScreen() {
        put(120)
        launch("N0.png")
        repeat(4) {
            val last = compose.onAllNodesWithContentDescription("Thumbnail:", substring = true).fetchSemanticsNodes().size
            compose.onAllNodesWithContentDescription("Thumbnail:", substring = true)[last - 1].performClick()
            compose.waitForIdle()
        }
        val name = compose.onAllNodes(hasText("of 120", substring = true)).fetchSemanticsNodes().single()
            .config[SemanticsProperties.Text].single().text.substringBefore(" ").toInt() - 1
        back()
        waitText("one · 120 items")
        compose.onNodeWithContentDescription("N$name.png").assertIsDisplayed()
    }

    @Test
    fun singleFileAndInfo() {
        put(1) { "psd" }
        launch("N0.psd")
        compose.onNodeWithText("1 of 1").assertIsDisplayed()
        compose.onNodeWithText("PSD · Preview").assertIsDisplayed()
        compose.onNodeWithText("No preview").assertIsDisplayed()
        listOf("Previous", "Next").forEach { compose.onNode(hasText(it) and hasClickAction()).assertIsNotEnabled() }
        assertEquals(0, compose.onAllNodesWithText("Move to Trash").fetchSemanticsNodes().size)
        compose.onNodeWithText("Info").performClick()
        waitText("60 × 40")
        compose.onNodeWithText("forest").assertExists()
        back()
        waitUntil { compose.onAllNodesWithText("60 × 40").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("1 of 1").assertIsDisplayed()
    }

    @Test
    fun missingFileSaysWhyAndNeighboursWork() {
        put(2)
        dirs["one.library/images/I0.info"] = emptyList()
        launch("N0.png")
        compose.onNodeWithText("Could not read the file", substring = true).assertIsDisplayed()
        put(2)
        compose.onNodeWithText("Try again").performClick()
        waitUntil { compose.onAllNodesWithText("Could not read the file", substring = true).fetchSemanticsNodes().isEmpty() }
        compose.onNode(hasText("Next") and hasClickAction()).performClick()
        waitText("2 of 2")
    }

    @Test
    fun vanishedFileGivesWayToTheNext() {
        put(3)
        launch("N1.png")
        eagle.items = eagle.items.filter { it.id != "I1" }
        compose.runOnIdle { gallery.refresh() }
        waitText("2 of 2")
        compose.onNodeWithContentDescription("N2.png").assertIsDisplayed()
        eagle.items = eagle.items.filter { it.id != "I2" }
        compose.runOnIdle { gallery.refresh() }
        waitText("1 of 1")
        compose.onNodeWithContentDescription("N0.png").assertIsDisplayed()
        eagle.items = emptyList()
        compose.runOnIdle { gallery.refresh() }
        waitText("The library has no files yet")
    }

    /** A new item came before the one shown: the number changes, the file does not. */
    @Test
    fun insertedFileDoesNotMoveTheViewer() {
        put(3)
        launch("N1.png")
        eagle.items = eagle.items + demoItem("NEW", name = "NEW").copy(modificationTime = 99_999)
        compose.runOnIdle { gallery.refresh() }
        waitText("3 of 4")
        compose.onNodeWithContentDescription("N1.png").assertIsDisplayed()
        compose.onNodeWithText("N1").assertIsDisplayed()
        compose.onNodeWithContentDescription("N1.png").performTouchInput { swipeRight() }
        waitText("2 of 4")
    }

    @Test
    fun switchedLibraryClosesTheViewer() {
        put(3)
        launch("N1.png")
        eagle.path = """X:\Demo\two.library"""
        eagle.items = listOf(demoItem("Z1"))
        runBlocking { session.retry() }
        waitText("two · 1 item")
        assertEquals(0, compose.onAllNodesWithContentDescription("N1.png").fetchSemanticsNodes().size)
    }

    /** Viewed originals do not pile up: each takes tens of megabytes. */
    @Test
    fun viewedOriginalsAreReleased() {
        val large = ByteArrayOutputStream().also {
            val bitmap = Bitmap.createBitmap(2000, 2000, Bitmap.Config.ARGB_8888)
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            bitmap.recycle()
        }.toByteArray()
        put(14)
        eagle.items.forEach {
            val dir = "one.library/images/${it.id}.info"
            dirs[dir] = listOf(Entry("${it.name}.png", large.size.toLong(), false))
            share.contents["$dir/${it.name}.png"] = large
        }
        launch("N0.png")
        fun allocated(): Long {
            repeat(3) {
                Runtime.getRuntime().gc()
                System.runFinalization()
                Thread.sleep(100)
            }
            return Debug.getNativeHeapAllocatedSize() / 1_000_000
        }
        fun step(number: Int) {
            compose.onNodeWithText("Next").performClick()
            waitText("${number + 1} of 14")
            waitImage("N$number.png")
        }
        (1..3).forEach(::step)
        val before = allocated()
        (4..13).forEach(::step)
        // Ten pictures of 16 MB would take 160.
        val grown = allocated() - before
        assertTrue("grew by $grown MB", grown < 60)
    }

    @Test
    fun rotationKeepsTheFile() {
        put(3)
        launch("N1.png")
        val before = compose.activity
        before.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        val deadline = System.currentTimeMillis() + 10_000
        while (compose.activity === before || compose.activity.lifecycle.currentState != Lifecycle.State.RESUMED) {
            check(System.currentTimeMillis() < deadline) { "the Activity was not recreated" }
            Thread.sleep(50)
        }
        // The Activity is recreated and its content is set anew: the ViewModel has to remember the file.
        compose.runOnUiThread { compose.activity.setContent { EagletApp(session, galleries.exports) { error("the ViewModel is lost") } } }
        waitText("2 of 3")
        compose.onNodeWithContentDescription("N1.png").assertIsDisplayed()
        compose.onNodeWithText("Info").assertIsDisplayed()
    }
}
