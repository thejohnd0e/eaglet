package com.thejohnd0e.eaglet.gallery

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.thejohnd0e.eaglet.R
import com.thejohnd0e.eaglet.eagle.Item
import com.thejohnd0e.eaglet.library.SortKey
import com.thejohnd0e.eaglet.library.TileInfo
import com.thejohnd0e.eaglet.library.ViewOptions
import com.thejohnd0e.eaglet.library.addedAt
import com.thejohnd0e.eaglet.library.naturallyDescending
import com.thejohnd0e.eaglet.viewer.sizeText
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@StringRes
private fun title(key: SortKey) = when (key) {
    SortKey.ADDED -> R.string.sort_added
    SortKey.MODIFIED -> R.string.sort_modified
    SortKey.CREATED -> R.string.sort_created
    SortKey.NAME -> R.string.sort_name
    SortKey.EXTENSION -> R.string.sort_extension
    SortKey.SIZE -> R.string.sort_size
    SortKey.DIMENSIONS -> R.string.sort_dimensions
    SortKey.RATING -> R.string.sort_rating
    SortKey.DURATION -> R.string.sort_duration
    SortKey.RANDOM -> R.string.sort_random
}

/** Forward rather than ascending: for dates Eagle itself calls the order from new to old that. */
@StringRes
private fun direction(key: SortKey, descending: Boolean) = when (key) {
    SortKey.ADDED, SortKey.MODIFIED, SortKey.CREATED -> if (descending) R.string.order_newest else R.string.order_oldest
    SortKey.NAME, SortKey.EXTENSION -> if (descending) R.string.order_z_a else R.string.order_a_z
    else -> if (descending) R.string.order_largest else R.string.order_smallest
}

@Composable
internal fun sortText(key: SortKey, descending: Boolean): String = when (key) {
    SortKey.RANDOM -> stringResource(title(key))
    else -> stringResource(R.string.sort_summary, stringResource(title(key)), stringResource(direction(key, descending)))
}

@StringRes
private fun title(info: TileInfo) = when (info) {
    TileInfo.DIMENSIONS -> R.string.sort_dimensions
    TileInfo.SIZE -> R.string.sort_size
    TileInfo.TAGS -> R.string.filters_tags
    TileInfo.RATING -> R.string.sort_rating
    TileInfo.MODIFIED -> R.string.sort_modified
    TileInfo.CREATED -> R.string.sort_created
}

/** Eagle's view panel. On a wide screen it pops up at its button, on a narrow one from the bottom. Everything applies at once. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ViewPanel(vm: GalleryViewModel, ui: GalleryState, isOpen: Boolean, isPopup: Boolean, showsSlider: Boolean, onClose: () -> Unit) {
    if (isPopup) {
        DropdownMenu(isOpen, onClose) { ViewSettings(vm, ui, isPopup, showsSlider, Modifier.width(360.dp)) }
    } else if (isOpen) {
        ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))) {
            ViewSettings(vm, ui, isPopup, showsSlider, Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp))
        }
    }
}

@Composable
private fun ViewSettings(vm: GalleryViewModel, ui: GalleryState, isWide: Boolean, showsSlider: Boolean, modifier: Modifier) = Column(modifier.padding(horizontal = 16.dp)) {
    val view = ui.view
    val sort = ui.selection.sort
    if (showsSlider) {
        Setting(R.string.view_thumbnail) { SizeSlider(vm, ui, Modifier.width(220.dp)) }
    }
    Setting(R.string.view_sort) {
        Picker(SortKey.entries, sort, { stringResource(title(it)) }) { if (it != sort || it == SortKey.RANDOM) vm.sort(it, it.naturallyDescending) }
        if (sort != SortKey.RANDOM) {
            listOf(true to R.drawable.ic_descending, false to R.drawable.ic_ascending).forEach { (descending, icon) ->
                val isSelected = descending == ui.selection.descending
                IconButton({ vm.sort(sort, descending) }, Modifier.semantics { selected = isSelected }) {
                    val color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    Icon(painterResource(icon), stringResource(direction(sort, descending)), tint = color)
                }
            }
        }
    }
    HorizontalDivider(Modifier.padding(vertical = 4.dp))
    Option(R.string.view_name, view.showsName) { vm.view(view.copy(showsName = it)) }
    Option(R.string.view_info, view.showsInfo, { if (view.showsInfo) Picker(TileInfo.entries, view.info, { stringResource(title(it)) }) { vm.view(view.copy(info = it)) } }) {
        vm.view(view.copy(showsInfo = it))
    }
    Option(R.string.view_extension, view.showsExtension) { vm.view(view.copy(showsExtension = it)) }
    Option(R.string.view_label, view.showsLabel) { vm.view(view.copy(showsLabel = it)) }
    Option(R.string.view_annotation, view.showsAnnotation) { vm.view(view.copy(showsAnnotation = it)) }
    Option(R.string.view_subfolders, view.subfolders) { vm.view(view.copy(subfolders = it)) }
    if (isWide) {
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        Option(R.string.sidebar_show, view.showsSidebar) { vm.view(view.copy(showsSidebar = it)) }
        Option(R.string.sidebar_auto_hide, view.hidesSidebar) { vm.view(view.copy(hidesSidebar = it)) }
    }
}

/** The size slider with its buttons, like the one above Eagle's grid. */
@Composable
internal fun SizeSlider(vm: GalleryViewModel, ui: GalleryState, modifier: Modifier) = Row(modifier, verticalAlignment = Alignment.CenterVertically) {
    val view = ui.view
    val latest by rememberUpdatedState(view)
    val name = stringResource(R.string.view_size)
    fun step(by: Float) = vm.view(view.copy(size = (view.size + by).coerceIn(0f, 1f)))
    IconButton({ step(-0.1f) }) { Icon(painterResource(R.drawable.ic_minus), stringResource(R.string.size_smaller)) }
    Slider(
        value = view.size,
        onValueChange = { vm.view(view.copy(size = it), isFinal = false) },
        onValueChangeFinished = { vm.view(latest) },
        modifier = Modifier.weight(1f).semantics { contentDescription = name },
    )
    IconButton({ step(0.1f) }) { Icon(painterResource(R.drawable.ic_plus), stringResource(R.string.size_larger)) }
}

