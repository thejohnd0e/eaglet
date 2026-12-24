package com.thejohnd0e.eaglet.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.thejohnd0e.eaglet.AppGraph
import com.thejohnd0e.eaglet.connection.BlockedScreen
import com.thejohnd0e.eaglet.connection.ConnectionScreen
import com.thejohnd0e.eaglet.connection.ConnectionViewModel
import com.thejohnd0e.eaglet.connection.LibrariesDialog
import com.thejohnd0e.eaglet.connection.LibrariesViewModel
import com.thejohnd0e.eaglet.connection.UnavailableScreen
import com.thejohnd0e.eaglet.gallery.GalleryScreen
import com.thejohnd0e.eaglet.gallery.GalleryViewModel
import com.thejohnd0e.eaglet.library.ConnectionState
import com.thejohnd0e.eaglet.library.LibrarySession
import com.thejohnd0e.eaglet.media.ExportStore
import com.thejohnd0e.eaglet.media.ExternalOpenDialog
import com.thejohnd0e.eaglet.media.ExternalViewModel
import com.thejohnd0e.eaglet.edit.TrashBin
import com.thejohnd0e.eaglet.edit.EditController
import com.thejohnd0e.eaglet.edit.EditLayer
import com.thejohnd0e.eaglet.edit.TrashScreen
import com.thejohnd0e.eaglet.edit.EditViewModel
import com.thejohnd0e.eaglet.update.AboutDialog
import com.thejohnd0e.eaglet.update.UpdateOfferDialog
import com.thejohnd0e.eaglet.update.Updater
import com.thejohnd0e.eaglet.viewer.ViewerScreen
import com.thejohnd0e.eaglet.viewer.ViewerViewModel

@Composable
fun EagletApp(graph: AppGraph) {
    LaunchedEffect(graph) { graph.exports.purgeExpired(System.currentTimeMillis()) }
    EagletApp(graph.session, graph.exports, graph.trash, graph.updater, graph::gallery)
}

@Composable
internal fun EagletApp(
    session: LibrarySession,
    exports: ExportStore,
    /** `null` when the trash is off in this build and not shown anywhere. */
    trash: EditController? = null,
    /** `null` leaves out About and the updates. */
    updater: Updater? = null,
    newGallery: () -> GalleryViewModel,
) {
    val gallery = viewModel { newGallery() }
    val external = viewModel { ExternalViewModel(exports) }
    val removal = trash?.let { viewModel { EditViewModel(it, TrashBin(session), gallery) } }
    val connection = viewModel { ConnectionViewModel(session) }
    val libraries = viewModel { LibrariesViewModel(session) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Checked on every return and every 15 seconds while the screen is visible.
    LaunchedEffect(lifecycle, session) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { session.monitor() }
    }
    LaunchedEffect(lifecycle, gallery) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { gallery.watch() }
    }
    var isAbout by rememberSaveable { mutableStateOf(false) }
    val onAbout = updater?.let { { isAbout = true } }
    val offer = @Composable { if (updater != null && !isAbout) UpdateOfferDialog(updater) }
    EagletTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            LibrariesDialog(libraries)
            val state by connection.state.collectAsStateWithLifecycle()
            when (val current = state) {
                ConnectionState.Loading -> Waiting()
                is ConnectionState.Input, is ConnectionState.Checking -> ConnectionScreen(connection, current, onAbout)
                is ConnectionState.Unavailable ->
                    UnavailableScreen(current.problem, connection::retry, connection::edit, connection::forget, onAbout)
                is ConnectionState.Blocked ->
                    BlockedScreen(current.libraryName, connection::retry, { connection.allowUnverified(current.ref) }, connection::edit, onAbout)
                is ConnectionState.Ready ->
                    Gallery(gallery, external, removal, current, connection, libraries, onAbout, offer)
            }
            if (state !is ConnectionState.Ready) offer()
            if (updater != null && isAbout) AboutDialog(updater) { isAbout = false }
        }
    }
}

/** Until the gallery has moved to the new library, the former items are not shown even for a frame. */
@Composable
private fun Gallery(
    gallery: GalleryViewModel,
    external: ExternalViewModel,
    removal: EditViewModel?,
    state: ConnectionState.Ready,
    connection: ConnectionViewModel,
    libraries: LibrariesViewModel,
    onAbout: (() -> Unit)?,
    offer: @Composable () -> Unit,
) {
    val viewer = viewModel { ViewerViewModel(gallery) }
    val ui by gallery.ui.collectAsStateWithLifecycle()
    val viewing by viewer.ui.collectAsStateWithLifecycle()
    var isPreferences by rememberSaveable { mutableStateOf(false) }
    when {
        ui.ref != state.ref -> Waiting()
        viewing.item != null && viewing.ref == state.ref -> ViewerScreen(
            vm = viewer,
            onReturn = { id ->
                gallery.returnTo(id)
                viewer.close()
            },
            onExternal = { external.open(state.ref, it) },
            onTrash = removal?.takeIf { state.problem == null }?.let { { item -> it.ask(state.ref, listOf(item), fromViewer = true) } },
            onFile = removal?.takeIf { state.problem == null }?.let { { item -> it.choose(state.ref, listOf(item), fromViewer = true) } },
        )
        else -> GalleryScreen(
            vm = gallery,
            onOpen = viewer::open,
            onSettings = { isPreferences = true },
            onForget = connection::forget,
            onAbout = onAbout,
            onTrash = removal?.let { { items -> it.ask(state.ref, items, fromViewer = false) } },
            onFile = removal?.let { { items -> it.choose(state.ref, items, fromViewer = false) } },
            onLibraries = { libraries.open(state.ref) },
            bin = removal?.let {
                { navigation, onBack -> TrashScreen(it, state, gallery.media, ui.view, navigation, onBack) }
            },
        )
    }
    if (isPreferences) {
        PreferencesDialog(
            view = ui.view,
            hasTrash = removal != null,
            onChange = gallery::view,
            onConnection = {
                isPreferences = false
                connection.edit()
            },
            onClose = { isPreferences = false },
        )
    }
    // An update does not interrupt viewing.
    if (viewing.item == null) offer()
    ExternalOpenDialog(external)
    if (removal != null) EditLayer(removal, state) { viewer.open(it) }
}

@Composable
private fun Waiting() = Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
