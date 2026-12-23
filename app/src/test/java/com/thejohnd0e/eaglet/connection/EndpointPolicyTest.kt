package com.thejohnd0e.eaglet.connection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointPolicyTest {
    private fun valid(host: String, port: Int) = EndpointPolicy.isAllowed(host, port)

    private val good = Profile("p1", "192.168.0.5", 41595, """F:\LIB_Demo""", "F", "")

    private fun fields(profile: Profile) = validate(profile).map { it.field }

    @Test
    fun privateOnly() {
        listOf("192.168.0.5", "192.168.255.254", "10.0.0.1", "10.255.255.254", "172.16.0.1", "172.31.255.1")
            .forEach { assertTrue(it, valid(it, 41595)) }
        listOf("172.32.0.1", "172.15.0.1", "192.169.0.1", "11.0.0.1", "8.8.8.8", "127.0.0.1", "0.0.0.0", "169.254.1.1")
            .forEach { assertFalse(it, valid(it, 41595)) }
    }

    @Test
    fun onlyStrictIpv4() {
        listOf(
            "", " 192.168.0.5", "192.168.0.5 ", "192.168.0.5\n", "192.168.0", "192.168.5", "192.168.0.256", "192.168.0.05",
            "0300.0250.0.5", "0xC0.0xA8.0.5", "3232235525", "192.168.0.5.1", "192.168.0.-5", "+10.0.0.1",
            "user:pass@192.168.0.5", "http://192.168.0.5", "192.168.0.5/x", "192.168.0.5:80",
            "eagle.local", "localhost", "::1", "fe80::1", "١٠.0.0.1",
        ).forEach { assertFalse("<$it>", valid(it, 41595)) }
    }

    @Test
    fun portRange() {
        assertTrue(valid("10.0.0.1", 1))
        assertTrue(valid("10.0.0.1", 65535))
        listOf(0, -1, 65536).forEach { assertFalse("$it", valid("10.0.0.1", it)) }
    }

    @Test
    fun acceptsProfile() {
        assertEquals(emptyList<ProfileField>(), fields(good))
        assertEquals(emptyList<ProfileField>(), fields(good.copy(localRoot = """F:\""", subdir = """Été\Eagle + 1""")))
        assertEquals(emptyList<ProfileField>(), fields(good.copy(localRoot = "F:/LIB_Demo/", subdir = "a/b", share = "Eagle$")))
    }

    @Test
    fun rejectsUnsafePaths() {
        listOf("", "F", "F:", "LIB", """\\pc\F""", """F:\a\..\b""", """F:\.\b""", """F:\a\\b""", """F:\a:stream""", """F:\a.. \b""", """F:\a.\b""", "F:\\a\u0000")
            .forEach { assertEquals("<$it>", listOf(ProfileField.LOCAL_ROOT), fields(good.copy(localRoot = it))) }
        listOf("..", """a\..\b""", """\a""", "/a", "a//b", "a:b", "C:/a", "a. ", "a*")
            .forEach { assertEquals("<$it>", listOf(ProfileField.SUBDIR), fields(good.copy(subdir = it))) }
        listOf("", " ", "..", "a/b", """a\b""", "smb://x", "F:", "IPC$", "ipc$")
            .forEach { assertEquals("<$it>", listOf(ProfileField.SHARE), fields(good.copy(share = it))) }
    }

    @Test
    fun reportsEveryField() {
        assertEquals(
            ProfileField.entries.toSet(),
            fields(Profile("", "8.8.8.8", 0, "x", "", "..")).toSet(),
        )
    }

    @Test
    fun credentialsStayOutOfText() {
        val text = Credentials("demo-token", "demo-user", "demo-domain", "demo-pass").toString()
        assertFalse(text, text.contains("demo"))
    }
}
