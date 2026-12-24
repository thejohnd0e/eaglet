package com.thejohnd0e.eaglet.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.thejohnd0e.eaglet.R
import com.thejohnd0e.eaglet.library.ViewOptions

/** What is not about the look of the grid: the connection and how files are deleted. */
@Composable
internal fun PreferencesDialog(
    view: ViewOptions,
    /** `false` when nothing can be deleted in this build. */
    hasTrash: Boolean,
    onChange: (ViewOptions) -> Unit,
    onConnection: () -> Unit,
    onClose: () -> Unit,
) = AlertDialog(
    onDismissRequest = onClose,
    title = { Text(stringResource(R.string.action_settings)) },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onConnection).padding(vertical = 8.dp)) {
                Text(stringResource(R.string.settings_connection), color = MaterialTheme.colorScheme.onSurface)
                Text(stringResource(R.string.settings_connection_note), style = MaterialTheme.typography.bodySmall)
            }
            if (hasTrash) {
                SwitchRow(R.string.settings_trash_at_once, R.string.settings_trash_at_once_note, view.trashesAtOnce) {
                    onChange(view.copy(trashesAtOnce = it))
                }
            }
        }
    },
    confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.action_close)) } },
)

@Composable
internal fun SwitchRow(@StringRes title: Int, @StringRes note: Int, isOn: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(isOn, role = Role.Switch, onValueChange = onChange).padding(vertical = 8.dp),
    Arrangement.spacedBy(12.dp),
    Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(stringResource(title), color = MaterialTheme.colorScheme.onSurface)
        Text(stringResource(note), style = MaterialTheme.typography.bodySmall)
    }
    Switch(checked = isOn, onCheckedChange = null)
}
