package com.thejohnd0e.eaglet.library

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.thejohnd0e.eaglet.eagle.Item
import java.security.MessageDigest
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What to write under a tile. */
@Serializable
enum class TileInfo { DIMENSIONS, SIZE, TAGS, RATING, MODIFIED, CREATED }

/** The preferences common to all libraries, mostly the grid's view. The defaults follow Eagle on the PC. */
@Serializable
data class ViewOptions(
    val showsName: Boolean = true,
    val showsExtension: Boolean = true,
    val showsInfo: Boolean = true,
    val info: TileInfo = TileInfo.DIMENSIONS,
    val showsAnnotation: Boolean = true,
    /** A type label on everything but JPG and PNG. Without it only what the picture does not tell apart is labelled. */
    val showsLabel: Boolean = true,
    val subfolders: Boolean = false,
    /** The thumbnail size from 0 to 1. */
    val size: Float = 0.25f,
    val showsSidebar: Boolean = true,
    /** On a wide screen the sidebar lies over the files and hides when they are touched. */
    val hidesSidebar: Boolean = false,
    /** Files go to the trash without a question. */
    val trashesAtOnce: Boolean = false,
) {
    val hasCaption: Boolean get() = showsName || showsInfo || showsAnnotation
}

/** A place in the gallery. The search and filters are not a part of it: a cold start clears them. */
@Serializable
data class Position(
    val folderId: String? = null,
    val itemId: String? = null,
    val index: Int = 0,
    val offset: Int = 0,
    val sort: SortKey = SortKey.ADDED,
    val descending: Boolean = true,
    /** Grid density: 0 is large, 2 is small. */
    val seed: Int = 0,
    val unsorted: Unsorted? = null,
)

/** A separate position for each library. Paths are not written to the file, only their hashes. */
class PositionStore(private val store: DataStore<Preferences>) {
    suspend fun savePosition(key: SessionKey, position: Position) {
        store.edit { it[key.preference()] = json.encodeToString(position) }
    }

    suspend fun position(key: SessionKey): Position? = store.data.first()[key.preference()]?.let {
        try {
            json.decodeFromString<Position>(it)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /** The folders files were last put into, the newest first. */
    suspend fun recentFolders(key: SessionKey): List<String> = store.data.first()[key.preference(FOLDERS)]?.let {
        try {
            json.decodeFromString<List<String>>(it)
        } catch (_: IllegalArgumentException) {
            null
        }
    }.orEmpty()

    suspend fun saveRecentFolders(key: SessionKey, folders: List<String>) {
        store.edit { it[key.preference(FOLDERS)] = json.encodeToString(folders) }
    }

    suspend fun saveView(options: ViewOptions) {
        store.edit { it[VIEW] = json.encodeToString(options) }
    }

    suspend fun view(): ViewOptions = store.data.first()[VIEW]?.let {
        try {
            json.decodeFromString<ViewOptions>(it)
        } catch (_: IllegalArgumentException) {
            null
        }
    } ?: ViewOptions()

    suspend fun clear() {
        store.edit { it.clear() }
    }

    private fun SessionKey.preference(suffix: String = "") = stringPreferencesKey(
        MessageDigest.getInstance("SHA-256").digest(storageId().toByteArray()).joinToString("") { "%02x".format(it) } + suffix,
    )

    private companion object {
        const val FOLDERS = "-folders"
        val VIEW = stringPreferencesKey("view")
        val json = Json { ignoreUnknownKeys = true }
    }
}

/** The index to return to: the same item, or the nearest to the former place when it is gone. `null` for an empty selection. */
fun Position.indexIn(items: List<Item>): Int? {
    if (items.isEmpty()) return null
    val same = items.indexOfFirst { it.id == itemId }
    return if (same >= 0) same else index.coerceIn(items.indices)
}
