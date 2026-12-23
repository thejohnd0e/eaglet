package com.thejohnd0e.eaglet.trash

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.thejohnd0e.eaglet.R
import com.thejohnd0e.eaglet.connection.problemText
import com.thejohnd0e.eaglet.gallery.JustifiedGrid
import com.thejohnd0e.eaglet.gallery.PickedBar
import com.thejohnd0e.eaglet.gallery.PreviewTile
import com.thejohnd0e.eaglet.gallery.Toolbar
import com.thejohnd0e.eaglet.gallery.filesText
import com.thejohnd0e.eaglet.gallery.justifiedState
import com.thejohnd0e.eaglet.library.ConnectionState
import com.thejohnd0e.eaglet.library.ViewOptions
import com.thejohnd0e.eaglet.media.MediaLoader

/** Eagle's trash: a tap picks a file, picked files can be restored. Nothing can be deleted for good from here. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TrashScreen(
    vm: TrashViewModel,
    state: ConnectionState.Ready,
    media: MediaLoader,
    view: ViewOptions,
    navigation: @Composable () -> Unit,
    onBack: () -> Unit,
) {
    val ui by vm.bin.collectAsStateWithLifecycle()
    LaunchedEffect(state.ref) { vm.openBin(state.ref) }
    BackHandler { if (ui.picked.isNotEmpty()) vm.clearInBin() else onBack() }
    val ref = ui.ref
    val problem = ui.problem
    val summary = when {
        ui.isLoading && ui.items.isEmpty() -> stringResource(R.string.gallery_loading)
        ui.items.isEmpty() -> state.libraryName
        else -> stringResource(R.string.bin_summary, state.libraryName, stringResource(filesText(ui.items.size), ui.items.size))
    }
    Column(Modifier.fillMaxSize()) {
        if (ui.picked.isNotEmpty()) {
            PickedBar(ui.picked.size, vm::clearInBin) {
                TextButton(vm::restorePicked, Modifier.heightIn(min = 48.dp), enabled = state.problem == null) {
                    Text(stringResource(R.string.bin_restore))
                }
            }
        } else {
            Toolbar(navigation, stringResource(R.string.bin_title), summary)
        }
        if (problem != null) {
            Text(
                stringResource(R.string.gallery_load_failed, problemText(problem)),
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        PullToRefreshBox(ui.isLoading && ui.items.isNotEmpty(), { vm.openBin(state.ref) }, Modifier.fillMaxWidth().weight(1f)) {
            if (ui.items.isEmpty() || ref == null) {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (ui.isLoading) CircularProgressIndicator() else if (problem == null) Text(stringResource(R.string.bin_empty), textAlign = TextAlign.Center)
                }
            } else {
                JustifiedGrid(ui.items, remember { justifiedState() }, view) { item, size ->
                    val toggle = { vm.toggleInBin(item.id) }
                    PreviewTile(media, ref, item, size, attempt = 0, isPicked = item.id in ui.picked, onLongClick = toggle, view = view, onClick = toggle)
                }
            }
        }
    }
}
