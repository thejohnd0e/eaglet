package com.thejohnd0e.eaglet.connection

import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

interface ConnectionStore {
    suspend fun load(): SavedConnection?

    /** To be called after a successful connection check. */
    suspend fun saveChecked(profile: Profile, credentials: Credentials)

    suspend fun forget()

    /** Whether the owner allowed showing a library whose folder protection cannot be checked. */
    suspend fun isUnverifiedAllowed(library: String): Boolean

    suspend fun allowUnverified(library: String)
}

/** The only connection profile. The settings and the encrypted block are written in one DataStore edit. */
class ProfileStore(private val store: DataStore<Preferences>, private val secrets: SecretStore) : ConnectionStore {

    override suspend fun load(): SavedConnection? = withContext(Dispatchers.IO) {
        val saved = store.data.first()
        val profile = Profile(
            id = saved[ID] ?: return@withContext null,
            host = saved[HOST] ?: return@withContext null,
            port = saved[PORT] ?: return@withContext null,
            localRoot = saved[LOCAL_ROOT] ?: return@withContext null,
            share = saved[SHARE] ?: return@withContext null,
            subdir = saved[SUBDIR] ?: return@withContext null,
        )
        if (validate(profile).isNotEmpty()) return@withContext null
        SavedConnection(profile, saved[SECRET]?.let { open(it, profile) })
    }

    /** Secrets are given out only for the host they were entered for. */
    suspend fun credentialsFor(host: String): Credentials? =
        load()?.takeIf { it.profile.host == host }?.credentials

    override suspend fun saveChecked(profile: Profile, credentials: Credentials) {
        val errors = validate(profile)
        require(errors.isEmpty()) { "Invalid profile fields: ${errors.map { it.field }}" }
        withContext(Dispatchers.IO) {
            val sealed = secrets.encrypt(Json.encodeToString(credentials).toByteArray(), profile.context())
            store.edit {
                val allowed = it[ALLOWED].takeIf { _ -> it[ID] == profile.id && it[HOST] == profile.host }
                it.clear()
                if (allowed != null) it[ALLOWED] = allowed
                it[ID] = profile.id
                it[HOST] = profile.host
                it[PORT] = profile.port
                it[LOCAL_ROOT] = profile.localRoot
                it[SHARE] = profile.share
                it[SUBDIR] = profile.subdir
                it[SECRET] = Base64.encodeToString(sealed, Base64.NO_WRAP)
            }
        }
    }

    override suspend fun isUnverifiedAllowed(library: String): Boolean = library in store.data.first()[ALLOWED].orEmpty()

    override suspend fun allowUnverified(library: String) {
        store.edit { it[ALLOWED] = it[ALLOWED].orEmpty() + library }
    }

    override suspend fun forget() {
        withContext(Dispatchers.IO) {
            store.edit { it.clear() }
            secrets.deleteKey()
        }
    }

    private fun open(sealed: String, profile: Profile): Credentials? = try {
        secrets.decrypt(Base64.decode(sealed, Base64.NO_WRAP), profile.context())
            ?.let { Json.decodeFromString<Credentials>(it.decodeToString()) }
    } catch (_: IllegalArgumentException) {
        // Damaged Base64 or JSON. The exception's text is not reported: it may hold the block's contents.
        null
    }

    private fun Profile.context() = "$id|$host"

    private companion object {
        val ID = stringPreferencesKey("id")
        val HOST = stringPreferencesKey("host")
        val PORT = intPreferencesKey("port")
        val LOCAL_ROOT = stringPreferencesKey("local_root")
        val SHARE = stringPreferencesKey("share")
        val SUBDIR = stringPreferencesKey("subdir")
        val SECRET = stringPreferencesKey("secret")
        val ALLOWED = stringSetPreferencesKey("unverified_allowed")
    }
}
