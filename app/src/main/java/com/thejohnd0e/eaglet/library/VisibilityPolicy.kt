package com.thejohnd0e.eaglet.library

import com.thejohnd0e.eaglet.eagle.Folder
import com.thejohnd0e.eaglet.eagle.Item
import com.thejohnd0e.eaglet.eagle.LibraryInfo

/**
 * What may be shown. Eagle's API also returns the items of folders locked with a password, so
 * Eaglet does the filtering: before counting, searching, caching and drawing.
 */
class VisibilityPolicy(library: LibraryInfo, private val ownerConsent: Boolean = false) {
    private val known = mutableSetOf<String>()

    /** Protected folders with all their descendants. */
    val hiddenFolders: Set<String>

    /** Eagle did not report the protection of at least one folder. */
    val isUnverifiable: Boolean

    /** Without the owner's permission a library that cannot be checked is not shown at all. */
    val isBlocked: Boolean get() = isUnverifiable && !ownerConsent

    init {
        val hidden = mutableSetOf<String>()
        var unknown = false
        fun walk(folder: Folder, parentHidden: Boolean) {
            val isHidden = parentHidden || folder.isProtected == true
            if (folder.isProtected == null) unknown = true
            known += folder.id
            if (isHidden) hidden += folder.id
            folder.children.forEach { walk(it, isHidden) }
        }
        library.folders.forEach { walk(it, false) }
        hiddenFolders = hidden
        isUnverifiable = unknown
    }

    /** An unknown trash state and a folder that is not in the tree are reasons to hide an item. */
    fun isVisible(item: Item): Boolean = item.isDeleted == false && isOpen(item)

    /** The same folder rule regardless of the trash: a file locked with a password is not shown there either. */
    fun isOpen(item: Item): Boolean = !isBlocked &&
        item.folders.none { it in hiddenFolders } &&
        (ownerConsent || item.folders.all { it in known })

    /** The tree without protected branches. */
    fun visibleTree(folders: List<Folder>): List<Folder> = if (isBlocked) {
        emptyList()
    } else {
        folders.filter { it.id !in hiddenFolders }.map { it.copy(children = visibleTree(it.children)) }
    }

    /** Changes when something shown earlier may have become locked. */
    internal fun signature(): Any = Triple(hiddenFolders, isUnverifiable, ownerConsent)
}

/** For a single check; for lists create one [VisibilityPolicy]. */
fun visible(item: Item, library: LibraryInfo): Boolean = VisibilityPolicy(library).isVisible(item)
