package com.thejohnd0e.eaglet.update

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** What the last check found. */
sealed interface UpdateCheck {
    data object Idle : UpdateCheck
    data object Checking : UpdateCheck

    /** [version] is being downloaded; [percent] is null while its size is unknown. */
    data class Downloading(val version: String, val percent: Int?) : UpdateCheck
    data object Latest : UpdateCheck
    data object Failed : UpdateCheck

    /** A newer version, downloaded and checked. */
    data class Ready(val offer: UpdateOffer) : UpdateCheck
}

/** A checked APK of [version], ready for the system installer. */
data class UpdateOffer(val version: String, val apk: File)

/** GitHub over HTTPS; blocking, called off the main thread. */
interface UpdateNetwork {
    /** The body of [url] as text. */
    fun text(url: String): String

    /** The `Location` [url] redirects to, without following it; null when there is none. */
    fun location(url: String): String?

    /**
     * Saves [url] to [to] (at most [maxBytes]) and returns its SHA-256 in lower case. Throws unless it is
     * a ZIP. [onProgress] gets the bytes read so far and the size, or -1 when the server does not say it.
     */
    fun download(url: String, to: File, maxBytes: Long, onProgress: (read: Long, size: Long) -> Unit): String
}

/** Throws unless [apk] is a newer version of this app, signed with the same key. */
fun interface ApkCheck {
    fun verify(apk: File)
}

/** The settings of updating, when an offer was put off, and an install waiting for the user's permission. */
interface UpdatePrefs {
    var auto: Boolean
    var beta: Boolean
    var snoozedVersion: String?
    var snoozedAt: Long
    var pendingVersion: String?
    var pendingAt: Long
}

/**
 * Finds a newer version on GitHub, downloads it, checks it (SHA-256 from the release's list, then
 * package, version code and signature) and offers it. While the app is in front and automatic checks
 * are on, a check runs [START_DELAY_MS] after it comes to the front, then every [PERIOD_MS]; a failed
 * one is repeated sooner. "Later" puts an offer off for [SNOOZE_MS]; a check by hand shows it again.
 */
