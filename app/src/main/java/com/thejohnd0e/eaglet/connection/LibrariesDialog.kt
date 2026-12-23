package com.thejohnd0e.eaglet.connection

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.thejohnd0e.eaglet.R
import com.thejohnd0e.eaglet.library.ConnectionException
import com.thejohnd0e.eaglet.library.LibraryChoice
import com.thejohnd0e.eaglet.library.LibrarySession
import com.thejohnd0e.eaglet.library.Problem
import com.thejohnd0e.eaglet.library.SessionRef
import com.thejohnd0e.eaglet.library.SwitchResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface LibrariesStep {
    data object Loading : LibrariesStep

    data class Choosing(val ref: SessionRef, val libraries: List<LibraryChoice>) : LibrariesStep

    data class Opening(val name: String) : LibrariesStep

    data class Failed(val problem: Problem) : LibrariesStep

    data class Message(@param:StringRes val text: Int, val name: String) : LibrariesStep
}

class LibrariesViewModel(private val session: LibrarySession) : ViewModel() {
    private val mutableStep = MutableStateFlow<LibrariesStep?>(null)
    val step: StateFlow<LibrariesStep?> = mutableStep.asStateFlow()

    fun open(ref: SessionRef) {
        if (mutableStep.value != null) return
        mutableStep.value = LibrariesStep.Loading
        viewModelScope.launch {
            val next = try {
                session.libraries(ref)?.let { LibrariesStep.Choosing(ref, it) }
            } catch (e: ConnectionException) {
                LibrariesStep.Failed(e.problem)
            }
            // The dialog may have been closed while the list was read.
            mutableStep.compareAndSet(LibrariesStep.Loading, next)
        }
    }

    /** A switch that has begun cannot be dismissed: Eagle is already opening the library. */
    fun close() {
        if (mutableStep.value !is LibrariesStep.Opening) mutableStep.value = null
    }

    fun choose(library: LibraryChoice) {
        val asked = mutableStep.value as? LibrariesStep.Choosing ?: return
        if (library.isCurrent) return close()
        mutableStep.value = LibrariesStep.Opening(library.name)
        viewModelScope.launch {
            mutableStep.value = when (session.switchTo(asked.ref, library.path)) {
                SwitchResult.DONE -> null
                SwitchResult.BUSY -> LibrariesStep.Message(R.string.libraries_busy, library.name)
                SwitchResult.REFUSED -> LibrariesStep.Message(R.string.libraries_refused, library.name)
                SwitchResult.UNKNOWN -> LibrariesStep.Message(R.string.libraries_unknown, library.name)
            }
        }
    }
}

@Composable
internal fun LibrariesDialog(vm: LibrariesViewModel) {
    val step by vm.step.collectAsStateWithLifecycle()
    val current = step ?: return
    AlertDialog(
        onDismissRequest = vm::close,
        title = { Text(stringResource(R.string.libraries_title)) },
        text = {
            when (current) {
                LibrariesStep.Loading -> Progress(stringResource(R.string.gallery_loading))
                is LibrariesStep.Opening -> Progress(stringResource(R.string.libraries_opening, current.name))
                is LibrariesStep.Failed -> Text(problemText(current.problem))
                is LibrariesStep.Message -> Text(stringResource(current.text, current.name))
                is LibrariesStep.Choosing -> Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        stringResource(if (current.libraries.size > 1) R.string.libraries_warning else R.string.libraries_single),
                        Modifier.padding(bottom = 8.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    current.libraries.forEach { library ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .selectable(library.isCurrent, role = Role.RadioButton) { vm.choose(library) },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(library.isCurrent, null, Modifier.padding(end = 12.dp))
                            Text(library.name)
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (current !is LibrariesStep.Opening) TextButton(vm::close) { Text(stringResource(R.string.action_close)) }
        },
    )
}

@Composable
private fun Progress(text: String) = Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
    CircularProgressIndicator()
    Text(text)
}
