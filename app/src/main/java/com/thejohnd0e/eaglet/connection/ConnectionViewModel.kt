package com.thejohnd0e.eaglet.connection

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.thejohnd0e.eaglet.library.ConnectionException
import com.thejohnd0e.eaglet.library.ConnectionState
import com.thejohnd0e.eaglet.library.LibrarySession
import com.thejohnd0e.eaglet.library.SessionRef
import java.util.UUID
import kotlinx.coroutines.launch

/** The fields live in process memory: they survive rotation, and secrets never enter the saved state. */
class ConnectionForm {
    val host = TextFieldState()
    val port = TextFieldState("41595")
    val token = TextFieldState()
    val localRoot = TextFieldState()
    val share = TextFieldState()
    val subdir = TextFieldState()
    val username = TextFieldState()
    val domain = TextFieldState()
    val password = TextFieldState()
}

class ConnectionViewModel(private val session: LibrarySession) : ViewModel() {
    val state = session.state
    val form = ConnectionForm()

    var errors by mutableStateOf(emptySet<ProfileField>())
        private set
    private var saved by mutableStateOf<SavedConnection?>(null)

    init {
        viewModelScope.launch {
            session.state.collect { if (it is ConnectionState.Input && it.steps.isEmpty()) fill(it.saved) }
        }
        viewModelScope.launch { session.start() }
    }

    /** Secrets entered for the previous host are not sent to another one. */
    val stored: Credentials? get() = saved?.takeIf { it.profile.host == form.host.value() }?.credentials

    fun check() {
        val known = stored
        val profile = Profile(
            id = saved?.profile?.id ?: UUID.randomUUID().toString(),
            host = form.host.value(),
            port = form.port.value().toIntOrNull() ?: 0,
            localRoot = form.localRoot.value(),
            share = form.share.value(),
            subdir = form.subdir.value(),
        )
        errors = validate(profile).map { it.field }.toSet()
        if (errors.isNotEmpty()) return
        val credentials = Credentials(
            token = form.token.value().ifEmpty { known?.token.orEmpty() },
            username = form.username.value(),
            domain = form.domain.value(),
            password = form.password.text.toString().ifEmpty { known?.password.orEmpty() },
        )
        viewModelScope.launch {
            try {
                session.connect(profile, credentials)
                form.token.clearText()
                form.password.clearText()
            } catch (_: ConnectionException) {
                // The reason is already in the session's state.
            }
        }
    }

    fun edit() = run { session.edit() }

    fun cancelEdit() = run { session.cancelEdit() }

    fun retry() = run { session.retry() }

    fun forget() = run { session.forget() }

    fun allowUnverified(ref: SessionRef) = run { session.allowUnverified(ref) }

    private fun run(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }

    private fun fill(connection: SavedConnection?) {
        saved = connection
        errors = emptySet()
        val profile = connection?.profile
        form.host.setTextAndPlaceCursorAtEnd(profile?.host.orEmpty())
        form.port.setTextAndPlaceCursorAtEnd((profile?.port ?: 41595).toString())
        form.localRoot.setTextAndPlaceCursorAtEnd(profile?.localRoot.orEmpty())
        form.share.setTextAndPlaceCursorAtEnd(profile?.share.orEmpty())
        form.subdir.setTextAndPlaceCursorAtEnd(profile?.subdir.orEmpty())
        form.username.setTextAndPlaceCursorAtEnd(connection?.credentials?.username.orEmpty())
        form.domain.setTextAndPlaceCursorAtEnd(connection?.credentials?.domain.orEmpty())
        form.token.clearText()
        form.password.clearText()
    }

    private fun TextFieldState.value() = text.toString().trim()
}
