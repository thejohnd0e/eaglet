package com.thejohnd0e.eaglet.acceptance

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.thejohnd0e.eaglet.eagle.EagleFailure
import com.thejohnd0e.eaglet.gallery.Galleries
import com.thejohnd0e.eaglet.library.FakeEagle
import com.thejohnd0e.eaglet.library.LibrarySession
import com.thejohnd0e.eaglet.library.MemoryStore
import com.thejohnd0e.eaglet.library.demoItem
import com.thejohnd0e.eaglet.smb.Entry
import com.thejohnd0e.eaglet.smb.FakeShare
import com.thejohnd0e.eaglet.ui.EagletApp
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Connect, search, view, lose the connection, recover, switch the library. Eagle and SMB are fake. */
class EagletAcceptanceTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val dirs = mutableMapOf("one.library/images" to emptyList<Entry>())
    private val share = FakeShare(dirs)
    private val eagle = FakeEagle()
    private val session = LibrarySession(MemoryStore(), { _, _ -> eagle }, { _, _ -> share })
    private val galleries = Galleries(session)
    private val red = picture(0xFFCC0000.toInt())
    private val green = picture(0xFF00AA00.toInt())

    @After
    fun cleanUp() = galleries.delete()

    private fun picture(color: Int) = ByteArrayOutputStream().also {
        Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()

    private fun put(library: String, id: String, name: String, data: ByteArray?) {
        val dir = "$library.library/images/$id.info"
        dirs[dir] = listOf(Entry("$name.png", red.size.toLong(), false))
        if (data != null) {
            dirs[dir] = listOf(Entry("$name.png", data.size.toLong(), false))
            share.contents["$dir/$name.png"] = data
        }
    }

    private fun waitUntil(condition: () -> Boolean) {
        compose.waitUntil(5_000, condition)
        compose.waitForIdle()
    }

    private fun waitText(text: String) =
        waitUntil { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    private fun field(label: String, text: String) = compose.onNodeWithText(label).performScrollTo().performTextInput(text)

    private fun tapIcon(name: String) = compose.onNodeWithContentDescription(name).performClick()

    @Test
    fun wholeJourney() {
        put("one", "A1", "Forest", red)
        put("one", "A2", "Old shot", null)
        eagle.items = listOf(demoItem("A1", name = "Forest"), demoItem("A2", name = "Old shot"))
        // The thumbnail of A2 stays stuck on the former host until the test ends.
        val asked = CountDownLatch(1)
        val release = CountDownLatch(1)
        share.stream = {
            asked.countDown()
            release.await(20, TimeUnit.SECONDS)
            red.inputStream()
        }
        compose.setContent { EagletApp(session, galleries.exports, newGallery = galleries::create) }

        waitText("Connect to Eagle")
        field("Computer IP address", "192.168.0.5")
        field("Eagle API token", "demo-token")
        field("Folder on the computer", """X:\Demo""")
        field("Network share name", "demo")
        field("SMB user", "demo-user")
        field("SMB password", "demo-pass")
        compose.onNodeWithText("Check connection").performScrollTo().performClick()
        waitText("one · 2 items")
        assertTrue(asked.await(5, TimeUnit.SECONDS))

        tapIcon("Search")
        compose.onNodeWithText("Name or tag").performTextInput("FOREST")
        waitText("one · 1 item")
        compose.onNodeWithContentDescription("Forest.png").performClick()
        waitText("1 of 1")
        tapIcon("Back to gallery")
        waitText("one · 1 item")
        tapIcon("Close search")
        waitText("one · 2 items")

        eagle.failure = EagleFailure.TIMEOUT
        runBlocking { session.retry() }
        waitText("Connection lost")
        compose.onNodeWithContentDescription("Forest.png").assertIsDisplayed()
        eagle.failure = null
        compose.onNode(hasText("Try again") and hasClickAction()).performClick()
        waitUntil { compose.onAllNodesWithText("Connection lost", substring = true).fetchSemanticsNodes().isEmpty() }

        put("two", "A2", "New shot", green)
        eagle.items = listOf(demoItem("A2", name = "New shot"))
        eagle.path = """X:\Demo\two.library"""
        runBlocking { session.retry() }
        waitText("two · 1 item")
        // The former host's reply comes when the same A2 of another library is already on screen.
        release.countDown()
        waitUntil { colorOf("New shot.png") != null }
        Thread.sleep(500)
        compose.waitForIdle()
        assertEquals("green", colorOf("New shot.png"))
        compose.onNodeWithContentDescription("Old shot.png").assertDoesNotExist()
        compose.onNodeWithContentDescription("Forest.png").assertDoesNotExist()
        assertEquals(0, eagle.writes.size)
    }

    private fun colorOf(tile: String): String? {
        if (compose.onAllNodesWithContentDescription(tile).fetchSemanticsNodes().isEmpty()) return null
        val image = compose.onNodeWithContentDescription(tile).captureToImage().asAndroidBitmap()
        val pixel = image.getPixel(image.width / 2, image.height / 2)
        val (r, g) = (pixel shr 16 and 0xFF) to (pixel shr 8 and 0xFF)
        return if (g > 120 && r < 80) "green" else if (r > 150 && g < 60) "red" else null
    }
}
