package com.thejohnd0e.eaglet.eagle

/** The library open in Eagle. The reading methods throw [EagleException]. */
interface EagleApi {
    suspend fun library(): LibraryInfo

    suspend fun page(offset: Int, limit: Int): Page

    /** The same, but only the items' IDs and trash flags are filled in. */
    suspend fun ids(offset: Int, limit: Int): Page

    /** `null` when the reply has no item with this ID. */
    suspend fun item(id: String): Item?

    /** The Windows path of the preview, sometimes of the original. `null` when Eagle does not know it. */
    suspend fun thumbnail(id: String): String?

    /**
     * An item even if it is in the trash. Eagle does not list its trash, but by a single ID the old v1 API
     * returns a deleted item too. `null` when there is no such item.
     */
    suspend fun itemOrTrashed(id: String): Item?

    /** Paths of the libraries opened in Eagle lately. */
    suspend fun recentLibraries(): List<String>

    /** Opens another library in Eagle itself. Like [setDeleted], it is sent once and does not throw. */
    suspend fun switchLibrary(path: String): WriteResult

    /** The version and build of Eagle on the PC. */
    suspend fun build(): EagleBuild

    /** Like every change made in Eagle, it is sent exactly once; failures are returned, not thrown. */
    suspend fun setDeleted(id: String, deleted: Boolean): WriteResult

    /** Replaces the item's whole list of folders. */
    suspend fun setFolders(id: String, folders: List<String>): WriteResult
}

data class EagleBuild(val version: String, val number: String)

enum class WriteResult {
    /** Eagle confirmed the change: for a write, it returned the same item with the wanted value. */
    ACCEPTED,

    /** Eagle certainly changed nothing: it refused, or the request did not reach it. */
    REJECTED,

    /** The reply is lost or unclear: the change may have happened. It must not be repeated. */
    UNKNOWN,
}

enum class EagleFailure {
    /** The address is not in a home network: the request was not sent. */
    FORBIDDEN_ADDRESS,
    /** The computer answered but the port is closed: most likely Eagle is not running. */
    REFUSED,
    UNREACHABLE,
    TIMEOUT,
    UNAUTHORIZED,
    REDIRECT,
    HTTP,
    /** Eagle answered with a `status` other than `success`. */
    REJECTED,
    MALFORMED,
}

/**
 * Deliberately without the cause and the reply's text: the request URL holds the token, and library
 * messages may repeat it.
 */
class EagleException(
    val failure: EagleFailure,
    val httpCode: Int? = null,
    /** Eagle has no item with this ID, though its folder may still be on the disk. */
    val isMissing: Boolean = false,
) :
    Exception("Eagle: $failure" + (httpCode?.let { " ($it)" } ?: ""))
