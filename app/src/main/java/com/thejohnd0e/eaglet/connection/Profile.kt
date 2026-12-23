package com.thejohnd0e.eaglet.connection

import kotlinx.serialization.Serializable

/** Connection settings without secrets. */
data class Profile(
    val id: String,
    val host: String,
    val port: Int,
    /** The local root on the PC, for example `D:\`. */
    val localRoot: String,
    /** The SMB share that [localRoot] corresponds to. */
    val share: String,
    /** An optional path inside the share. */
    val subdir: String,
)

/**
 * Connection secrets. Deliberately neither Parcelable nor java.io.Serializable: they cannot be put
 * into a screen's saved state. [toString] does not reveal any field.
 */
@Serializable
class Credentials(
    val token: String,
    val username: String,
    val domain: String,
    val password: String,
) {
    override fun toString(): String = "Credentials(***)"
}

data class SavedConnection(
    val profile: Profile,
    /** `null` when the device key is lost: the secrets have to be entered again. */
    val credentials: Credentials?,
)
