package com.thejohnd0e.eaglet.library

import com.thejohnd0e.eaglet.eagle.Folder
import com.thejohnd0e.eaglet.eagle.Item
import java.text.CollationKey
import java.text.Collator
import java.text.Normalizer
import java.util.Locale
import kotlinx.serialization.Serializable

/** The same options as in Eagle except the manual order, which its API does not give. */
@Serializable
enum class SortKey { ADDED, MODIFIED, CREATED, NAME, EXTENSION, SIZE, DIMENSIONS, RATING, DURATION, RANDOM }

/** The direction one usually expects: titles from the start of the alphabet, the rest from new and large. */
val SortKey.naturallyDescending: Boolean get() = this != SortKey.NAME && this != SortKey.EXTENSION

/** Eagle's Uncategorized and Untagged sections. */
@Serializable
enum class Unsorted {
    NO_FOLDER, NO_TAGS;

    operator fun contains(item: Item): Boolean = when (this) {
        NO_FOLDER -> item.folders.isEmpty()
        NO_TAGS -> item.tags.isEmpty()
    }
}

data class Selection(
    /** `null` means All or the [unsorted] section. */
    val folderId: String? = null,
    val unsorted: Unsorted? = null,
    val text: String = "",
    /** Within a group any match is enough; between groups all are needed. */
    val tags: Set<String> = emptySet(),
    val extensions: Set<String> = emptySet(),
    val sort: SortKey = SortKey.ADDED,
    val descending: Boolean = true,
    /** Sets the random order: with the same number it does not change on refresh. */
    val seed: Int = 0,
    /** Whether a folder also shows the contents of its subfolders. */
    val subfolders: Boolean = true,
) {
    val hasFilters: Boolean get() = text.isNotBlank() || tags.isNotEmpty() || extensions.isNotEmpty()
}

/** A folder may disappear or become locked: the choice then goes back to All. */
fun Selection.within(tree: List<Folder>): Selection =
    if (folderId == null || findFolder(tree, folderId) != null) this else copy(folderId = null)

fun findFolder(tree: List<Folder>, id: String): Folder? =
    tree.firstNotNullOfOrNull { if (it.id == id) it else findFolder(it.children, id) }

/** The folders a file leaves when it is moved from here. Empty outside a folder: there it is only added to another one. */
fun Selection.leaving(tree: List<Folder>): Set<String> =
    folderId?.let { findFolder(tree, it) }?.let { if (subfolders) branch(it) else setOf(it.id) }.orEmpty()

/** A pure function without the network. [items] must already be filtered by visibility. */
fun select(items: List<Item>, tree: List<Folder>, query: Selection): List<Item> {
    val folders = query.folderId?.let { id -> findFolder(tree, id)?.let { if (query.subfolders) branch(it) else setOf(it.id) } ?: return emptyList() }
    val text = fold(query.text.trim())
    val tags = query.tags.mapTo(HashSet(), ::fold)
    val extensions = query.extensions.mapTo(HashSet(), ::fold)
    val found = items.asSequence()
        .distinctBy { it.id }
        .filter { folders == null || it.folders.any(folders::contains) }
        .filter { query.unsorted == null || it in query.unsorted }
        .filter { extensions.isEmpty() || fold(it.ext) in extensions }
        .filter { item -> tags.isEmpty() || item.tags.any { fold(it) in tags } }
        .filter { item -> text.isEmpty() || text in fold(item.name) || item.tags.any { text in fold(it) } }
        .toList()
    return when (query.sort) {
        SortKey.ADDED -> found.sortedBy(query.descending) { it.addedAt }
        // As in Eagle: when the file has no date, the date it was added is used.
        SortKey.MODIFIED -> found.sortedBy(query.descending) { it.mtime?.takeIf { time -> time > 0 } ?: it.addedAt }
        SortKey.CREATED -> found.sortedBy(query.descending) { it.btime?.takeIf { time -> time > 0 } ?: it.addedAt }
        SortKey.SIZE -> found.sortedBy(query.descending) { it.size }
        SortKey.DIMENSIONS -> found.sortedBy(query.descending) { if (it.width == null || it.height == null) null else it.width.toLong() * it.height }
        SortKey.RATING -> found.sortedBy(query.descending) { it.star ?: 0 }
        SortKey.DURATION -> found.sortedBy(query.descending) { it.duration }
        SortKey.NAME -> found.sortedByText(query.descending) { it.name }
        SortKey.EXTENSION -> found.sortedByText(query.descending) { it.ext }
        SortKey.RANDOM -> found.shuffledBy(query.seed)
    }
}