@Composable
private fun Setting(@StringRes text: Int, control: @Composable () -> Unit) = FlowRow(
    Modifier.fillMaxWidth().heightIn(min = 52.dp),
    horizontalArrangement = Arrangement.SpaceBetween,
    itemVerticalAlignment = Alignment.CenterVertically,
) {
    Text(stringResource(text), Modifier.padding(end = 12.dp))
    Row(verticalAlignment = Alignment.CenterVertically) { control() }
}

@Composable
private fun <T> Picker(options: List<T>, current: T, name: @Composable (T) -> String, onChoose: (T) -> Unit) {
    var isOpen by remember { mutableStateOf(false) }
    Box {
        TextButton({ isOpen = true }, Modifier.heightIn(min = 48.dp)) {
            Text(name(current), maxLines = 1)
            Icon(painterResource(R.drawable.ic_expand), null, Modifier.padding(start = 4.dp).size(16.dp))
        }
        DropdownMenu(isOpen, { isOpen = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(name(option)) },
                    trailingIcon = if (option == current) ({ Icon(painterResource(R.drawable.ic_check), null) }) else null,
                    onClick = {
                        isOpen = false
                        onChoose(option)
                    },
                )
            }
        }
    }
}

@Composable
private fun Option(@StringRes text: Int, isOn: Boolean, extra: @Composable () -> Unit = {}, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(isOn, role = Role.Switch, onValueChange = onChange).heightIn(min = 48.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(stringResource(text), Modifier.weight(1f).padding(end = 12.dp))
    extra()
    Switch(isOn, onCheckedChange = null, Modifier.padding(start = 8.dp))
}

/** The caption under a tile, as in Eagle: centred, with up to two lines of name. */
@Composable
internal fun Caption(item: Item, view: ViewOptions) = Column(
    Modifier.fillMaxWidth().padding(4.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
) {
    if (view.showsName) {
        Text(
            if (view.showsExtension) fileName(item) else item.name,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
    if (view.showsInfo) Detail(infoText(item, view.info))
    if (view.showsAnnotation) item.annotation.lineSequence().firstOrNull { it.isNotBlank() }?.let { Detail(it) }
}

@Composable
private fun Detail(text: String) = Text(
    text,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    style = MaterialTheme.typography.labelSmall,
    maxLines = 1,
    overflow = TextOverflow.Ellipsis,
)

private fun infoText(item: Item, info: TileInfo): String {
    fun date(time: Long?) = time?.let { SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.US).format(Date(it)) }
    val text = when (info) {
        TileInfo.DIMENSIONS -> if (item.width != null && item.height != null) "${item.width} × ${item.height}" else item.size?.let(::sizeText)
        TileInfo.SIZE -> item.size?.let(::sizeText)
        TileInfo.TAGS -> item.tags.joinToString(", ").ifEmpty { null }
        TileInfo.RATING -> item.star?.let { "★".repeat(it) }
        TileInfo.MODIFIED -> date(item.mtime ?: item.addedAt)
        TileInfo.CREATED -> date(item.btime ?: item.addedAt)
    }
    return text ?: "—"
}
