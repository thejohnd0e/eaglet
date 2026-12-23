package com.thejohnd0e.eaglet.library

import com.thejohnd0e.eaglet.connection.ConnectionStore
import com.thejohnd0e.eaglet.connection.Credentials
import com.thejohnd0e.eaglet.connection.Profile
import com.thejohnd0e.eaglet.connection.SavedConnection
import com.thejohnd0e.eaglet.eagle.EagleApi
import com.thejohnd0e.eaglet.eagle.EagleException
import com.thejohnd0e.eaglet.eagle.EagleFailure
import com.thejohnd0e.eaglet.eagle.LibraryInfo
import com.thejohnd0e.eaglet.eagle.WriteResult
import com.thejohnd0e.eaglet.smb.AssetResolver
import com.thejohnd0e.eaglet.smb.PathRefusedException
import com.thejohnd0e.eaglet.smb.ReadOnlyShare
import com.thejohnd0e.eaglet.smb.SmbException
import com.thejohnd0e.eaglet.smb.SmbFailure
import com.thejohnd0e.eaglet.smb.mapRoot
import com.thejohnd0e.eaglet.smb.mapSegments
import com.thejohnd0e.eaglet.smb.splitWindowsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class SessionKey(val profileId: String, val host: String, val share: String, val root: String) {
    internal fun storageId() = listOf(profileId, host, share, root).joinToString("|")
}

/** A new [generation] means that everything received for the former reference must be dropped. */
data class SessionRef(val key: SessionKey, val generation: Long)

enum class Problem {
    COMPUTER_SILENT, EAGLE_CLOSED, TOKEN_REJECTED, EAGLE_ERROR, OUTSIDE_SHARE,
    SMB_SILENT, SMB_LOGIN, SMB_DENIED, SMB_MISSING, SMB_LINK, SMB_ERROR,
}

enum class CheckStep { EAGLE, PATH, FILES }

/** [problem] is `null` when the step passed. */
data class CheckResult(val step: CheckStep, val problem: Problem?)

class ConnectionException(val problem: Problem) : Exception("Connection: $problem")

sealed interface ConnectionState {
    data object Loading : ConnectionState

    /** The owner's input is needed. [steps] is the outcome of the last check, [canCancel] means the former connection still works. */
    data class Input(
        val saved: SavedConnection?,
        val steps: List<CheckResult> = emptyList(),
        val canCancel: Boolean = false,
    ) : ConnectionState

    data class Checking(val steps: List<CheckResult>) : ConnectionState

    /** [problem] is not `null` when the connection is lost: what is shown may be outdated and nothing may be written. */
    data class Ready(val ref: SessionRef, val libraryName: String, val problem: Problem? = null) : ConnectionState

    /** Folder protection cannot be checked, so the contents are not shown. */
    data class Blocked(val ref: SessionRef, val libraryName: String) : ConnectionState

    /** There is a profile but no access to the library. */
    data class Unavailable(val problem: Problem) : ConnectionState
}

/** A library on the same network share, that is, one Eaglet will be able to read. */
data class LibraryChoice(val path: String, val name: String, val isCurrent: Boolean)

enum class SwitchResult {
    DONE,

    /** Files are being deleted or restored: that has to finish first. */
    BUSY,

    /** Eagle refused, the library is the same. */
    REFUSED,

    /** Eagle did not open it in the time given. The command is not repeated. */
    UNKNOWN,
}

/** All that is needed to read one library. Valid while [LibrarySession.current] returns it. */
class LiveLibrary internal constructor(
    val ref: SessionRef,
    val info: LibraryInfo,
    val visibility: VisibilityPolicy,
    val api: EagleApi,
    val share: ReadOnlyShare,
    val resolver: AssetResolver,
)

