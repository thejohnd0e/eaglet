package com.thejohnd0e.eaglet.smb

import com.thejohnd0e.eaglet.connection.Profile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class WindowsPathsTest {
    private val profile = Profile("p1", "192.168.0.5", 41595, """F:\LIB_Demo""", "Eagle", "")

    private fun mapped(path: String, profile: Profile = this.profile) = mapRoot(profile, path).relative

    @Test
    fun boundary() {
        assertEquals("test.library/images", mapped("F:/LIB_Demo/test.library/images"))
        assertEquals("test.library", mapped("""f:\lib_demo\test.library\"""))
        assertEquals("", mapped("""F:\LIB_Demo"""))
        assertEquals("Eagle", mapRoot(profile, """F:\LIB_Demo\a""").share)
    }

    @Test
    fun rootAndSubdir() {
        assertEquals("LIB_Demo/a.library", mapped("""F:\LIB_Demo\a.library""", profile.copy(localRoot = """F:\""")))
        assertEquals("x/Forêt + 1/a.library", mapped("""F:\LIB_Demo\a.library""", profile.copy(subdir = """x\Forêt + 1""")))
    }

    @Test
    fun refuses() {
        listOf(
            """F:\LIB_Demo2\a""", """F:\LIB""", """F:\""", """G:\LIB_Demo\a""", "",
            """F:\LIB_Demo\..\a""", """F:\LIB_Demo\a\..\..\b""", """F:\LIB_Demo\.\a""", """F:\LIB_Demo\.. \a""",
            "F:/LIB_Demo/a%2fb", "F:/LIB_Demo/a%5Cb", "F:/LIB_Demo/%2F..%2F",
            """\\pc\F\LIB_Demo\a""", "//pc/LIB_Demo/a", """\\?\F:\LIB_Demo\a""", """F:LIB_Demo\a""",
            """F:\LIB_Demo\a:stream""", """F:\LIB_Demo\\a""", "F:\\LIB_Demo\\a\u0000", "file:///F:/LIB_Demo/a",
        ).forEach { path -> assertThrows("<$path>", PathRefusedException::class.java) { mapRoot(profile, path) } }
    }

    @Test
    fun decodesOnceAndKeepsPlus() {
        assertEquals("Forêt + 1.png", decodeOnce("Forêt%20+%201.png"))
        assertEquals("Forêt", decodeOnce("For%C3%AAt"))
        assertEquals("a%20b", decodeOnce("a%2520b"))
        listOf("100% cotton", "a%", "a%2", "%zz", "%D0", "%C0%AF", "%+1").forEach { assertNull(it, decodeOnce(it)) }
    }
}
