package com.thejohnd0e.eaglet.connection

enum class ProfileField { ID, HOST, PORT, LOCAL_ROOT, SHARE, SUBDIR }

data class FieldError(val field: ProfileField)

/** Where the app may connect: only RFC 1918 addresses written as four plain numbers. */
object EndpointPolicy {
    private val octet = Regex("0|[1-9][0-9]{0,2}")

    fun isAllowed(host: String, port: Int): Boolean = port in 1..65535 && isPrivateIpv4(host)

    fun isPrivateIpv4(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4 || !parts.all(octet::matches)) return false
        val (a, b, c, d) = parts.map(String::toInt)
        if (listOf(a, b, c, d).any { it > 255 }) return false
        return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168)
    }
}

private const val FORBIDDEN_IN_SEGMENT = "<>:\"/\\|?*"

/**
 * One name in a Windows path. A trailing dot or space is refused: Windows drops them, so a name like
 * `.. ` would then mean another directory.
 */
internal fun isSafeSegment(name: String): Boolean =
    name.isNotEmpty() &&
        name.last() != '.' && name.last() != ' ' &&
        name.none { it in FORBIDDEN_IN_SEGMENT || it.isISOControl() }

private val driveRoot = Regex("[A-Za-z]:[\\\\/].*", RegexOption.DOT_MATCHES_ALL)

private fun isLocalRoot(path: String): Boolean {
    if (!driveRoot.matches(path)) return false
    val rest = path.substring(3)
    return rest.isEmpty() || isRelativePath(if (rest.last() in "\\/") rest.dropLast(1) else rest)
}

private fun isRelativePath(path: String): Boolean = path.split('\\', '/').all(::isSafeSegment)

fun validate(profile: Profile): List<FieldError> = buildList {
    if (profile.id.isBlank()) add(ProfileField.ID)
    if (!EndpointPolicy.isPrivateIpv4(profile.host)) add(ProfileField.HOST)
    if (profile.port !in 1..65535) add(ProfileField.PORT)
    if (!isLocalRoot(profile.localRoot)) add(ProfileField.LOCAL_ROOT)
    if (!isSafeSegment(profile.share) || profile.share.equals("IPC$", ignoreCase = true)) add(ProfileField.SHARE)
    if (profile.subdir.isNotEmpty() && !isRelativePath(profile.subdir)) add(ProfileField.SUBDIR)
}.map(::FieldError)