class LibrarySession(
    private val store: ConnectionStore,
    private val openApi: (Profile, Credentials) -> EagleApi,
    private val openShare: (Profile, Credentials) -> ReadOnlyShare,
    /** Clears the rest of the profile's data: positions, cache, temporary copies. */
    private val onForget: suspend () -> Unit = {},
) {
    private class Connection(val profile: Profile, val api: EagleApi, val share: ReadOnlyShare)

    private val lock = Mutex()

    /** One changing operation at a time: the library must not be switched during a write. */
    internal val writes = Mutex()
    private val mutableState = MutableStateFlow<ConnectionState>(ConnectionState.Loading)
    private var connection: Connection? = null
    private var generation = 0L
    private var isEditing = false

    @Volatile
    private var live: LiveLibrary? = null

    val state: StateFlow<ConnectionState> = mutableState.asStateFlow()

    /** `null` when the reference is outdated or the library may not be shown: the result must be dropped. */
    fun current(ref: SessionRef): LiveLibrary? = live?.takeIf { it.ref == ref && !it.visibility.isBlocked }

    /** Connects with the saved profile, if there is one. */
    suspend fun start() = lock.withLock {
        if (connection != null) return@withLock
        val saved = store.load()
        val credentials = saved?.credentials
        if (saved == null || credentials == null) {
            mutableState.value = ConnectionState.Input(saved)
        } else {
            connection = open(saved.profile, credentials)
            refresh()
        }
    }

    /** Checks the form's data step by step and saves it only on success. Throws [ConnectionException]. */
    suspend fun connect(profile: Profile, credentials: Credentials): SessionRef = lock.withLock {
        val steps = mutableListOf<CheckResult>()
        suspend fun <T> step(step: CheckStep, block: suspend () -> T): T {
            val result = try {
                block()
            } catch (e: Exception) {
                val problem = problemOf(e) ?: throw e
                steps += CheckResult(step, problem)
                throw ConnectionException(problem)
            }
            steps += CheckResult(step, null)
            mutableState.value = ConnectionState.Checking(steps.toList())
            return result
        }

        val before = mutableState.value
        isEditing = true
        mutableState.value = ConnectionState.Checking(emptyList())
        val candidate = open(profile, credentials)
        var accepted = false
        try {
            val info = step(CheckStep.EAGLE) { candidate.api.library() }
            val resolver = step(CheckStep.PATH) { AssetResolver(profile, info.path, candidate.share) }
            step(CheckStep.FILES) { resolver.checkAccess(candidate.api.page(0, 1).items.firstOrNull()) }
            store.saveChecked(profile, credentials)
            accepted = true
            val previous = connection
            connection = candidate
            live = null
            isEditing = false
            previous?.let { close(it) }
            adopt(candidate, info)
            live!!.ref
        } catch (e: ConnectionException) {
            mutableState.value = ConnectionState.Input(store.load(), steps.toList(), canCancel = connection != null)
            throw e
        } finally {
            if (!accepted) {
                close(candidate)
                if (mutableState.value is ConnectionState.Checking) mutableState.value = before
            }
        }
    }

    /** Reads the open library again. `true` when it is still [ref] and there is a connection. */
    suspend fun revalidate(ref: SessionRef): Boolean = lock.withLock {
        if (live?.ref != ref) return@withLock false
        refresh()
        // A hidden (Blocked) library and a lost connection do not count as checked.
        val ready = mutableState.value as? ConnectionState.Ready
        ready != null && ready.ref == ref && ready.problem == null
    }

    /** Checks at once and then every 15 seconds. To be run only in the foreground. */
    suspend fun monitor(): Nothing {
        while (true) {
            lock.withLock { refresh() }
            delay(CHECK_INTERVAL_MS)
        }
    }

    suspend fun retry() = lock.withLock { refresh() }

    /**
     * The libraries one can switch to: those in the connection's folder and recent ones from folders inside it.
     * `null` when [ref] is outdated. Throws [ConnectionException] when neither Eagle nor the network folder answered.
     */
    suspend fun libraries(ref: SessionRef): List<LibraryChoice>? {
        val connection = connection ?: return null
        val profile = connection.profile
        var problem: Problem? = null
        suspend fun <T> attempt(block: suspend () -> T): T? = try {
            block()
        } catch (e: Exception) {
            problem = problemOf(e) ?: throw e
            null
        }
        val root = splitWindowsPath(profile.localRoot).joinToString("\\")
        val stored = attempt {
            withContext(Dispatchers.IO) { connection.share.list(mapRoot(profile, root)) }
                .filter { it.isDirectory && !it.isLink && isLibrary(it.name) }.map { "$root\\${it.name}" }
        }
        val recent = attempt { connection.api.recentLibraries() }
        if (stored == null && recent == null) throw ConnectionException(problem!!)
        val current = current(ref) ?: return null
        val reachable = recent.orEmpty().filter { path ->
            val parts = splitWindowsPath(path)
            // A recent library from the connection's own folder that is no longer there was deleted from the disk.
            val isGone = stored != null && parts.size == splitWindowsPath(root).size + 1 && stored.none { rootOf(it) == rootOf(path) }
            isLibrary(parts.last()) && mapSegments(profile, parts) != null && !isGone
        }
        return (stored.orEmpty() + reachable + current.info.path).distinctBy(::rootOf)
            .map { path ->
                val name = splitWindowsPath(path).last()
                LibraryChoice(path, if (isLibrary(name)) name.dropLast(LIBRARY_SUFFIX.length) else name, rootOf(path) == current.ref.key.root)
            }
            .sortedBy { it.name.lowercase() }
    }

    /** Switches Eagle itself on the PC and waits for it to open [path]. */
    suspend fun switchTo(ref: SessionRef, path: String): SwitchResult {
        if (!writes.tryLock()) return SwitchResult.BUSY
        try {
            val live = current(ref) ?: return SwitchResult.REFUSED
            return withContext(NonCancellable) {
                // A long opening may end in a request timeout, so the open path decides, not the reply.
                if (live.api.switchLibrary(path) == WriteResult.REJECTED) return@withContext SwitchResult.REFUSED
                withTimeoutOrNull(SWITCH_TIMEOUT_MS) {
                    while (true) {
                        retry()
                        if (this@LibrarySession.live?.ref?.key?.root == rootOf(path)) break
                        delay(SWITCH_PAUSE_MS)
                    }
                    SwitchResult.DONE
                } ?: SwitchResult.UNKNOWN
            }
        } finally {
            writes.unlock()
        }
    }

    private fun isLibrary(name: String) = name.endsWith(LIBRARY_SUFFIX, ignoreCase = true) && name.length > LIBRARY_SUFFIX.length

    private fun rootOf(path: String) = splitWindowsPath(path).joinToString("\\").lowercase()

    /** The owner allowed showing a library whose folder protection cannot be checked. */
    suspend fun allowUnverified(ref: SessionRef) = lock.withLock {
        if (live?.ref != ref) return@withLock
        store.allowUnverified(ref.key.storageId())
        refresh()
    }

    /** Goes back to the form without breaking the connection: the old profile works until a new one is checked. */
    suspend fun edit() = lock.withLock {
        isEditing = true
        mutableState.value = ConnectionState.Input(store.load(), canCancel = connection != null)
    }

    suspend fun cancelEdit() = lock.withLock {
        if (connection != null) {
            isEditing = false
            refresh()
        }
    }

    suspend fun forget() = lock.withLock {
        val previous = connection
        connection = null
        live = null
        isEditing = false
        generation++
        store.forget()
        onForget()
        mutableState.value = ConnectionState.Input(null)
        previous?.let { close(it) }
    }

    private fun open(profile: Profile, credentials: Credentials) =
        Connection(profile, openApi(profile, credentials), openShare(profile, credentials))

    private suspend fun close(connection: Connection) =
        withContext(NonCancellable + Dispatchers.IO) { connection.share.close() }

    private suspend fun refresh() {
        val connection = connection ?: return
        val info = try {
            connection.api.library()
        } catch (e: EagleException) {
            show(problemOf(e))
            return
        }
        try {
            adopt(connection, info)
        } catch (_: PathRefusedException) {
            live = null
            generation++
            show(Problem.OUTSIDE_SHARE)
        }
    }

    private suspend fun adopt(connection: Connection, info: LibraryInfo) {
        val resolver = AssetResolver(connection.profile, info.path, connection.share)
        val root = rootOf(info.path)
        val key = connection.profile.run { SessionKey(id, host, share, root) }
        val visibility = VisibilityPolicy(info, store.isUnverifiedAllowed(key.storageId()))
        val previous = live
        val isSame = previous != null && previous.ref.key == key &&
            previous.visibility.signature() == visibility.signature()
        val ref = if (isSame) previous.ref else SessionRef(key, ++generation)
        live = LiveLibrary(ref, info, visibility, connection.api, connection.share, resolver)
        show(null)
    }

    /** The background check does not close a form opened over a connection. */
    private fun show(problem: Problem?) {
        val library = live
        if (isEditing) return
        mutableState.value = when {
            library == null -> ConnectionState.Unavailable(problem ?: Problem.EAGLE_ERROR)
            library.visibility.isBlocked -> ConnectionState.Blocked(library.ref, library.info.name)
            else -> ConnectionState.Ready(library.ref, library.info.name, problem)
        }
    }

    private companion object {
        const val CHECK_INTERVAL_MS = 15_000L
        const val SWITCH_TIMEOUT_MS = 30_000L
        const val SWITCH_PAUSE_MS = 500L
        const val LIBRARY_SUFFIX = ".library"
    }
}

internal fun problemOf(e: Exception): Problem? = when (e) {
    is EagleException -> when (e.failure) {
        EagleFailure.UNREACHABLE, EagleFailure.TIMEOUT, EagleFailure.FORBIDDEN_ADDRESS -> Problem.COMPUTER_SILENT
        EagleFailure.REFUSED -> Problem.EAGLE_CLOSED
        EagleFailure.UNAUTHORIZED -> Problem.TOKEN_REJECTED
        EagleFailure.REDIRECT, EagleFailure.HTTP, EagleFailure.REJECTED, EagleFailure.MALFORMED -> Problem.EAGLE_ERROR
    }
    is PathRefusedException -> Problem.OUTSIDE_SHARE
    is SmbException -> when (e.failure) {
        SmbFailure.UNREACHABLE, SmbFailure.FORBIDDEN_ADDRESS -> Problem.SMB_SILENT
        SmbFailure.AUTH -> Problem.SMB_LOGIN
        SmbFailure.DENIED -> Problem.SMB_DENIED
        SmbFailure.MISSING -> Problem.SMB_MISSING
        SmbFailure.LINK -> Problem.SMB_LINK
        SmbFailure.IO -> Problem.SMB_ERROR
    }
    else -> null
}
