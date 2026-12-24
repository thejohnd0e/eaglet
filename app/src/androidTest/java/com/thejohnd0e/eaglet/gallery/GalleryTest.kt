package com.thejohnd0e.eaglet.gallery

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import com.thejohnd0e.eaglet.connection.SavedConnection
import com.thejohnd0e.eaglet.eagle.EagleFailure
import com.thejohnd0e.eaglet.library.CatalogPhase
import com.thejohnd0e.eaglet.library.ConnectionState
import com.thejohnd0e.eaglet.library.FakeEagle
import com.thejohnd0e.eaglet.library.LibrarySession
import com.thejohnd0e.eaglet.library.MemoryStore
import com.thejohnd0e.eaglet.library.StubShare
import com.thejohnd0e.eaglet.library.Unsorted
import com.thejohnd0e.eaglet.library.ViewOptions
import com.thejohnd0e.eaglet.library.demoCredentials
import com.thejohnd0e.eaglet.library.demoFolder
import com.thejohnd0e.eaglet.library.demoItem
import com.thejohnd0e.eaglet.library.demoProfile
import com.thejohnd0e.eaglet.ui.EagletApp
import com.thejohnd0e.eaglet.ui.EagletTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class GalleryTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val eagle = FakeEagle()
    private val session = LibrarySession(
        MemoryStore(SavedConnection(demoProfile, demoCredentials)), { _, _ -> eagle }, { _, _ -> StubShare() },
    )
    private val galleries = Galleries(session)
    private val opened = mutableListOf<String>()
    private lateinit var vm: GalleryViewModel

    @After
    fun cleanUp() = galleries.delete()

    private fun launchApp() = compose.setContent { EagletApp(session, galleries.exports) { galleries.create().also { vm = it } } }

    /** Only the gallery: [widthDp] and [fontScale] stand in for the device. */
    private fun launchScreen(widthDp: () -> Float? = { null }, fontScale: Float = 1f) {
        runBlocking { session.start() }
        compose.runOnUiThread { vm = galleries.create() }
        val current = mutableStateOf(vm)
        restart = { compose.runOnUiThread { vm = galleries.create(); current.value = vm } }
        compose.setContent {
            val real = LocalDensity.current
            val pixels = LocalWindowInfo.current.containerSize.width
            val density = widthDp()?.let { pixels / it } ?: real.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                EagletTheme { GalleryScreen(current.value, { opened += it }, {}, {}) }
            }
        }
        waitLoaded()
    }

    private lateinit var restart: () -> Unit

    private fun waitLoaded() = waitUntil { vm.ui.value.phase != CatalogPhase.LOADING }

    private fun waitUntil(condition: () -> Boolean) {
        compose.waitUntil(5_000, condition)
        compose.waitForIdle()
    }

    private fun waitText(text: String) {
        waitUntil { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text, substring = true).assertIsDisplayed()
    }

    private fun tap(text: String) = compose.onNodeWithText(text).performClick()

    /** A sidebar row: the same name may also be in the title. */
    private fun side(text: String) = compose.onNode(hasText(text) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))

    private fun sidebar() {
        tapIcon("Show sidebar")
        compose.waitForIdle()
    }

    private fun tapIcon(description: String) = compose.onNodeWithContentDescription(description).performClick()

    private fun menu(button: String, option: String) {
        compose.onNodeWithContentDescription(button, substring = true).performClick()
        compose.onNode(hasText(option) and hasAnyAncestor(isPopup())).performClick()
        compose.waitForIdle()
    }

    private fun back() {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()
    }

    private fun shown() = vm.ui.value.items.map { it.id }

    private fun firstVisible() = vm.ui.value.items[vm.grid.firstVisibleItemIndex].id

    private fun many(count: Int) = List(count) { demoItem("I$it").copy(modificationTime = (count - it).toLong()) }

    @Test
    fun folderSearchAndReset() {
        eagle.folders = listOf(demoFolder("p", false, demoFolder("c")), demoFolder("o"))
        eagle.items = listOf(
            demoItem("A", "p").copy(tags = listOf("forest")), demoItem("B", "c").copy(tags = listOf("sea")),
            demoItem("C", "o").copy(tags = listOf("forest")),
        )
        launchScreen()
        waitText("one · 3 items")
        sidebar()
        side("Folder p").performClick()
        waitUntil { shown() == listOf("A") } // files of a subfolder are not mixed in, as in Eagle
        side("Folder c").performClick()
        waitText("one · 1 item")
        assertEquals(listOf("B"), shown())
        tapIcon("Filter")
        waitUntil { compose.onAllNodesWithText("forest").fetchSemanticsNodes().isNotEmpty() }
        tap("forest")
        waitUntil { shown().isEmpty() }
        back()
        waitText("Nothing Found")
        compose.onNodeWithContentDescription("Filter: 1").assertIsDisplayed()
        tap("Clear filters")
        waitUntil { shown() == listOf("B") }
        waitText("one · 1 item")
        back()
        waitText("one · 3 items")
    }

    @Test
    fun searchAndSort() {
        eagle.items = listOf(
            demoItem("A", name = "Épicéa").copy(modificationTime = 1, size = 5),
            demoItem("B", name = "Pine").copy(modificationTime = 3, size = 1, tags = listOf("épicéa")),
            demoItem("C", name = "Birch").copy(modificationTime = 2, size = 9),
        )
        launchScreen()
        assertEquals(listOf("B", "C", "A"), shown())
        compose.onNodeWithContentDescription("Sort by", substring = true).performClick()
        waitText("Sort by")
        tap("Date Added")
        compose.onNode(hasText("File Size") and hasAnyAncestor(isPopup())).performClick()
        waitUntil { shown() == listOf("C", "A", "B") }
        tapIcon("Low→High")
        waitUntil { shown() == listOf("B", "A", "C") }
        tapIcon("High→Low")
        waitUntil { shown() == listOf("C", "A", "B") }
        back()
        tapIcon("Search")
        compose.onNodeWithText("Name or tag").performTextInput("ÉPIC")
        waitUntil { shown() == listOf("A", "B") }
        tapIcon("Close search")
        waitUntil { shown().size == 3 }
        compose.onNodeWithContentDescription("Épicéa.png").performClick()
        assertEquals(listOf("A"), opened)
    }

    /** A folder with subfolders shows its files and expands; the sidebar stays, so one can go deeper. */
    @Test
    fun parentFolderExpandsAndStays() {
        eagle.folders = listOf(demoFolder("p", false, demoFolder("m", false, demoFolder("c"))), demoFolder("o"))
        eagle.items = listOf(demoItem("A", "p"), demoItem("B", "c"), demoItem("C", "o"))
        launchScreen()
        sidebar()
        side("Folder m").assertDoesNotExist()
        side("Folder p").performClick()
        waitUntil { shown() == listOf("A") }
        side("Folder m").performClick()
        side("Folder c").assertIsDisplayed()
        // The arrow only collapses, the section stays.
        tapIcon("Collapse Folder p")
        side("Folder m").assertDoesNotExist()
        assertEquals("m", vm.ui.value.selection.folderId)
        tapIcon("Expand Folder p")
        side("Folder c").performClick()
        waitUntil { shown() == listOf("B") }
        side("Folder c").assertDoesNotExist()
        sidebar()
        side("Folder c").assertIsDisplayed()
        // Back first closes the sidebar, then returns to all files.
        back()
        side("Folder c").assertDoesNotExist()
        assertEquals("c", vm.ui.value.selection.folderId)
        back()
        waitUntil { shown().size == 3 }
    }

    /** On a tablet the sidebar is beside the files, as in Eagle; it can be hidden, and that is remembered. */
    @Test
    fun wideScreenKeepsTheSidebar() {
        eagle.folders = listOf(demoFolder("o"))
        eagle.items = listOf(demoItem("A", "o"), demoItem("B"))
        launchScreen({ 900f })
        side("Folder o").performClick()
        waitUntil { shown() == listOf("A") }
        side("Folder o").assertIsDisplayed()
        tapIcon("Hide sidebar")
        side("Folder o").assertDoesNotExist()
        waitUntil { runBlocking { galleries.positions.view() }.showsSidebar.not() }
        restart()
        waitLoaded()
        waitUntil { compose.onAllNodesWithContentDescription("Show sidebar").fetchSemanticsNodes().isNotEmpty() }
        tapIcon("Show sidebar")
        side("Folder o").assertIsDisplayed()
    }

    private fun drag(x: Float) {
        compose.onRoot().performTouchInput { swipe(Offset(width * x, height * 0.7f), Offset(width * x, height * 0.4f)) }
        compose.waitForIdle()
    }

    /** Auto-hide: the sidebar is over the files and leaves on scrolling, and the rows under the finger do not move. */
    @Test
    fun sidebarHidesWhenFilesAreScrolled() {
        eagle.folders = List(90) { demoFolder("f$it") }
        eagle.items = many(300).map { it.copy(folders = listOf("f0")) }
        launchScreen({ 900f })
        drag(0.7f)
        side("All").assertIsDisplayed() // docked until it is switched on
        compose.onNodeWithContentDescription("Sort by", substring = true).performClick()
        tap("Auto-hide sidebar")
        back()
        side("All").assertIsDisplayed()
        // The folder list and choosing a folder do not hide the sidebar.
        side("Folder f0").performClick()
        waitUntil { vm.ui.value.selection.folderId == "f0" }
        drag(0.1f)
        assertTrue(compose.runOnIdle { vm.folders.firstVisibleItemIndex } > 0)
        compose.onNodeWithContentDescription("Hide sidebar").assertIsDisplayed() // does not scroll away with the list
        assertTrue(vm.ui.value.view.showsSidebar)
        val width = compose.runOnIdle { vm.grid.layoutInfo.viewportSize.width }
        val before = compose.runOnIdle { vm.grid.firstVisibleItemIndex }
        drag(0.7f)
        side("Folder f30").assertDoesNotExist()
        assertTrue(compose.runOnIdle { vm.grid.firstVisibleItemIndex } > before)
        assertEquals(width, compose.runOnIdle { vm.grid.layoutInfo.viewportSize.width })
        // The button brings it back; Back first hides the sidebar and only then leaves the folder.
        sidebar()
        assertTrue(vm.ui.value.view.showsSidebar)
        back()
        assertEquals(false, vm.ui.value.view.showsSidebar)
        assertEquals("f0", vm.ui.value.selection.folderId)
        // A tap on a file opens it and hides the sidebar.
        sidebar()
        val file = compose.runOnIdle {
            val grid = vm.grid.layoutInfo
            vm.ui.value.items[grid.visibleItemsInfo.first { it.offset.x > width / 2 && it.offset.y > grid.viewportSize.height / 3 }.index]
        }
        compose.onNodeWithContentDescription("${file.name}.png").performClick()
        compose.waitForIdle()
        assertEquals(listOf(file.id), opened)
        assertEquals(false, vm.ui.value.view.showsSidebar)
        waitUntil { runBlocking { galleries.positions.view() }.hidesSidebar }
    }

    /** The refresh circle is visible while the catalogue is really being read; it does not vanish at once. */
    @Test
    fun refreshLastsUntilTheCatalogueIsRead() {
        eagle.items = List(3) { demoItem("I$it") }
        launchScreen()
        eagle.items += demoItem("N")
        val gate = CompletableDeferred<Unit>()
        eagle.beforeReply = { if (eagle.pageRequests.size > 1) gate.await() }
        val asked = eagle.pageRequests.size
        compose.onNodeWithContentDescription("File I0.png").performTouchInput { swipeDown(startY = 0f, endY = 1500f) }
        waitUntil { eagle.pageRequests.size > asked }
        Thread.sleep(500)
        assertTrue(vm.ui.value.isRefreshing)
        assertEquals(3, shown().size)
        // A second pull does not start reading anew.
        vm.refresh()
        gate.complete(Unit)
        waitUntil { shown().size == 4 && !vm.ui.value.isRefreshing }
        assertEquals(asked + 1, eagle.pageRequests.size)
    }

    /** Files added and deleted on the PC appear and disappear without a manual refresh. */
    @Test
    fun changesOnThePcArriveByThemselves() {
        eagle.folders = listOf(demoFolder("closed", true))
        eagle.items = List(3) { demoItem("I$it") } + demoItem("H", "closed")
        runBlocking { session.start() }
        compose.setContent { EagletApp(session, galleries.exports) { galleries.create(checkMs = 300).also { vm = it } } }
        waitText("one · 3 items")
        eagle.items += demoItem("N")
        waitText("one · 4 items")
        eagle.items = eagle.items.filter { it.id != "I0" && it.id != "I1" }
        waitText("one · 2 items")
        // Without changes the whole catalogue is not read again.
        Thread.sleep(1_000)
        val walks = eagle.pageRequests.toList().count { it.second > 1 }
        Thread.sleep(1_500)
        assertEquals(walks, eagle.pageRequests.toList().count { it.second > 1 })
        assertEquals(3, walks)
    }

    @Test
    fun unsortedSections() {
        eagle.folders = listOf(demoFolder("p"), demoFolder("closed", true))
        eagle.items = listOf(
            demoItem("A", "p").copy(tags = listOf("forest")), demoItem("B").copy(tags = listOf("forest")), demoItem("C", "p"),
            demoItem("D"), demoItem("H", "closed"),
        )
        launchScreen()
        sidebar()
        assertEquals(mapOf(Unsorted.NO_FOLDER to 2, Unsorted.NO_TAGS to 2), vm.ui.value.unsortedCounts)
        side("Uncategorized").performClick()
        waitUntil { shown().toSet() == setOf("B", "D") }
        waitText("Uncategorized")
        waitUntil { runBlocking { galleries.positions.position(vm.ui.value.ref!!.key) }?.unsorted == Unsorted.NO_FOLDER }
        restart()
        waitUntil { shown().toSet() == setOf("B", "D") }
        sidebar()
        side("Untagged").performClick()
        waitUntil { shown().toSet() == setOf("C", "D") }
        back()
        waitUntil { shown().size == 4 }
        waitText("All")
    }

    @Test
    fun captionsAndSubfolders() {
        eagle.folders = listOf(demoFolder("p", false, demoFolder("c")))
        eagle.items = listOf(
            demoItem("A", "p", name = "Forest").copy(width = 640, height = 480, size = 2048, annotation = "\nSummer", star = 4),
            demoItem("B", "c", name = "Meadow"),
        )
        launchScreen()
        // The initial view is Eagle's: name, dimensions and note, without the files of subfolders.
        waitText("Forest.png")
        waitText("640 × 480")
        waitText("Summer")
        compose.runOnIdle { vm.selectFolder("p") }
        waitUntil { shown() == listOf("A") }
        fun open() {
            compose.onNodeWithContentDescription("Sort by", substring = true).performClick()
            waitText("Show Name")
        }
        fun option(text: String) = compose.onNodeWithText(text).performScrollTo().performClick()
        open()
        option("Show extension")
        option("Dimensions")
        compose.onNode(hasText("Rating") and hasAnyAncestor(isPopup())).performClick()
        compose.waitForIdle()
        option("Show subfolder contents")
        back()
        waitUntil { shown().toSet() == setOf("A", "B") }
        waitText("★★★★")
        assertEquals(0, compose.onAllNodesWithText("Forest.png").fetchSemanticsNodes().size)
        open()
        option("Show Name")
        option("Show item info")
        option("Show annotation")
        back()
        waitUntil { compose.onAllNodesWithText("★★★★").fetchSemanticsNodes().isEmpty() }
        assertEquals(0, compose.onAllNodesWithText("Summer").fetchSemanticsNodes().size)
        // The view is remembered after a restart too.
        restart()
        waitLoaded()
        waitUntil { shown().toSet() == setOf("A", "B") }
        assertEquals(0, compose.onAllNodesWithText("Summer").fetchSemanticsNodes().size)
    }

    /** The list was at its start: new files are visible after a restart, not hidden above the screen. */
    @Test
    fun newFilesShowAfterRestartAtTheTop() {
        fun files(range: IntRange) = range.map { demoItem("I$it").copy(modificationTime = it.toLong()) }
        eagle.items = files(1..60)
        launchScreen()
        val key = vm.ui.value.ref!!.key
        waitUntil { runBlocking { galleries.positions.position(key) }?.itemId == "I60" }
        eagle.items = files(1..80)
        restart()
        waitUntil { shown().size == 80 }
        compose.onNodeWithContentDescription("File I80.png").assertIsDisplayed()
    }

    /** Compose kept rows by their former numbers and made thousands of tiles after a resize, until memory ran out. */
    @Test
    fun resizeDeepInTheListMakesOnlyNearbyTiles() {
        val items = List(74_600) { demoItem("I$it").copy(width = 400 + it * 137 % 1500, height = 600) }
        val state = justifiedState()
        var view by mutableStateOf(ViewOptions())
        val made = mutableSetOf<String>()
        compose.setContent {
            JustifiedGrid(items, state, view) { item, size ->
                made += item.id
                check(made.size < 500) { "too many tiles" }
                Box(Modifier.fillMaxWidth().height(with(LocalDensity.current) { size.height.toDp() }))
            }
        }
        for (at in listOf(3_000, 60_000)) {
            compose.runOnIdle { runBlocking { state.scrollToItem(at) } }
            compose.waitForIdle()
            for (size in listOf(0.1f, 0.5f)) {
                made.clear()
                compose.runOnIdle { view = view.copy(size = size) }
                compose.waitForIdle()
                assertTrue("${made.size}", made.size in 1..60)
                assertTrue(state.layoutInfo.visibleItemsInfo.any { it.index == at })
            }
        }
    }

    /** Rotation and resizing do not lead away from the place being viewed. */
    @Test
    fun rotationAndSizeKeepThePlace() {
        eagle.items = many(600).mapIndexed { index, item -> item.copy(width = 400 + index * 37 % 900, height = 600) }
        var width by mutableFloatStateOf(420f)
        launchScreen({ width })
        fun firstRow() = vm.grid.layoutInfo.visibleItemsInfo.let { all -> all.filter { it.offset.y == all.first().offset.y } }
        fun assertRow(place: String) = compose.runOnIdle { assertTrue(firstRow().any { vm.ui.value.items[it.index].id == place }) }
        compose.runOnIdle { runBlocking { vm.grid.scrollToItem(300) } }
        val place = compose.runOnIdle { firstVisible() }
        compose.runOnIdle { width = 900f }
        compose.waitForIdle()
        assertRow(place)
        val before = compose.runOnIdle { firstRow().size }
        repeat(20) {
            compose.runOnIdle { vm.view(vm.ui.value.view.copy(size = it / 20f)) }
            compose.waitForIdle()
        }
        assertRow(place)
        tapIcon("Larger thumbnails")
        assertTrue(compose.runOnIdle { firstRow().size } < before)
        compose.runOnIdle { width = 420f }
        compose.waitForIdle()
        assertRow(place)
    }

    @Test
    fun coldStartReturnsToThePlace() {
        eagle.items = many(900)
        launchScreen()
        compose.runOnIdle { runBlocking { vm.grid.scrollToItem(600) } }
        compose.waitForIdle()
        val place = firstVisible()
        val key = vm.ui.value.ref!!.key
        waitUntil { runBlocking { galleries.positions.position(key)?.itemId == place } }
        restart()
        waitLoaded()
        assertEquals(place, firstVisible())
        // The item is gone: stop near the former place.
        val index = vm.grid.firstVisibleItemIndex
        eagle.items = eagle.items.filter { it.id != place }
        restart()
        waitLoaded()
        assertTrue(vm.grid.firstVisibleItemIndex in index - 4..index)
    }

    @Test
    fun missingFolderOpensAllFiles() {
        eagle.folders = listOf(demoFolder("p"))
        eagle.items = listOf(demoItem("A", "p"), demoItem("B"))
        launchScreen()
        compose.runOnIdle { vm.selectFolder("p") }
        waitUntil { shown() == listOf("A") }
        val key = vm.ui.value.ref!!.key
        waitUntil { runBlocking { galleries.positions.position(key)?.folderId == "p" } }
        eagle.folders = emptyList()
        eagle.items = listOf(demoItem("B"))
        runBlocking { session.retry() }
        restart()
        waitLoaded()
        waitUntil { shown() == listOf("B") }
        compose.onNodeWithText("All").assertIsDisplayed()
    }

    @Test
    fun emptyStatesDiffer() {
        eagle.folders = listOf(demoFolder("p"))
        eagle.items = listOf(demoItem("A"))
        launchScreen()
        compose.runOnIdle { vm.selectFolder("p") }
        waitText("The folder is empty")
        back()
        waitUntil { shown() == listOf("A") }
        eagle.items = emptyList()
        menu("More", "Refresh")
        waitText("The library has no files yet")
    }

    /** New pages are inserted above and below: the top stays the top, a scrolled place stays in place. */
    @Test
    fun laterPagesDoNotMoveTheGrid() {
        val all = many(1300).sortedBy { it.id.hashCode() }
        eagle.items = all
        val gates = List(3) { CompletableDeferred<Unit>() }
        eagle.beforeReply = { eagle.pageRequests.lastOrNull()?.let { (offset, _) -> gates[listOf(0, 200, 1200).indexOf(offset)].await() } }
        runBlocking { session.start() }
        compose.runOnUiThread { vm = galleries.create() }
        compose.setContent { EagletTheme { GalleryScreen(vm, {}, {}, {}) } }
        waitText("Loading…")
        gates[0].complete(Unit)
        waitText("Loading… 200 items")
        assertEquals(0, vm.grid.firstVisibleItemIndex)
        gates[1].complete(Unit)
        waitText("Loading… 1,200 items")
        assertEquals(0, vm.grid.firstVisibleItemIndex)
        compose.runOnIdle { runBlocking { vm.grid.scrollToItem(700) } }
        val place = firstVisible()
        gates[2].complete(Unit)
        waitText("one · 1,300 items")
        val row = vm.grid.layoutInfo.visibleItemsInfo.take(6).map { vm.ui.value.items[it.index].id }
        assertTrue(place in row)
    }

    @Test
    fun lostConnectionKeepsTheGridWithAWarning() {
        launchScreen()
        eagle.failure = EagleFailure.TIMEOUT
        menu("More", "Refresh")
        waitText("Connection lost")
        compose.onNodeWithContentDescription("File A1.png").assertIsDisplayed()
        eagle.failure = null
        eagle.items = listOf(demoItem("A1"), demoItem("A2"))
        tap("Try again")
        waitUntil { shown().size == 2 }
        assertEquals(0, compose.onAllNodesWithText("Connection lost", substring = true).fetchSemanticsNodes().size)
    }

    @Test
    fun protectedMaterialIsNowhere() {
        eagle.folders = listOf(demoFolder("open"), demoFolder("closed", true, demoFolder("inner")))
        eagle.items = listOf(demoItem("A", "open"), demoItem("B", "open", "closed"), demoItem("C", "inner").copy(tags = listOf("mystery")))
        launchScreen()
        waitText("one · 1 item")
        assertEquals(listOf("A"), vm.ui.value.all.map { it.id })
        sidebar()
        compose.onNodeWithText("Folder open").assertIsDisplayed()
        listOf("Folder closed", "Folder inner", "2", "3").forEach {
            assertEquals(it, 0, compose.onAllNodesWithText(it).fetchSemanticsNodes().size)
        }
        side("All").performClick()
        tapIcon("Filter")
        waitText("No Tags")
    }

    @Test
    fun switchedLibraryReplacesEverything() {
        eagle.items = listOf(demoItem("A1").copy(tags = listOf("forest")))
        launchApp()
        waitText("one · 1 item")
        compose.runOnIdle { vm.toggleTag("forest") }
        waitUntil { vm.ui.value.selection.hasFilters }
        eagle.path = """X:\Demo\two.library"""
        eagle.items = listOf(demoItem("Z1"), demoItem("Z2"))
        runBlocking { session.retry() }
        waitText("two · 2 items")
        assertEquals(setOf("Z1", "Z2"), shown().toSet())
        assertEquals(false, vm.ui.value.selection.hasFilters)
    }

    @Test
    fun settingsCanBeCancelledAndForgetClears() {
        launchApp()
        waitText("one · 1 item")
        menu("More", "Preferences")
        // Without the trash there is nothing to ask about.
        assertEquals(0, compose.onAllNodesWithText("Move to Trash without asking").fetchSemanticsNodes().size)
        compose.onNodeWithText("Connection").performClick()
        waitText("Connect to Eagle")
        back()
        waitText("one · 1 item")
        assertNotNull(vm.ui.value.ref)
        menu("More", "Forget connection")
        compose.onNode(hasText("Forget connection") and hasAnyAncestor(isDialog())).performClick()
        waitText("Connect to Eagle")
        assertTrue(session.state.value is ConnectionState.Input)
        assertEquals(GalleryState(), vm.ui.value)
    }

    @Test
    fun largeFontAndLongNamesFit() {
        eagle.folders = listOf(demoFolder("p").copy(name = "A very long folder name ".repeat(6)))
        eagle.items = listOf(demoItem("A", "p", name = "A very long file name ".repeat(8)))
        launchScreen({ 360f }, fontScale = 2f)
        compose.runOnIdle { vm.selectFolder("p") }
        compose.waitForIdle()
        for (label in listOf("Search", "More", "Filter")) {
            val node = compose.onNodeWithContentDescription(label).assertIsDisplayed().fetchSemanticsNode()
            val dp = compose.activity.window.decorView.width / 360f
            val touch = node.touchBoundsInRoot
            assertTrue("$label: $touch", node.boundsInRoot.right / dp <= 360.5f && touch.width / dp >= 47.5f && touch.height / dp >= 47.5f)
        }
        compose.onNode(hasContentDescription("Sort by", substring = true)).assertIsDisplayed()
        compose.onNodeWithContentDescription("Show sidebar").assertIsDisplayed()
        compose.onNode(hasContentDescription("A very long file name", substring = true)).assertIsDisplayed()
    }

    @Test
    fun returnToBringsTheTileIntoView() {
        eagle.items = many(300)
        launchScreen()
        compose.runOnIdle { vm.returnTo("I1") }
        compose.waitForIdle()
        assertEquals(0, vm.grid.firstVisibleItemIndex)
        compose.runOnIdle { vm.returnTo("I200") }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("File I200.png").assertIsDisplayed()
    }
}
