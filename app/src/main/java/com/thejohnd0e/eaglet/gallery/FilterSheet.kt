package com.thejohnd0e.eaglet.gallery

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.thejohnd0e.eaglet.R
import com.thejohnd0e.eaglet.library.Facet
import com.thejohnd0e.eaglet.library.Facets
import com.thejohnd0e.eaglet.library.facets
import com.thejohnd0e.eaglet.library.fold
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TAGS_WITHOUT_SEARCH = 15

/** A choice applies at once, and the list under the panel changes with it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FilterSheet(vm: GalleryViewModel, ui: GalleryState, onClose: () -> Unit) {
    val all = ui.all
    val options by produceState(Facets(emptyList(), emptyList()), all) {
        value = withContext(Dispatchers.Default) { facets(all) }
    }
    val find = rememberTextFieldState()
    val wanted = fold(find.text.toString().trim())
    val tags = options.tags.withSelected(ui.selection.tags).filter { wanted.isEmpty() || wanted in fold(it.name) }

    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))) {
        LazyColumn(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.filters),
                        Modifier.weight(1f).semantics { heading() },
                        style = MaterialTheme.typography.titleLarge,
                    )
                    if (ui.selection.hasFilters) {
                        TextButton(vm::resetFilters, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.filters_reset)) }
                    }
                }
            }
            item { Section(stringResource(R.string.filters_types)) }
            item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    options.extensions.withSelected(ui.selection.extensions).forEach { option ->
                        FilterChip(
                            selected = option.name in ui.selection.extensions,
                            onClick = { vm.toggleExtension(option.name) },
                            label = { Text("${option.name.uppercase()} · ${option.count}") },
                        )
                    }
                }
            }
            item { Section(stringResource(R.string.filters_tags)) }
            if (options.tags.size > TAGS_WITHOUT_SEARCH) {
                item {
                    OutlinedTextField(
                        state = find,
                        placeholder = { Text(stringResource(R.string.filters_find_tag)) },
                        lineLimits = TextFieldLineLimits.SingleLine,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else if (options.tags.isEmpty()) {
                item { Text(stringResource(R.string.filters_no_tags), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            items(tags, key = { it.name }) { option ->
                val isSelected = option.name in ui.selection.tags
                Row(
                    Modifier.fillMaxWidth().toggleable(isSelected, role = Role.Checkbox) { vm.toggleTag(option.name) }.heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(isSelected, onCheckedChange = null, Modifier.padding(end = 12.dp))
                    Text(option.name, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(option.count.toString(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** A chosen value may be gone after a refresh, but it must still be possible to clear it. */
private fun List<Facet>.withSelected(selected: Set<String>): List<Facet> {
    val names = mapTo(HashSet()) { it.name }
    return selected.filter { it !in names }.map { Facet(it, 0) } + this
}

@Composable
private fun Section(title: String) = Text(
    title,
    Modifier.padding(top = 16.dp, bottom = 8.dp).semantics { heading() },
    style = MaterialTheme.typography.titleMedium,
)
