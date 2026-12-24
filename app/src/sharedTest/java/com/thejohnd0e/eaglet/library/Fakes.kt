package com.thejohnd0e.eaglet.library

import com.thejohnd0e.eaglet.connection.ConnectionStore
import com.thejohnd0e.eaglet.connection.Credentials
import com.thejohnd0e.eaglet.connection.Profile
import com.thejohnd0e.eaglet.connection.SavedConnection
import com.thejohnd0e.eaglet.eagle.EagleApi
import com.thejohnd0e.eaglet.eagle.EagleBuild
import com.thejohnd0e.eaglet.eagle.EagleException
import com.thejohnd0e.eaglet.eagle.EagleFailure
import com.thejohnd0e.eaglet.eagle.Folder
import com.thejohnd0e.eaglet.eagle.Item
import com.thejohnd0e.eaglet.eagle.LibraryInfo
import com.thejohnd0e.eaglet.eagle.Page
import com.thejohnd0e.eaglet.eagle.WriteResult
import com.thejohnd0e.eaglet.smb.Entry
import com.thejohnd0e.eaglet.smb.ReadOnlyShare
import com.thejohnd0e.eaglet.smb.SharePath
import com.thejohnd0e.eaglet.smb.SmbException
import com.thejohnd0e.eaglet.smb.SmbFailure
import java.io.InputStream

val demoProfile = Profile("p1", "192.168.0.5", 41595, """X:\Demo""", "demo", "")
val demoCredentials = Credentials("demo-token", "demo-user", "", "demo-pass")

fun demoItem(id: String, vararg folders: String, isDeleted: Boolean? = false, name: String = "File $id") =
    Item(id, name, "png", 10, null, null, null, null, null, null, folders.toList(), emptyList(), isDeleted)

fun demoFolder(id: String, isProtected: Boolean? = false, vararg children: Folder) =
    Folder(id, "Folder $id", children.toList(), isProtected)

class FakeEagle(var path: String = """X:\Demo\one.library""") : EagleApi {
    var folders: List<Folder> = emptyList()
    var items: List<Item> = listOf(demoItem("A1"))
    var failure: EagleFailure? = null
    var libraryCalls = 0
    val pageRequests = mutableListOf<Pair<Int, Int>>()

    /** Replaces the usual pages. */
    var pages: ((offset: Int, limit: Int) -> Page)? = null

    /** Runs before the reply, so the reply can be held. */
    var beforeReply: suspend () -> Unit = {}

    private suspend fun <T> reply(value: () -> T): T {
        beforeReply()
        failure?.let { throw EagleException(it) }
        return value()
    }

    override suspend fun library(): LibraryInfo {
        libraryCalls++
        return reply { LibraryInfo(path, path.substringAfterLast('\\').removeSuffix(".library"), folders) }
    }

    override suspend fun page(offset: Int, limit: Int): Page {
        pageRequests += offset to limit
        return reply { pages?.invoke(offset, limit) ?: Page(items.drop(offset).take(limit), items.size, offset, limit) }
    }

    override suspend fun ids(offset: Int, limit: Int): Page = page(offset, limit)

    /** Like the real Eagle: an item in the trash is not returned even by ID. */
    override suspend fun item(id: String) = reply { items.singleOrNull { it.id == id && it.isDeleted != true } }

    override suspend fun itemOrTrashed(id: String) = reply { items.singleOrNull { it.id == id } }

    var recent: List<String> = emptyList()
    val switches = mutableListOf<String>()

    /** What Eagle does with a switch command. */
    var onSwitch: (String) -> WriteResult = {
        path = it
        WriteResult.ACCEPTED
    }

    override suspend fun recentLibraries() = reply { recent }

    override suspend fun switchLibrary(path: String): WriteResult {
        switches += path
        return onSwitch(path)
    }

    var build = EagleBuild("4.0.0", "20260401")

    override suspend fun build(): EagleBuild = reply { build }

    val thumbnails = mutableMapOf<String, String>()

    override suspend fun thumbnail(id: String): String? = reply { thumbnails[id] }

    /** Every write that reached Eagle. */
    val writes = mutableListOf<Pair<String, Boolean>>()

    /** The reply to a write; [applies] tells whether the change really happened. */
    var writeResult = WriteResult.ACCEPTED
    var applies = true
    var beforeWrite: suspend () -> Unit = {}

    override suspend fun setDeleted(id: String, deleted: Boolean): WriteResult {
        writes += id to deleted
        beforeWrite()
        if (applies) items = items.map { if (it.id == id) it.copy(isDeleted = deleted) else it }
        return writeResult
    }

    /** The same for the writes that changed folders. */
    val filed = mutableListOf<Pair<String, List<String>>>()

    override suspend fun setFolders(id: String, folders: List<String>): WriteResult {
        filed += id to folders
        beforeWrite()
        if (applies) items = items.map { if (it.id == id) it.copy(folders = folders) else it }
        return writeResult
    }
}

/** A share where every folder is empty until an error is set. */
class StubShare(var failure: SmbFailure? = null) : ReadOnlyShare {
    var isClosed = false
    override fun list(dir: SharePath): List<Entry> = failure?.let { throw SmbException(it) } ?: emptyList()
    override fun open(path: SharePath): InputStream = throw SmbException(SmbFailure.MISSING)
    override fun close() {
        isClosed = true
    }
}

class MemoryStore(var saved: SavedConnection? = null) : ConnectionStore {
    val allowed = mutableSetOf<String>()
    override suspend fun load() = saved
    override suspend fun saveChecked(profile: Profile, credentials: Credentials) {
        saved = SavedConnection(profile, credentials)
    }
    override suspend fun forget() {
        saved = null
        allowed.clear()
    }
    override suspend fun isUnverifiedAllowed(library: String) = library in allowed
    override suspend fun allowUnverified(library: String) {
        allowed += library
    }
}
