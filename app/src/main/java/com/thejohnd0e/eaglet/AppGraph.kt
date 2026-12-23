package com.thejohnd0e.eaglet

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityManager
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import com.thejohnd0e.eaglet.connection.ProfileStore
import com.thejohnd0e.eaglet.connection.SecretStore
import com.thejohnd0e.eaglet.eagle.HttpEagleApi
import com.thejohnd0e.eaglet.gallery.GalleryViewModel
import com.thejohnd0e.eaglet.library.CatalogRepository
import com.thejohnd0e.eaglet.library.LibrarySession
import com.thejohnd0e.eaglet.library.PositionStore
import com.thejohnd0e.eaglet.media.ExportStore
import com.thejohnd0e.eaglet.media.MediaLoader
import com.thejohnd0e.eaglet.media.PreviewCache
import com.thejohnd0e.eaglet.smb.SmbjShare
import com.thejohnd0e.eaglet.trash.TrashController
import com.thejohnd0e.eaglet.update.HttpUpdateNetwork
import com.thejohnd0e.eaglet.update.PackageApkCheck
import com.thejohnd0e.eaglet.update.SharedUpdatePrefs
import com.thejohnd0e.eaglet.update.Updater
import com.thejohnd0e.eaglet.update.updateDir
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Manual dependency injection: one instance per process, held by [EagletApplication]. */
class AppGraph(context: Context) {
    private val app = context.applicationContext

    private fun preferences(name: String) = PreferenceDataStoreFactory.create(
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        produceFile = { app.preferencesDataStoreFile(name) },
    )

    private val profileStore by lazy { ProfileStore(preferences("connection"), SecretStore()) }

    val positions by lazy { PositionStore(preferences("positions")) }

    val catalog by lazy { CatalogRepository(session) }

    val media: MediaLoader by lazy {
        MediaLoader(session, PreviewCache(File(app.cacheDir, "previews")), File(app.cacheDir, "incoming"))
    }

    val exports: ExportStore by lazy { ExportStore(session, File(app.cacheDir, "exports")) }

    /** Writes only to the Eagle builds in [TrashController.verifiedBuilds]. */
    val trash by lazy { TrashController(session, SystemClock::elapsedRealtime, ::undoWindowMs) }

    /** Undo stays longer for an owner whose accessibility settings ask for more time. */
    private fun undoWindowMs(): Long {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return TrashController.UNDO_MS
        val content = AccessibilityManager.FLAG_CONTENT_CONTROLS or AccessibilityManager.FLAG_CONTENT_TEXT
        return app.getSystemService(AccessibilityManager::class.java)
            .getRecommendedTimeoutMillis(TrashController.UNDO_MS.toInt(), content).toLong()
    }

    val updater by lazy {
        Updater(
            network = HttpUpdateNetwork(),
            apkCheck = PackageApkCheck(app),
            dir = updateDir(app),
            currentVersion = BuildConfig.VERSION_NAME,
            prefs = SharedUpdatePrefs(app.getSharedPreferences("updates", Context.MODE_PRIVATE)),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            io = Dispatchers.IO,
        )
    }

    fun gallery() = GalleryViewModel(session, catalog, positions, media)

    val session: LibrarySession by lazy {
        LibrarySession(
            store = profileStore,
            openApi = { profile, credentials -> HttpEagleApi(profile.host, profile.port, credentials.token) },
            openShare = { profile, credentials -> SmbjShare(profile, credentials) },
            onForget = {
                positions.clear()
                media.clear()
                exports.clear()
            },
        )
    }
}
