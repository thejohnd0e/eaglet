package com.thejohnd0e.eaglet.update

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Gives the system installer the downloaded update (`res/xml/update_paths.xml`); its own class, so no library's entry clashes. */
class UpdateFileProvider : FileProvider()

/** GitHub over [HttpURLConnection]. */
class HttpUpdateNetwork : UpdateNetwork {
    override fun text(url: String): String = open(url, follow = true).use { it.inputStream.readBytes().decodeToString() }

    override fun location(url: String): String? = open(url, follow = false).use { it.getHeaderField("Location") }

    override fun download(
        url: String,
        to: File,
        maxBytes: Long,
        onProgress: (read: Long, size: Long) -> Unit,
    ): String = open(url, follow = true, readTimeoutMs = 120_000).use { c ->
        val digest = MessageDigest.getInstance("SHA-256")
        val size = c.size
        c.inputStream.buffered().use { input ->
            to.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                var head = true
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    // An APK is a ZIP: it starts with "PK\3\4".
                    if (head && (n < 4 || buffer[0] != 'P'.code.toByte() || buffer[1] != 'K'.code.toByte() || buffer[2] != 3.toByte() || buffer[3] != 4.toByte())) {
                        throw IOException("not an APK: $url")
                    }
                    head = false
                    total += n
                    if (total > maxBytes) throw IOException("larger than $maxBytes bytes")
                    digest.update(buffer, 0, n)
                    out.write(buffer, 0, n)
                    onProgress(total, size)
                }
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun open(url: String, follow: Boolean, readTimeoutMs: Int = 30_000): Connection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = follow
        c.connectTimeout = 30_000
        c.readTimeout = readTimeoutMs
        c.setRequestProperty("User-Agent", "Eaglet")
        val code = c.responseCode
        if (code >= 400) {
            c.disconnect()
            throw IOException("HTTP $code $url")
        }
        return Connection(c)
    }

    private class Connection(val c: HttpURLConnection) : AutoCloseable {
        val inputStream get() = c.inputStream
        val size get() = c.contentLengthLong
        fun getHeaderField(name: String): String? = c.getHeaderField(name)
        override fun close() = c.disconnect()
    }
}

/** Checks a downloaded APK against the installed app: the installer would refuse anything else. */
class PackageApkCheck(private val context: Context) : ApkCheck {
    @Suppress("DEPRECATION")
    override fun verify(apk: File) {
        val pm = context.packageManager
        // Android 9 and 10 read an archive's certificates for GET_SIGNATURES only.
        val flags = if (Build.VERSION.SDK_INT >= 30) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val archive = pm.getPackageArchiveInfo(apk.path, flags)
        val installed = pm.getPackageInfo(context.packageName, flags)
        if (archive == null || archive.packageName != context.packageName) throw IOException("not this app's package")
        if (PackageInfoCompat.getLongVersionCode(archive) <= PackageInfoCompat.getLongVersionCode(installed)) {
            throw IOException("version code ${PackageInfoCompat.getLongVersionCode(archive)} is not newer")
        }
        val theirs = signers(archive)
        if (theirs.isNullOrEmpty() || !theirs.contentEquals(signers(installed))) throw IOException("signed with another key")
    }

    @Suppress("DEPRECATION")
    private fun signers(info: PackageInfo): Array<Signature>? =
        if (Build.VERSION.SDK_INT >= 30) info.signingInfo?.apkContentsSigners else info.signatures
}

class SharedUpdatePrefs(private val prefs: SharedPreferences) : UpdatePrefs {
    override var auto: Boolean
        get() = prefs.getBoolean("auto", true)
        set(value) = prefs.edit { putBoolean("auto", value) }
    override var beta: Boolean
        get() = prefs.getBoolean("beta", false)
        set(value) = prefs.edit { putBoolean("beta", value) }
    override var snoozedVersion: String?
        get() = prefs.getString("snoozed-version", null)
        set(value) = prefs.edit { putString("snoozed-version", value) }
    override var snoozedAt: Long
        get() = prefs.getLong("snoozed-at", 0)
        set(value) = prefs.edit { putLong("snoozed-at", value) }

    // Written at once: the process may end as soon as the permission is given.
    override var pendingVersion: String?
        get() = prefs.getString("pending-version", null)
        set(value) = prefs.edit(commit = true) { putString("pending-version", value) }
    override var pendingAt: Long
        get() = prefs.getLong("pending-at", 0)
        set(value) = prefs.edit(commit = true) { putLong("pending-at", value) }
}

/** Whether the user lets this app install others. */
fun canInstallUpdates(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

/**
 * Hands [offer] to the system installer, or first opens the setting that lets this app install others:
 * then [onPermissionAsked] is called, and the install goes on when the user comes back. False when there
 * is no installer to take it.
 */
fun installUpdate(context: Context, offer: UpdateOffer, onPermissionAsked: () -> Unit = {}): Boolean {
    if (!offer.apk.isFile) return false
    if (!canInstallUpdates(context)) {
        val settings = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri())
        // In this app's own task, so that Back leads here even if the process has ended meanwhile.
        if (context !is Activity) settings.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(settings) }.isSuccess) {
            onPermissionAsked()
            return true
        }
    }
    val uri = FileProvider.getUriForFile(context, context.packageName + ".update", offer.apk)
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, "application/vnd.android.package-archive")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    return try {
        context.startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        false
    }
}

/** Where downloaded updates are kept: the cache, which `update_paths.xml` shares with the installer. */
fun updateDir(context: Context) = File(context.cacheDir, "update")
