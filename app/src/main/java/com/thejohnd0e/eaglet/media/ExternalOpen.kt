package com.thejohnd0e.eaglet.media

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.thejohnd0e.eaglet.R
import com.thejohnd0e.eaglet.connection.problemText
import com.thejohnd0e.eaglet.eagle.Item
import com.thejohnd0e.eaglet.library.SessionRef
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

fun exportUri(context: Context, file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)

/** The owner picks the app. It may only read, and only this copy. */
fun viewIntent(uri: Uri, mime: String): Intent =
    Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

/** Copying survives screen rotation. */
class ExternalViewModel(private val exports: ExportStore) : ViewModel() {
    private val mutableState = MutableStateFlow<ExportState?>(null)
    private var job: Job? = null

    val state: StateFlow<ExportState?> = mutableState.asStateFlow()

    fun open(ref: SessionRef, item: Item) {
        if (job?.isActive == true) return
        mutableState.value = ExportState.Copying(0, item.size)
        job = viewModelScope.launch {
            exports.prepare(ref, item).collect { mutableState.value = it.takeIf { state -> state != ExportState.Outdated } }
        }
    }

    fun close() {
        job?.cancel()
        mutableState.value = null
    }

    fun failed() {
        mutableState.value = NO_PROGRAM
    }

    internal companion object {
        /** Told apart from a write failure by reference. */
        val NO_PROGRAM = ExportState.Failed(null)
    }
}

/** The copying progress, starting the app and the reasons for a refusal. */
@Composable
internal fun ExternalOpenDialog(vm: ExternalViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    when (val current = state) {
        null, ExportState.Outdated -> Unit
        is ExportState.Copying -> AlertDialog(
            onDismissRequest = vm::close,
            title = { Text(stringResource(R.string.export_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.export_text))
                    val total = current.total
                    if (total != null && total > 0) {
                        LinearProgressIndicator({ (current.copied.toFloat() / total).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
            },
            confirmButton = { TextButton(vm::close) { Text(stringResource(R.string.action_cancel)) } },
        )
        is ExportState.Ready -> LaunchedEffect(current) {
            try {
                context.startActivity(viewIntent(exportUri(context, current.file), current.mime))
                vm.close()
            } catch (_: ActivityNotFoundException) {
                vm.failed()
            }
        }
        ExportState.NoSpace -> Refusal(stringResource(R.string.export_no_space), vm::close)
        is ExportState.Failed -> Refusal(
            when {
                current === ExternalViewModel.NO_PROGRAM -> stringResource(R.string.export_no_program)
                current.problem != null -> stringResource(R.string.viewer_failed, problemText(current.problem))
                else -> stringResource(R.string.export_not_saved)
            },
            vm::close,
        )
    }
}

@Composable
private fun Refusal(text: String, onClose: () -> Unit) = AlertDialog(
    onDismissRequest = onClose,
    title = { Text(stringResource(R.string.export_refused)) },
    text = { Text(text) },
    confirmButton = { TextButton(onClose) { Text(stringResource(R.string.action_close)) } },
)
