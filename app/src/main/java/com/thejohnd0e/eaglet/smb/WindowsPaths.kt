package com.thejohnd0e.eaglet.smb

import com.thejohnd0e.eaglet.connection.Profile
import com.thejohnd0e.eaglet.connection.isSafeSegment
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

/** The text deliberately leaves out the path. */
class PathRefusedException : Exception("The path is outside the configured share or not allowed")

/** Turns a path on the PC into a path inside the SMB share. Compares whole segments, before any network access. */
fun mapRoot(profile: Profile, libraryPath: String): SharePath =
    mapSegments(profile, splitWindowsPath(libraryPath)) ?: throw PathRefusedException()

/** The segments of a Windows path as they are; the first is the drive letter with a colon. */
internal fun splitWindowsPath(path: String): List<String> {
    val parts = path.split('\\', '/')
    return if (parts.size > 1 && parts.last().isEmpty()) parts.dropLast(1) else parts
}

internal fun mapSegments(profile: Profile, path: List<String>): SharePath? {
    val root = splitWindowsPath(profile.localRoot)
    if (!isAbsolute(root) || !isAbsolute(path) || path.size < root.size) return null
    if (!samePath(root, path.take(root.size))) return null
    val subdir = if (profile.subdir.isEmpty()) emptyList() else profile.subdir.split('\\', '/')
    val segments = subdir + path.drop(root.size)
    return if (segments.all(::isSafeSegment)) SharePath(profile.share, segments) else null
}

internal fun samePath(a: List<String>, b: List<String>): Boolean =
    a.size == b.size && a.indices.all { a[it].equals(b[it], ignoreCase = true) }

private val drive = Regex("[A-Za-z]:")
private val encodedSeparator = Regex("%(2f|5c)", RegexOption.IGNORE_CASE)

private fun isAbsolute(path: List<String>): Boolean =
    drive.matches(path.first()) && path.drop(1).all { isSafeSegment(it) && !encodedSeparator.containsMatchIn(it) }

/** One URL decoding of UTF-8. `+` stays a plus. `null` when the `%` sequences are not valid. */
internal fun decodeOnce(text: String): String? {
    if ('%' !in text) return text
    val bytes = ByteArrayOutputStream(text.length)
    var i = 0
    while (i < text.length) {
        if (text[i] == '%') {
            if (i + 2 >= text.length) return null
            val high = hexDigit(text[i + 1])
            val low = hexDigit(text[i + 2])
            if (high < 0 || low < 0) return null
            bytes.write(high * 16 + low)
            i += 3
        } else {
            val end = text.indexOf('%', i).let { if (it < 0) text.length else it }
            bytes.write(text.substring(i, end).toByteArray())
            i = end
        }
    }
    return try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
    } catch (_: CharacterCodingException) {
        null
    }
}

private fun hexDigit(c: Char): Int = when (c) {
    in '0'..'9' -> c - '0'
    in 'a'..'f' -> c - 'a' + 10
    in 'A'..'F' -> c - 'A' + 10
    else -> -1
}
