package com.thejohnd0e.eaglet.update

/**
 * Where a new version of the app is published and how GitHub says so. Pure Kotlin, so the parsing is
 * tested on the JVM. The only place is the project's own GitHub releases.
 */
object UpdateSources {
    const val WEBSITE = "https://eaglet-app.pages.dev"
    const val REPOSITORY = "https://github.com/thejohnd0e/eaglet"
    const val ISSUES = "$REPOSITORY/issues"
    const val LICENSE = "$REPOSITORY/blob/master/LICENSE"

    /** Redirects to `…/releases/tag/<tag>` of the newest release (drafts and pre-releases excluded). */
    const val LATEST = "$REPOSITORY/releases/latest"

    /** Every release, pre-releases included, newest first. */
    const val FEED = "$REPOSITORY/releases.atom"
    const val DOWNLOAD = "$REPOSITORY/releases/download/"

    /** The file of a release that lists its files with their SHA-256. */
    const val SUMS = "SHA256SUMS.txt"

    /** A published version: where its APK is and the APK's SHA-256 (lower case). */
    data class Release(val version: String, val apkUrl: String, val sha256: String)

    private val TAG = Regex("/releases/tag/([^/?#]+)$")
    private val VERSION = Regex("""\d+(?:\.\d+)*(?:-[A-Za-z0-9.]+)?""")
    private val FEED_TAG = Regex("""/releases/tag/([^"'<>/?#\s]+)""")
    private val SUM = Regex("""(?m)^([0-9a-fA-F]{64})\s+\*?(\S+\.apk)\s*$""")

    /**
     * Compares dotted numeric versions ("0.10" > "0.9.1" > "0.9"); a part that is not a number counts as 0.
     * A pre-release suffix ("0.6.0-beta1") makes a version older than the same one without it, and
     * "-beta2" newer than "-beta1".
     */
    fun compare(a: String, b: String): Int {
        val x = a.trim()
        val y = b.trim()
        val dx = x.indexOf('-')
        val dy = y.indexOf('-')
        val base = compareNumbers(if (dx < 0) x else x.substring(0, dx), if (dy < 0) y else y.substring(0, dy))
        if (base != 0) return base
        if (dx < 0 || dy < 0) return if (dx < 0) (if (dy < 0) 0 else 1) else -1
        return comparePreRelease(x.substring(dx + 1), y.substring(dy + 1))
    }

    private fun compareNumbers(a: String, b: String): Int {
        val x = a.split('.')
        val y = b.split('.')
        for (i in 0 until maxOf(x.size, y.size)) {
            val p = x.getOrNull(i)?.let(::number) ?: 0
            val q = y.getOrNull(i)?.let(::number) ?: 0
            if (p != q) return p.compareTo(q)
        }
        return 0
    }

    private fun comparePreRelease(a: String, b: String): Int {
        val letters = a.filter(Char::isLetter).compareTo(b.filter(Char::isLetter), ignoreCase = true)
        if (letters != 0) return letters.coerceIn(-1, 1)
        return number(a.filter(Char::isDigit)).compareTo(number(b.filter(Char::isDigit)))
    }

    private fun number(part: String): Long = part.trim().toLongOrNull() ?: 0

    /** The release tag in the `Location` of [LATEST], or null. */
    fun githubTag(location: String?): String? = location?.let { TAG.find(it)?.groupValues?.get(1) }

    /** The tag of the highest version the releases [feed] lists, pre-releases too; null when none. */
    fun newestTag(feed: String?): String? =
        FEED_TAG.findAll(feed ?: return null)
            .map { it.groupValues[1] }
            .mapNotNull { tag -> versionOf(tag)?.let { tag to it } }
            .fold(null as Pair<String, String>?) { best, next -> if (best == null || compare(next.second, best.second) > 0) next else best }
            ?.first

    /** The version a tag names ("v0.6.0" → "0.6.0"), or null when it names none. */
    fun versionOf(tag: String): String? {
        val v = tag.removePrefix("v").removePrefix("V")
        return v.takeIf { VERSION.matches(it) }
    }

    /** The release's APK from its [SUMS]: the first APK listed there with its hash; null when none is. */
    fun release(tag: String, version: String, sums: String): Release? =
        SUM.find(sums)?.let { Release(version, DOWNLOAD + tag + "/" + it.groupValues[2], it.groupValues[1].lowercase()) }
}
