package com.thejohnd0e.eaglet.eagle

data class LibraryInfo(
    /** The path on the PC as Eagle reports it. */
    val path: String,
    val name: String,
    val folders: List<Folder>,
)

data class Folder(
    val id: String,
    val name: String,
    val children: List<Folder>,
    /** The password flag from Eagle's reply. `null` when the reply lacks it and the protection is unknown. */
    val isProtected: Boolean?,
)

data class Item(
    val id: String,
    val name: String,
    val ext: String,
    val size: Long?,
    val btime: Long?,
    val mtime: Long?,
    val lastModified: Long?,
    val modificationTime: Long?,
    val width: Int?,
    val height: Int?,
    val folders: List<String>,
    val tags: List<String>,
    /** `null` when Eagle did not report the state. */
    val isDeleted: Boolean?,
    /** A rating from 1 to 5, `null` when there is none. */
    val star: Int? = null,
    /** Seconds, for video and audio. */
    val duration: Double? = null,
    val annotation: String = "",
)

/** [items] holds every item of the reply: the offset advances by their number. */
data class Page(val items: List<Item>, val total: Int, val offset: Int, val limit: Int)