private fun List<Item>.sortedByText(descending: Boolean, text: (Item) -> String): List<Item> {
    // Russian rules: Cyrillic names in alphabetical order, Latin ones as usual.
    val collator = Collator.getInstance(Locale.forLanguageTag("ru")).apply { strength = Collator.SECONDARY }
    val known = HashMap<String, CollationKey>()
    val keys = associate { it.id to known.getOrPut(text(it)) { collator.getCollationKey(naturalOrder(text(it))) } }
    return sortedBy<CollationKey>(descending) { keys[it.id] }
}

private val digits = Regex("[0-9]+")

/** "Shot 2" before "Shot 10": the count of its digits is put before each number. */
private fun naturalOrder(text: String): String = digits.replace(text) {
    val number = it.value.trimStart('0').ifEmpty { "0" }
    number.length.toString().padStart(3, '0') + number
}

/** The place depends only on the ID and [seed], so a new catalogue page does not shuffle the rest. */
private fun List<Item>.shuffledBy(seed: Int): List<Item> {
    fun mix(id: String): Int {
        var hash = id.hashCode() * 31 + seed
        hash = (hash xor (hash ushr 16)) * 0x45d9f3b
        hash = (hash xor (hash ushr 16)) * 0x45d9f3b
        return hash xor (hash ushr 16)
    }
    val places = associate { it.id to mix(it.id) }
    return sortedWith(compareBy<Item> { places[it.id] }.thenBy { it.id })
}

/** The Date Added order of the Eagle 4.0.0 window matched this very field, not `btime`. */
val Item.addedAt: Long? get() = modificationTime

/** How many items a folder and its subfolders hold. An item in several folders of a branch counts once. */
fun folderCounts(items: List<Item>, tree: List<Folder>): Map<String, Int> {
    val paths = HashMap<String, List<String>>()
    fun walk(folder: Folder, parents: List<String>) {
        val path = parents + folder.id
        paths[folder.id] = path
        folder.children.forEach { walk(it, path) }
    }
    tree.forEach { walk(it, emptyList()) }
    val counts = HashMap<String, Int>()
    for (item in items) {
        item.folders.flatMapTo(HashSet()) { paths[it].orEmpty() }.forEach { counts.merge(it, 1, Int::plus) }
    }
    return counts
}

/** How many items are directly in a folder, without subfolders. */
fun ownCounts(items: List<Item>): Map<String, Int> =
    items.asSequence().flatMap { it.folders.toSet() }.groupingBy { it }.eachCount()

/** A filter value and the number of items that have it. */
data class Facet(val name: String, val count: Int)

data class Facets(val extensions: List<Facet>, val tags: List<Facet>)

/** Filter values, frequent ones first. Variants that differ only in case are merged. */
fun facets(items: List<Item>): Facets {
    fun count(values: Sequence<String>) = values.filter { it.isNotBlank() }.groupBy(::fold)
        .map { (_, same) -> Facet(same.first(), same.size) }
        .sortedWith(compareByDescending<Facet> { it.count }.thenBy { fold(it.name) })
    return Facets(
        extensions = count(items.asSequence().map { it.ext.lowercase(Locale.ROOT) }),
        tags = count(items.asSequence().flatMap { item -> item.tags.distinctBy(::fold) }),
    )
}

private fun branch(folder: Folder): Set<String> = buildSet {
    fun walk(folder: Folder) {
        add(folder.id)
        folder.children.forEach(::walk)
    }
    walk(folder)
}

/** Unknown values always come last; equal ones go by ascending ID in both directions. */
private fun <T : Comparable<T>> List<Item>.sortedBy(descending: Boolean, key: (Item) -> T?): List<Item> {
    val known = Comparator<Item> { a, b ->
        val (x, y) = key(a) to key(b)
        when {
            x == null || y == null -> (x == null).compareTo(y == null)
            descending -> y.compareTo(x)
            else -> x.compareTo(y)
        }
    }
    return sortedWith(known.thenBy { it.id })
}

internal fun fold(text: String): String =
    (if (Normalizer.isNormalized(text, Normalizer.Form.NFC)) text else Normalizer.normalize(text, Normalizer.Form.NFC))
        .lowercase(Locale.ROOT)
