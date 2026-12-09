package moe.antimony.hoshi.features.samazama

import android.content.Context
import android.content.Intent
import androidx.core.content.IntentCompat
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.antimony.hoshi.features.sync.GoogleDriveBrowserAuthActivity

data class SamazamaAccount(val serverUrl: String, val signedIn: Boolean)

/**
 * Owns the samazama sign-in session. Tokens live under `noBackupFilesDir` and
 * never enter diagnostics; sign-in runs Convex Auth's Google flow in a browser
 * tab and returns through `hoshi://samazama/oauth`.
 */
@Singleton
class SamazamaAuth internal constructor(
    private val context: Context,
    private val dataStore: DataStore<Preferences>,
    private val client: SamazamaClient,
    private val now: () -> Long = System::currentTimeMillis,
) {
    @Inject constructor(
        @ApplicationContext context: Context,
        client: SamazamaClient,
    ) : this(
        context,
        PreferenceDataStoreFactory.create {
            context.noBackupFilesDir.resolve("hoshi-samazama-auth.preferences_pb")
        },
        client,
    )

    private val mutex = Mutex()
    private val serverUrlKey = stringPreferencesKey("serverUrl")
    private val accessTokenKey = stringPreferencesKey("accessToken")
    private val refreshTokenKey = stringPreferencesKey("refreshToken")
    private val refreshTokenExpiresAtKey = longPreferencesKey("refreshTokenExpiresAt")
    private val pendingStateKey = stringPreferencesKey("pendingSignInState")

    val account: Flow<SamazamaAccount> = dataStore.data.map { preferences ->
        SamazamaAccount(
            serverUrl = preferences.serverUrl(),
            signedIn = preferences.signedIn(),
        )
    }

    /** Changes the server; only allowed while signed out. Returns false for an invalid URL. */
    suspend fun setServerUrl(input: String): Boolean = mutex.withLock {
        val normalized = normalizeSamazamaServerUrl(input) ?: return@withLock false
        dataStore.edit { preferences ->
            check(!preferences.signedIn()) { "Sign out before changing the samazama server" }
            if (normalized == DefaultSamazamaServerUrl) preferences.remove(serverUrlKey) else preferences[serverUrlKey] = normalized
        }
        true
    }

    /** Starts sign-in on the server and returns an Intent that opens it in a browser tab. */
    suspend fun authorizationIntent(): Intent = mutex.withLock {
        val serverUrl = dataStore.data.first().serverUrl()
        val start = client.startGoogleSignIn(serverUrl)
        dataStore.edit { it[pendingStateKey] = start.state }
        Intent(context, GoogleDriveBrowserAuthActivity::class.java)
            .putExtra(GoogleDriveBrowserAuthActivity.AuthorizationUri, start.url)
    }

    suspend fun cancelAuthorization() = mutex.withLock {
        dataStore.edit { it.remove(pendingStateKey) }
        Unit
    }

    /** Completes sign-in from the browser tab's result Intent. */
    suspend fun accept(intent: Intent?) = mutex.withLock {
        val preferences = dataStore.data.first()
        val state = preferences[pendingStateKey]
        dataStore.edit { it.remove(pendingStateKey) }
        intent?.let { IntentCompat.getSerializableExtra(it, GoogleDriveBrowserAuthActivity.AuthorizationError, Exception::class.java) }
            ?.let { throw it }
        val redirect = intent?.dataString?.let(::parseSamazamaSignInRedirect)
            ?: throw SamazamaServerException("Sign-in did not return to Hoshi")
        val code = when (redirect) {
            is SamazamaSignInRedirect.Code -> redirect.code
            is SamazamaSignInRedirect.Error -> {
                if (redirect.error == "access_denied") throw SamazamaSignInCancelledException()
                throw SamazamaServerException("Sign-in failed: ${redirect.error}")
            }
        }
        if (state == null) throw SamazamaServerException("Sign-in expired; try again")
        val tokens = client.completeGoogleSignIn(preferences.serverUrl(), code, state)
        dataStore.edit {
            it[accessTokenKey] = tokens.accessToken
            it[refreshTokenKey] = tokens.refreshToken
            it[refreshTokenExpiresAtKey] = tokens.refreshTokenExpiresAt
        }
    }

    /**
     * Forgets the local session first, then ends it on the server. A failed
     * server call leaves the device signed out and is reported to the caller.
     */
    suspend fun signOut() {
        val (serverUrl, refreshToken) = mutex.withLock {
            val preferences = dataStore.data.first()
            dataStore.edit {
                it.remove(accessTokenKey)
                it.remove(refreshTokenKey)
                it.remove(refreshTokenExpiresAtKey)
                it.remove(pendingStateKey)
            }
            preferences.serverUrl() to preferences[refreshTokenKey]
        }
        refreshToken?.let { client.signOut(serverUrl, it) }
    }

    private fun Preferences.serverUrl(): String = this[serverUrlKey] ?: DefaultSamazamaServerUrl

    private fun Preferences.signedIn(): Boolean =
        this[refreshTokenKey] != null && (this[refreshTokenExpiresAtKey] ?: 0L) > now()
}

/** The person declined sign-in in the browser; not an error to report. */
class SamazamaSignInCancelledException : Exception("Sign-in was cancelled")
