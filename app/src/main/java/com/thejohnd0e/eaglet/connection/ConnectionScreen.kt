package com.thejohnd0e.eaglet.connection

import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.thejohnd0e.eaglet.R
import com.thejohnd0e.eaglet.library.CheckResult
import com.thejohnd0e.eaglet.library.CheckStep
import com.thejohnd0e.eaglet.library.ConnectionState
import com.thejohnd0e.eaglet.library.Problem

@Composable
fun ConnectionScreen(vm: ConnectionViewModel, state: ConnectionState, onAbout: (() -> Unit)? = null) {
    val input = state as? ConnectionState.Input
    val steps = input?.steps ?: (state as? ConnectionState.Checking)?.steps.orEmpty()
    val form = vm.form
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val scroll = rememberScrollState()

    SecureWindow()
    BackHandler(enabled = input?.canCancel == true) { vm.cancelEdit() }
    LaunchedEffect(steps.size, scroll.maxValue) { if (steps.isNotEmpty()) scroll.animateScrollTo(scroll.maxValue) }

    Column(
        modifier = Modifier.safeDrawingPadding().verticalScroll(scroll).padding(24.dp).widthIn(max = 560.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Title(R.string.connection_title)
        Text(stringResource(R.string.connection_intro))
        Text(stringResource(R.string.connection_http_warning), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Field(form.host, R.string.field_host, vm.error(ProfileField.HOST, R.string.error_host), keyboard = KeyboardType.Decimal)
        Field(form.port, R.string.field_port, vm.error(ProfileField.PORT, R.string.error_port), keyboard = KeyboardType.Number)
        SecretField(form.token, R.string.field_token, isSaved = !vm.stored?.token.isNullOrEmpty(), hint = R.string.hint_token)
        Field(form.localRoot, R.string.field_local_root, vm.error(ProfileField.LOCAL_ROOT, R.string.error_local_root), R.string.hint_local_root)
        Field(form.share, R.string.field_share, vm.error(ProfileField.SHARE, R.string.error_share))
        Field(form.subdir, R.string.field_subdir, vm.error(ProfileField.SUBDIR, R.string.error_subdir))
        Field(form.username, R.string.field_username)
        Field(form.domain, R.string.field_domain)
        SecretField(form.password, R.string.field_password, isSaved = !vm.stored?.password.isNullOrEmpty())
        Button(
            onClick = {
                focus.clearFocus()
                keyboard?.hide()
                vm.check()
            },
            enabled = input != null,
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(stringResource(if (input != null) R.string.connection_check else R.string.connection_checking))
        }
        Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(8.dp)) {
            steps.forEach { StepResult(it) }
        }
        if (input?.canCancel == true) {
            TextButton(onClick = vm::cancelEdit, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.action_cancel)) }
        }
        if (input?.saved != null) ForgetButton(vm::forget)
        AboutButton(onAbout)
    }
}

/** The profile is saved but the library is not available. */
@Composable
fun UnavailableScreen(
    problem: Problem,
    onRetry: () -> Unit,
    onSettings: () -> Unit,
    onForget: () -> Unit,
    onAbout: (() -> Unit)? = null,
) = Message {
    Title(R.string.unavailable_title)
    Text(sentence(problem))
    Button(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.action_retry)) }
    TextButton(onClick = onSettings, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.action_settings)) }
    ForgetButton(onForget)
    AboutButton(onAbout)
}

/** Folder protection cannot be checked: nothing is shown until the owner allows it. */
@Composable
fun BlockedScreen(
    libraryName: String,
    onRetry: () -> Unit,
    onAllow: () -> Unit,
    onSettings: () -> Unit,
    onAbout: (() -> Unit)? = null,
) = Message {
    var asking by rememberSaveable { mutableStateOf(false) }
    Text(
        stringResource(R.string.blocked_title, libraryName),
        style = MaterialTheme.typography.headlineMedium,
        modifier = Modifier.semantics { heading() },
    )
    Text(stringResource(R.string.blocked_text))
    Button(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.action_check_again)) }
    TextButton(onClick = { asking = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.blocked_allow)) }
    TextButton(onClick = onSettings, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.action_settings)) }
    AboutButton(onAbout)
    if (asking) {
        Confirm(R.string.blocked_question, R.string.blocked_consequence, R.string.blocked_allow, onAllow) { asking = false }
    }
}

