package com.thejohnd0e.eaglet.connection

import android.os.Parcelable
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** A separate file and key alias: the app's real profile is not touched. */
class SecretStoreTest {
    private val alias = "eaglet.test.${UUID.randomUUID()}"
    private val file = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "$alias.preferences_pb")
    private val secrets = SecretStore(alias)
    private val profile = Profile("p1", "192.168.0.5", 41595, """F:\LIB_Demo""", "F", "sub")
    private val credentials = Credentials("demo-token", "demo-user", "demo-domain", "demo-pässword")

    @After
    fun cleanUp() {
        SecretStore(alias).deleteKey()
        file.delete()
    }

    /** Every call is a "new process": DataStore reads the file again. */
    private fun <T> session(block: suspend (ProfileStore) -> T): T = runBlocking {
        val job = Job()
        try {
            block(ProfileStore(PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file }, SecretStore(alias)))
        } finally {
            job.cancelAndJoin()
        }
    }

    private fun assertSame(expected: Credentials, actual: Credentials?) {
        assertNotNull(actual)
        assertEquals(
            listOf(expected.token, expected.username, expected.domain, expected.password),
            actual!!.run { listOf(token, username, domain, password) },
        )
    }

    @Test
    fun roundTrip() {
        session { it.saveChecked(profile, credentials) }
        val raw = file.readBytes().toString(Charsets.UTF_8)
        listOf("demo-token", "demo-user", "demo-domain", "demo-pässword").forEach { assertFalse(it, raw.contains(it)) }
        val saved = session { it.load() }
        assertEquals(profile, saved?.profile)
        assertSame(credentials, saved?.credentials)
    }

    @Test
    fun otherHostGetsNothing() {
        session { it.saveChecked(profile, credentials) }
        session {
            assertSame(credentials, it.credentialsFor("192.168.0.5"))
            assertNull(it.credentialsFor("192.168.0.6"))
        }
    }

    @Test
    fun sealedBlockIsBoundToItsContext() {
        val sealed = secrets.encrypt("demo".toByteArray(), "p1|192.168.0.5")
        assertEquals("demo", secrets.decrypt(sealed, "p1|192.168.0.5")?.toString(Charsets.UTF_8))
        assertNull(secrets.decrypt(sealed, "p1|192.168.0.6"))
        assertNull(secrets.decrypt(sealed.copyOf(5), "p1|192.168.0.5"))
        assertNull(secrets.decrypt(sealed.also { it[it.lastIndex] = (it[it.lastIndex] + 1).toByte() }, "p1|192.168.0.5"))
    }

    @Test
    fun everyWriteHasItsOwnIv() {
        val writes = List(20) { secrets.encrypt("demo".toByteArray(), "c").copyOfRange(1, 13).toList() }
        assertEquals(20, writes.toSet().size)
    }

    @Test
    fun lostKeyAsksForSecretsAgain() {
        session { it.saveChecked(profile, credentials) }
        secrets.deleteKey()
        val saved = session { it.load() }
        assertEquals(profile, saved?.profile)
        assertNull(saved?.credentials)
        session { it.saveChecked(profile, credentials) }
        assertSame(credentials, session { it.load() }?.credentials)
    }

    @Test
    fun forgetRemovesEverything() {
        session { it.saveChecked(profile, credentials) }
        assertNotNull(session { it.load() })
        session { it.forget() }
        assertNull(session { it.load() })
        assertFalse(file.readBytes().toString(Charsets.UTF_8).contains("192.168.0.5"))
    }

    @Test
    fun consentSurvivesResaveButNotForgetOrNewHost() {
        session { it.saveChecked(profile, credentials) }
        session { it.allowUnverified("one") }
        session { it.saveChecked(profile.copy(share = "G"), credentials) }
        session {
            assertTrue(it.isUnverifiedAllowed("one"))
            assertFalse(it.isUnverifiedAllowed("two"))
        }
        session { it.saveChecked(profile.copy(host = "192.168.0.6"), credentials) }
        assertFalse(session { it.isUnverifiedAllowed("one") })
        session { it.allowUnverified("one") }
        session { it.forget() }
        assertFalse(session { it.isUnverifiedAllowed("one") })
    }

    @Test
    fun invalidProfileIsNotSaved() {
        session {
            try {
                it.saveChecked(profile.copy(host = "8.8.8.8"), credentials)
                fail("a profile with an outside address was saved")
            } catch (_: IllegalArgumentException) {
            }
            assertNull(it.load())
        }
    }

    @Test
    fun credentialsCannotEnterSavedState() {
        val value: Any = credentials
        assertTrue(value !is Parcelable && value !is java.io.Serializable)
    }
}
