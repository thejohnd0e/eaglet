package com.thejohnd0e.eaglet.gallery

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.platform.app.InstrumentationRegistry
import com.thejohnd0e.eaglet.library.CatalogRepository
import com.thejohnd0e.eaglet.library.LibrarySession
import com.thejohnd0e.eaglet.library.PositionStore
import com.thejohnd0e.eaglet.media.ExportStore
import com.thejohnd0e.eaglet.media.MediaLoader
import com.thejohnd0e.eaglet.media.PreviewCache
import java.io.File
import java.util.UUID

/** The real catalogue, positions and loader over fake Eagle and SMB. */
class Galleries(private val session: LibrarySession) {
    private val root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "gallery-${UUID.randomUUID()}")
    val positions = PositionStore(PreferenceDataStoreFactory.create { File(root, "positions.preferences_pb") })
    private val media = MediaLoader(session, PreviewCache(File(root, "previews")), File(root, "incoming"))

    val exports = ExportStore(session, File(root, "exports"))

    fun create(checkMs: Long = 15_000) = GalleryViewModel(session, CatalogRepository(session), positions, media, checkMs)

    fun delete() {
        root.deleteRecursively()
    }
}