@Composable
private fun Message(content: @Composable ColumnScope.() -> Unit) = Column(
    modifier = Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp).widthIn(max = 560.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
    content = content,
)

@Composable
private fun Title(@StringRes text: Int) = Text(
    stringResource(text),
    style = MaterialTheme.typography.headlineMedium,
    modifier = Modifier.semantics { heading() },
)

@Composable
private fun StepResult(result: CheckResult) {
    val name = stringResource(
        when (result.step) {
            CheckStep.EAGLE -> R.string.step_eagle
            CheckStep.PATH -> R.string.step_path
            CheckStep.FILES -> R.string.step_files
        },
    )
    val problem = result.problem
    if (problem == null) {
        Text(stringResource(R.string.step_ok, name))
    } else {
        Text(stringResource(R.string.step_failed, name, problemText(problem)), color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun sentence(problem: Problem) = problemText(problem).replaceFirstChar(Char::titlecase)

@Composable
internal fun problemText(problem: Problem) = stringResource(
    when (problem) {
        Problem.COMPUTER_SILENT -> R.string.problem_computer_silent
        Problem.EAGLE_CLOSED -> R.string.problem_eagle_closed
        Problem.TOKEN_REJECTED -> R.string.problem_token_rejected
        Problem.EAGLE_ERROR -> R.string.problem_eagle_error
        Problem.OUTSIDE_SHARE -> R.string.problem_outside_share
        Problem.SMB_SILENT -> R.string.problem_smb_silent
        Problem.SMB_LOGIN -> R.string.problem_smb_login
        Problem.SMB_DENIED -> R.string.problem_smb_denied
        Problem.SMB_MISSING -> R.string.problem_smb_missing
        Problem.SMB_LINK -> R.string.problem_smb_link
        Problem.SMB_ERROR -> R.string.problem_smb_error
    },
)

/** Also here, because a newer version may be what fixes the connection. */
@Composable
private fun AboutButton(onAbout: (() -> Unit)?) {
    if (onAbout == null) return
    TextButton(onClick = onAbout, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.about_title)) }
}

@Composable
private fun ForgetButton(onForget: () -> Unit) {
    var asking by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { asking = true }, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(stringResource(R.string.action_forget), color = MaterialTheme.colorScheme.error)
    }
    if (asking) ForgetDialog(onForget) { asking = false }
}

@Composable
internal fun ForgetDialog(onForget: () -> Unit, onClose: () -> Unit) =
    Confirm(R.string.forget_question, R.string.forget_consequence, R.string.action_forget, onForget, onClose)

@Composable
private fun Confirm(@StringRes title: Int, @StringRes text: Int, @StringRes action: Int, onConfirm: () -> Unit, onClose: () -> Unit) =
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(title)) },
        text = { Text(stringResource(text)) },
        confirmButton = {
            TextButton(
                onClick = {
                    onClose()
                    onConfirm()
                },
            ) { Text(stringResource(action)) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.action_cancel)) } },
    )

@Composable
private fun ConnectionViewModel.error(field: ProfileField, @StringRes text: Int): String? =
    if (field in errors) stringResource(text) else null

@Composable
private fun Field(
    state: TextFieldState,
    @StringRes label: Int,
    error: String? = null,
    @StringRes hint: Int? = null,
    keyboard: KeyboardType = KeyboardType.Text,
) = OutlinedTextField(
    state = state,
    label = { Text(stringResource(label)) },
    isError = error != null,
    supportingText = (error ?: hint?.let { stringResource(it) })?.let { { Text(it) } },
    keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false),
    lineLimits = TextFieldLineLimits.SingleLine,
    modifier = Modifier.fillMaxWidth(),
)

@Composable
private fun SecretField(state: TextFieldState, @StringRes label: Int, isSaved: Boolean, @StringRes hint: Int? = null) =
    OutlinedSecureTextField(
        state = state,
        label = { Text(stringResource(label)) },
        supportingText = (if (isSaved) R.string.field_secret_saved else hint)?.let { { Text(stringResource(it)) } },
        modifier = Modifier.fillMaxWidth(),
    )

/** Secrets must not get into a screenshot or the list of recent apps. */
@Composable
private fun SecureWindow() {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}
