package com.thejohnd0e.eaglet.update

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.thejohnd0e.eaglet.R

/** The version, a check for updates with its settings, and links to the project. */
@Composable
fun AboutDialog(updater: Updater, onClose: () -> Unit) {
    val check by updater.state.collectAsStateWithLifecycle()
    val auto by updater.auto.collectAsStateWithLifecycle()
    val beta by updater.beta.collectAsStateWithLifecycle()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.about_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.about_version, updater.currentVersion))
                Check(updater, check)
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                SwitchRow(R.string.update_auto, R.string.update_auto_note, auto, updater::setAuto)
                SwitchRow(R.string.update_beta, R.string.update_beta_note, beta, updater::setBeta)
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Link(R.string.about_github, UpdateSources.REPOSITORY)
                Link(R.string.about_issues, UpdateSources.ISSUES)
                Link(R.string.about_license, UpdateSources.LICENSE)
                Text(
                    stringResource(R.string.about_privacy),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.action_close)) } },
    )
}

@Composable
private fun Check(updater: Updater, check: UpdateCheck) {
    val context = LocalContext.current
    val status = when (check) {
        UpdateCheck.Idle -> null
        UpdateCheck.Checking -> stringResource(R.string.connection_checking)
        is UpdateCheck.Downloading -> stringResource(R.string.update_downloading, check.version)
        UpdateCheck.Latest -> stringResource(R.string.update_latest)
        UpdateCheck.Failed -> stringResource(R.string.update_failed)
        is UpdateCheck.Ready -> stringResource(R.string.update_ready)
    }
    Column(Modifier.padding(vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
        if (check is UpdateCheck.Ready) {
            Button(onClick = { startInstall(context, updater, check.offer) }, Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.update_install_version, check.offer.version))
            }
        } else {
            val isBusy = check is UpdateCheck.Checking || check is UpdateCheck.Downloading
            OutlinedButton(onClick = updater::check, Modifier.heightIn(min = 48.dp), enabled = !isBusy) {
                Text(stringResource(R.string.update_check))
            }
        }
        if (status != null) Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        if (check is UpdateCheck.Downloading) {
            val percent = check.percent
            if (percent == null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun SwitchRow(@StringRes title: Int, @StringRes note: Int, isOn: Boolean, onChange: (Boolean) -> Unit) = Row(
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

/** The address is also written under the title: a device may have no browser. */
@Composable
private fun Link(@StringRes title: Int, url: String) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { openLink(context, url) }.padding(vertical = 8.dp)) {
        Text(stringResource(title), color = MaterialTheme.colorScheme.primary)
        Text(url.removePrefix("https://"), style = MaterialTheme.typography.bodySmall)
    }
}

private fun openLink(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.about_no_browser, Toast.LENGTH_LONG).show()
    }
}

/** Installs [offer]; when Android first wants the permission for it, [updater] remembers to go on after that. */
fun startInstall(context: Context, updater: Updater, offer: UpdateOffer) {
    val isStarted = installUpdate(context, offer, onPermissionAsked = { updater.awaitPermission(offer) })
    if (!isStarted) Toast.makeText(context, R.string.update_install_failed, Toast.LENGTH_LONG).show()
}

/** Asks once a newer version is downloaded and checked. */
@Composable
fun UpdateOfferDialog(updater: Updater) {
    val offer by updater.offer.collectAsStateWithLifecycle()
    val shown = offer ?: return
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = { updater.later(shown) },
        title = { Text(stringResource(R.string.update_title)) },
        text = { Text(stringResource(R.string.update_text, shown.version)) },
        confirmButton = {
            TextButton(
                onClick = {
                    updater.later(shown)
                    startInstall(context, updater, shown)
                },
            ) { Text(stringResource(R.string.update_install)) }
        },
        dismissButton = { TextButton(onClick = { updater.later(shown) }) { Text(stringResource(R.string.update_later)) } },
    )
}
