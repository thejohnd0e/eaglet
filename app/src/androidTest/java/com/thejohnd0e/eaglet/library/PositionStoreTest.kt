package com.thejohnd0e.eaglet.library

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
import org.junit.Assert.assertNull
import org.junit.Test

class PositionStoreTest {
    private val file = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "${UUID.randomUUID()}.preferences_pb")

    @After
    fun cleanUp() {
        file.delete()
    }

    private fun <T> session(block: suspend (PositionStore) -> T): T = runBlocking {
        val job = Job()
        try {
            block(PositionStore(PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file }))
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun positionPerLibrary() {
        val one = SessionKey("p", "h", "s", """x:\demo\one.library""")
        val two = one.copy(root = """x:\demo\two.library""")
        val saved = Position("child", "A1", 40, 12, SortKey.NAME, false, 2)
        session { it.savePosition(one, saved) }
        session { it.savePosition(two, Position()) }
        assertFalse(file.readText().contains("one.library"))
        assertEquals(saved, session { it.position(one) })
        assertEquals(Position(), session { it.position(two) })
        assertNull(session { it.position(one.copy(profileId = "other")) })
        val view = ViewOptions(showsName = false, info = TileInfo.TAGS, trashesAtOnce = true)
        assertEquals(ViewOptions(), session { it.view() })
        session { it.saveView(view) }
        assertEquals(view, session { it.view() })
        assertEquals(saved, session { it.position(one) })
        session { it.saveRecentFolders(one, listOf("b", "a")) }
        assertEquals(listOf("b", "a"), session { it.recentFolders(one) })
        assertEquals(emptyList<String>(), session { it.recentFolders(two) })
        assertEquals(saved, session { it.position(one) })
        session { it.clear() }
        assertNull(session { it.position(one) })
        assertEquals(emptyList<String>(), session { it.recentFolders(one) })
    }
}
