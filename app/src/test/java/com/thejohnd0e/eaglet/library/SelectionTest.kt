package com.thejohnd0e.eaglet.library

import com.thejohnd0e.eaglet.eagle.Item
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class SelectionTest {
    private val tree = listOf(demoFolder("parent", false, demoFolder("child", false, demoFolder("deep"))), demoFolder("other"))

    private fun item(
        id: String, name: String = id, ext: String = "png", size: Long? = 1, added: Long? = 1,
        tags: List<String> = emptyList(), folders: List<String> = emptyList(),
    ) = Item(id, name, ext, size, 99, null, null, added, null, null, folders, tags, false)

    private fun ids(items: List<Item>, query: Selection) = select(items, tree, query).map { it.id }

    @Test
    fun mixed() {
        val items = listOf(item("A", "Épicéa"), item("B", "tree", tags = listOf("épicéa")), item("C", "pine"))
        fun idsFor(text: String) = ids(items, Selection(text = text))
        assertEquals(listOf("A", "B"), idsFor("ÉPICÉA"))
        assertEquals(listOf("A", "B"), idsFor("  cé "))
        assertEquals(listOf("A", "B", "C"), idsFor("  "))
        assertEquals(emptyList<String>(), idsFor("palm"))
    }

    @Test
    fun decomposedNamesFromMacAreFound() {
        assertEquals(listOf("A"), ids(listOf(item("A", "Cafe\u0301")), Selection(text = "café")))
    }

    @Test
    fun foldersIncludeChildrenOnce() {
        val items = listOf(
            item("A", folders = listOf("parent", "deep")), item("B", folders = listOf("child")),
            item("C", folders = listOf("other")), item("D"),
        )
        assertEquals(listOf("A", "B"), ids(items, Selection(folderId = "parent")))
        assertEquals(listOf("A"), ids(items, Selection(folderId = "deep")))
        assertEquals(listOf("A", "B", "C", "D"), ids(items + items, Selection()))
        assertEquals(emptyList<String>(), ids(items, Selection(folderId = "gone")))
        assertNull(Selection(folderId = "gone").within(tree).folderId)
        assertEquals("deep", Selection(folderId = "deep").within(tree).folderId)
    }

    @Test
    fun movedFileLeavesWhatIsShown() {
        val tree = listOf(demoFolder("top", false, demoFolder("deep")), demoFolder("side"))
        assertEquals(emptySet<String>(), Selection().leaving(tree))
        assertEquals(emptySet<String>(), Selection(unsorted = Unsorted.NO_FOLDER).leaving(tree))
        assertEquals(emptySet<String>(), Selection(folderId = "gone").leaving(tree))
        assertEquals(setOf("top"), Selection(folderId = "top", subfolders = false).leaving(tree))
        assertEquals(setOf("top", "deep"), Selection(folderId = "top", subfolders = true).leaving(tree))
    }

    @Test
    fun filtersCombine() {
        val items = listOf(
            item("A", ext = "JPG", tags = listOf("Sea")), item("B", ext = "png", tags = listOf("sea", "forest")),
            item("C", ext = "gif", tags = listOf("forest")), item("D", ext = "jpg"),
        )
        assertEquals(listOf("A", "D"), ids(items, Selection(extensions = setOf("jpg"))))
        assertEquals(listOf("A", "B", "D"), ids(items, Selection(extensions = setOf("jpg", "PNG"))))
        assertEquals(listOf("A", "B", "C"), ids(items, Selection(tags = setOf("sea", "forest"))))
        assertEquals(listOf("A"), ids(items, Selection(extensions = setOf("jpg"), tags = setOf("sea", "forest"))))
        assertEquals(emptyList<String>(), ids(items, Selection(text = "A", extensions = setOf("gif"))))
    }

    @Test
    fun sortingPutsUnknownLastAndBreaksTiesById() {
        val items = listOf(item("D", added = 5), item("B", added = null), item("C", added = 7), item("A", added = 5), item("E", added = null))
        assertEquals(listOf("C", "A", "D", "B", "E"), ids(items, Selection()))
        assertEquals(listOf("A", "D", "C", "B", "E"), ids(items, Selection(descending = false)))
        val sizes = listOf(item("A", size = null), item("B", size = 3), item("C", size = 10))
        assertEquals(listOf("C", "B", "A"), ids(sizes, Selection(sort = SortKey.SIZE)))
        assertEquals(listOf("B", "C", "A"), ids(sizes, Selection(sort = SortKey.SIZE, descending = false)))
    }

    /** Cyrillic on purpose: its alphabetical order differs from the order of character codes. */
    @Test
    fun namesFollowTheAlphabet() {
        val items = listOf(item("1", "яблоко"), item("2", "Ёж"), item("3", "ель"), item("4", "Жук"), item("5", "apple"), item("6", "ЯБЛОКО"))
        val names = Selection(sort = SortKey.NAME, descending = false)
        val order = ids(items, names)
        assertEquals(listOf("2", "3"), order.filter { it in setOf("2", "3") }.sorted())
        assertEquals(order.indexOf("4"), maxOf(order.indexOf("2"), order.indexOf("3")) + 1)
        assertEquals(order.indexOf("1") + 1, order.indexOf("6"))
        assertEquals("1", ids(items, names.copy(descending = true)).first { it == "1" || it == "6" })
    }

    @Test
    fun largeSelectionStaysFast() {
        val items = List(30_000) { item("I$it", "File ${it * 7919 % 30_000}", added = it.toLong(), tags = listOf("tag ${it % 50}")) }
        val start = System.nanoTime()
        SortKey.entries.forEach { assertEquals(30_000, select(items, tree, Selection(sort = it)).size) }
        assertEquals(600, select(items, tree, Selection(tags = setOf("tag 7"))).size)
        val elapsed = (System.nanoTime() - start) / 1_000_000
        assertFalse("the selections took $elapsed ms", elapsed > 5_000)
    }

    @Test
    fun countsAndFacets() {
        val items = listOf(
            item("A", ext = "PNG", tags = listOf("Sea", "sea"), folders = listOf("parent", "deep")),
            item("B", tags = listOf("sea", "forest"), folders = listOf("child")), item("C", ext = "gif"),
        )
        assertEquals(mapOf("parent" to 2, "child" to 2, "deep" to 1), folderCounts(items, tree))
        assertEquals(Facets(listOf(Facet("png", 2), Facet("gif", 1)), listOf(Facet("Sea", 2), Facet("forest", 1))), facets(items))
    }

    @Test
    fun lostPositionMovesToTheNearest() {
        val items = listOf(item("A"), item("B"), item("C"))
        assertEquals(1, Position(itemId = "B", index = 9).indexIn(items))
        assertEquals(2, Position(itemId = "gone", index = 9).indexIn(items))
        assertEquals(1, Position(itemId = "gone", index = 1).indexIn(items))
        assertNull(Position(itemId = "A").indexIn(emptyList()))
    }

    /** The rules are taken from Eagle 4.0.0 itself. */
    @Test
    fun everyEagleOrder() {
        val a = item("A", "Shot 10", ext = "png", size = 1, added = 50).copy(mtime = 5, btime = 9, width = 10, height = 10, star = 3)
        val b = item("B", "shot 2", ext = "gif", size = 3, added = 40).copy(mtime = 0, btime = null, width = 30, height = 1, duration = 7.5)
        val c = item("C", "Shot 02 b", ext = "JPG", size = 2, added = 1).copy(mtime = 8, btime = 3, star = 5, duration = 60.0)
        val items = listOf(a, b, c)
        fun order(key: SortKey, descending: Boolean = key.naturallyDescending) = ids(items, Selection(sort = key, descending = descending)).joinToString("")
        // Without a file date the date added is used.
        assertEquals("BCA", order(SortKey.MODIFIED))
        assertEquals("BAC", order(SortKey.CREATED))
        assertEquals("ABC", order(SortKey.ADDED))
        // Numbers in names are compared as numbers.
        assertEquals("BCA", order(SortKey.NAME))
        assertEquals("ACB", order(SortKey.NAME, true))
        assertEquals("BCA", order(SortKey.EXTENSION))
        assertEquals("BCA", order(SortKey.SIZE))
        // The area; it is unknown for C.
        assertEquals("ABC", order(SortKey.DIMENSIONS))
        assertEquals("BAC", order(SortKey.DIMENSIONS, false))
        assertEquals("CAB", order(SortKey.RATING))
        assertEquals("CBA", order(SortKey.DURATION))
    }

    @Test
    fun randomOrderIsStableUntilReshuffled() {
        val items = List(200) { item("I$it") }
        val first = ids(items, Selection(sort = SortKey.RANDOM, seed = 1))
        assertEquals(first, ids(items.reversed(), Selection(sort = SortKey.RANDOM, seed = 1)))
        assertEquals(first.filter { it != "I7" }, ids(items.filter { it.id != "I7" }, Selection(sort = SortKey.RANDOM, seed = 1)))
        assertFalse(first == ids(items, Selection(sort = SortKey.RANDOM, seed = 2)))
        assertFalse(first == items.map { it.id })
    }

    @Test
    fun subfoldersCanBeLeftOut() {
        val items = listOf(item("A", folders = listOf("parent")), item("B", folders = listOf("child")), item("C", folders = listOf("deep")))
        assertEquals(3, ids(items, Selection(folderId = "parent")).size)
        assertEquals(listOf("A"), ids(items, Selection(folderId = "parent", subfolders = false)))
    }

    @Test
    fun unsortedSections() {
        val items = listOf(item("A", folders = listOf("parent")), item("B", tags = listOf("forest")), item("C"))
        assertEquals(listOf("B", "C"), ids(items, Selection(unsorted = Unsorted.NO_FOLDER)))
        assertEquals(listOf("A", "C"), ids(items, Selection(unsorted = Unsorted.NO_TAGS)))
        assertEquals(listOf("C"), ids(items, Selection(unsorted = Unsorted.NO_TAGS, text = "c")))
    }
}