class Updater(
    private val network: UpdateNetwork,
    private val apkCheck: ApkCheck,
    private val dir: File,
    val currentVersion: String,
    private val prefs: UpdatePrefs,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val _state = MutableStateFlow<UpdateCheck>(UpdateCheck.Idle)
    val state: StateFlow<UpdateCheck> = _state.asStateFlow()

    private val _offer = MutableStateFlow<UpdateOffer?>(null)

    /** The offer to put to the user now: null when there is none, or it was put off lately. */
    val offer: StateFlow<UpdateOffer?> = _offer.asStateFlow()

    private val _auto = MutableStateFlow(prefs.auto)
    val auto: StateFlow<Boolean> = _auto.asStateFlow()
    private val _beta = MutableStateFlow(prefs.beta)
    val beta: StateFlow<Boolean> = _beta.asStateFlow()

    private val running = Mutex()
    private var ticks: Job? = null
    private var nextCheck = 0L
    private var failures = 0

    /** The app came to the front: automatic checks run while it stays there. */
    fun onAppShown() {
        if (ticks?.isActive == true) return
        ticks = scope.launch {
            delay(START_DELAY_MS)
            while (isActive) {
                if (_auto.value && now() >= nextCheck) attempt()
                delay(TICK_MS)
            }
        }
    }

    /** The app went to the background. */
    fun onAppHidden() {
        ticks?.cancel()
        ticks = null
    }

    /** A check now, whatever the setting; its offer is shown even if it was put off. */
    fun check() {
        prefs.snoozedVersion = null
        scope.launch { attempt() }
    }

    fun setAuto(on: Boolean) {
        prefs.auto = on
        _auto.value = on
        if (on) check()
    }

    fun setBeta(on: Boolean) {
        prefs.beta = on
        _beta.value = on
        check()
    }

    /** The user put [shown] off: not offered by itself again for [SNOOZE_MS]. */
    fun later(shown: UpdateOffer) {
        prefs.snoozedVersion = shown.version
        prefs.snoozedAt = now()
        _offer.value = null
    }

    /**
     * Installing [offer] waits until the user lets this app install others. Kept in [prefs]: Android may
     * end the app's process when that permission is given.
     */
    fun awaitPermission(offer: UpdateOffer) {
        prefs.pendingVersion = offer.version
        prefs.pendingAt = now()
    }

    /**
     * The app is in front again: the offer whose install waited for the permission, to be installed now.
     * Null when none waited or the user did not give it ([allowed] false); then the offer is shown again.
     */
    suspend fun resumeInstall(allowed: Boolean): UpdateOffer? {
        val version = prefs.pendingVersion ?: return null
        prefs.pendingVersion = null
        if (now() - prefs.pendingAt !in 0 until PENDING_MS) return null
        val offer = UpdateOffer(version, apkFile(version))
        val good = withContext(io) { offer.apk.isFile && runCatching { apkCheck.verify(offer.apk) }.isSuccess }
        if (!good) return null
        if (allowed) return offer
        prefs.snoozedVersion = null
        _offer.value = offer
        return null
    }

    private suspend fun attempt() {
        if (!running.tryLock()) return
        try {
            _state.value = UpdateCheck.Checking
            val result = withContext(io) { run() }
            failures = if (result == UpdateCheck.Failed) failures + 1 else 0
            nextCheck = now() + waitAfter(failures)
            _state.value = result
            _offer.value = (result as? UpdateCheck.Ready)?.offer?.takeUnless(::snoozed)
        } finally {
            running.unlock()
        }
    }

    private fun snoozed(offer: UpdateOffer): Boolean {
        val since = now() - prefs.snoozedAt
        return offer.version == prefs.snoozedVersion && since in 0 until SNOOZE_MS
    }

    /** One check; never throws but for cancellation. */
    private fun run(): UpdateCheck = try {
        cleanUp()
        val tag = if (prefs.beta) {
            UpdateSources.newestTag(network.text(UpdateSources.FEED))
        } else {
            UpdateSources.githubTag(network.location(UpdateSources.LATEST))
        }
        val version = tag?.let(UpdateSources::versionOf) ?: throw IOException("no release tag")
        if (UpdateSources.compare(version, currentVersion) <= 0) {
            UpdateCheck.Latest
        } else {
            val release = UpdateSources.release(tag, version, network.text(UpdateSources.DOWNLOAD + tag + "/" + UpdateSources.SUMS))
                ?: throw IOException("no APK in ${UpdateSources.SUMS} of $tag")
            UpdateCheck.Ready(UpdateOffer(version, download(release)))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        UpdateCheck.Failed
    }

    private fun apkFile(version: String) = File(dir, "$PREFIX$version.apk")

    /** The APK of [release] in [dir], downloaded unless a checked copy is there. */
    private fun download(release: UpdateSources.Release): File {
        val apk = apkFile(release.version)
        if (apk.isFile) {
            if (runCatching { verify(apk, release.sha256, sha256(apk)) }.isSuccess) return apk
            apk.delete()
        }
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("no folder $dir")
        val part = File(dir, apk.name + ".part")
        try {
            _state.value = UpdateCheck.Downloading(release.version, null)
            val hash = network.download(release.apkUrl, part, MAX_APK_BYTES) { read, size ->
                val percent = if (size > 0) (read * 100 / size).coerceIn(0, 100).toInt() else null
                // Equal states are dropped by the flow: at most one update per percent.
                _state.value = UpdateCheck.Downloading(release.version, percent)
            }
            verify(part, release.sha256, hash)
        } catch (e: Exception) {
            part.delete()
            throw e
        }
        if (!part.renameTo(apk)) throw IOException("cannot rename $part")
        return apk
    }

    private fun verify(apk: File, sha: String, hash: String) {
        if (sha != hash) throw IOException("SHA-256 $hash instead of $sha")
        apkCheck.verify(apk)
    }

    /** Leaves only APKs newer than this app: half downloads and installed versions go. */
    private fun cleanUp() {
        dir.listFiles()?.forEach { file ->
            val version = file.name.takeIf { it.startsWith(PREFIX) && it.endsWith(".apk") }
                ?.removePrefix(PREFIX)?.removeSuffix(".apk")
            if (version == null || UpdateSources.compare(version, currentVersion) <= 0) file.delete()
        }
    }

    companion object {
        const val START_DELAY_MS = 10_000L
        const val TICK_MS = 15 * 60_000L
        const val PERIOD_MS = 90 * 60_000L
        const val RETRY_MS = 5 * 60_000L
        const val SNOOZE_MS = 24 * 60 * 60_000L

        /** How long an install waits for the permission; later the installer would come out of the blue. */
        const val PENDING_MS = 10 * 60_000L
        const val MAX_APK_BYTES = 100L shl 20
        const val PREFIX = "Eaglet-"

        /** How long after a check the next one is due, [failures] checks in a row having failed. */
        fun waitAfter(failures: Int): Long {
            if (failures == 0) return PERIOD_MS
            var wait = RETRY_MS
            repeat(failures - 1) { if (wait < PERIOD_MS) wait *= 3 }
            return minOf(wait, PERIOD_MS)
        }

        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
