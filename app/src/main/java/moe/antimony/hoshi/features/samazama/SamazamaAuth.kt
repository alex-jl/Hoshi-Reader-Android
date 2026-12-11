package moe.antimony.hoshi.features.samazama

import android.content.Context
import android.content.Intent
import androidx.core.content.IntentCompat
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import moe.antimony.hoshi.features.sync.GoogleDriveBrowserAuthActivity

data class SamazamaAccount(val serverUrl: String, val signedIn: Boolean, val reportProgress: Boolean = true)

/** The device has no usable samazama session. */
class SamazamaSignedOutException : Exception("Not signed in to samazama")

/**
 * Owns the samazama sign-in session. Tokens live under `noBackupFilesDir` and
 * never enter diagnostics; sign-in runs Convex Auth's Google flow in a browser
 * tab and returns through `hoshi://samazama/oauth`.
 */
@Singleton
class SamazamaAuth internal constructor(
    private val newAuthorizationIntent: (url: String) -> Intent,
    private val dataStore: DataStore<Preferences>,
    private val client: SamazamaClient,
    private val now: () -> Long = System::currentTimeMillis,
) {
    @Inject constructor(
        @ApplicationContext context: Context,
        client: SamazamaClient,
    ) : this(
        { url ->
            Intent(context, GoogleDriveBrowserAuthActivity::class.java)
                .putExtra(GoogleDriveBrowserAuthActivity.AuthorizationUri, url)
        },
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
    private val reportProgressKey = booleanPreferencesKey("reportProgress")

    val account: Flow<SamazamaAccount> = dataStore.data.map { preferences ->
        SamazamaAccount(
            serverUrl = preferences.serverUrl(),
            signedIn = preferences.signedIn(),
            reportProgress = preferences[reportProgressKey] ?: true,
        )
    }

    suspend fun setReportProgress(enabled: Boolean) {
        dataStore.edit { it[reportProgressKey] = enabled }
    }

    /** The progress last sent for this Bookmeter book in the current session. */
    internal suspend fun sentProgress(bookmeterId: Long): SamazamaSentProgress? {
        val preferences = dataStore.data.first()
        val read = preferences[sentCharactersKey(bookmeterId)] ?: return null
        val total = preferences[sentTotalKey(bookmeterId)] ?: return null
        return SamazamaSentProgress(read, total)
    }

    internal suspend fun recordSentProgress(bookmeterId: Long, progress: SamazamaSentProgress) {
        dataStore.edit { preferences ->
            if (preferences.signedIn()) {
                preferences[sentCharactersKey(bookmeterId)] = progress.charactersRead
                preferences[sentTotalKey(bookmeterId)] = progress.totalCharacters
            }
        }
    }

    /**
     * Runs [request] with a fresh access token, refreshing first when the token
     * is about to expire and once more if the server rejects it.
     * Throws [SamazamaSignedOutException] when there is no session to use.
     */
    suspend fun <T> withAccessToken(request: suspend (serverUrl: String, accessToken: String) -> T): T {
        val (serverUrl, token) = accessToken(rejected = null)
        return try {
            request(serverUrl, token)
        } catch (_: SamazamaUnauthorizedException) {
            val (retryServerUrl, retryToken) = accessToken(rejected = token)
            request(retryServerUrl, retryToken)
        }
    }

    // Refresh tokens are single use, so refreshes are serialized under the mutex.
    private suspend fun accessToken(rejected: String?): Pair<String, String> = mutex.withLock {
        val preferences = dataStore.data.first()
        if (!preferences.signedIn()) throw SamazamaSignedOutException()
        val serverUrl = preferences.serverUrl()
        val current = preferences[accessTokenKey]
        if (current != null && current != rejected && !accessTokenExpiring(current)) return@withLock serverUrl to current
        val refreshed = client.refreshSession(serverUrl, preferences[refreshTokenKey]!!)
        if (refreshed == null) {
            dataStore.edit { it.clearSession() }
            throw SamazamaSignedOutException()
        }
        dataStore.edit { it.saveTokens(refreshed) }
        serverUrl to refreshed.accessToken
    }

    private fun accessTokenExpiring(token: String): Boolean {
        val expiresAt = samazamaAccessTokenExpiry(token) ?: return true
        return expiresAt - AccessTokenRefreshMarginMillis <= now()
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
        newAuthorizationIntent(start.url)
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
        dataStore.edit { it.saveTokens(tokens) }
    }

    /**
     * Forgets the local session first, then ends it on the server. A failed
     * server call leaves the device signed out and is reported to the caller.
     */
    suspend fun signOut() {
        val (serverUrl, refreshToken) = mutex.withLock {
            val preferences = dataStore.data.first()
            dataStore.edit {
                it.clearSession()
                it.remove(pendingStateKey)
            }
            preferences.serverUrl() to preferences[refreshTokenKey]
        }
        refreshToken?.let { client.signOut(serverUrl, it) }
    }

    private fun MutablePreferences.saveTokens(tokens: SamazamaTokens) {
        this[accessTokenKey] = tokens.accessToken
        this[refreshTokenKey] = tokens.refreshToken
        this[refreshTokenExpiresAtKey] = tokens.refreshTokenExpiresAt
    }

    // Positions sent belong to the session's account, so they go with it.
    private fun MutablePreferences.clearSession() {
        remove(accessTokenKey)
        remove(refreshTokenKey)
        remove(refreshTokenExpiresAtKey)
        asMap().keys.filter { it.name.startsWith(SentCharactersPrefix) || it.name.startsWith(SentTotalPrefix) }.forEach { remove(it) }
    }

    private fun sentCharactersKey(bookmeterId: Long) = intPreferencesKey("$SentCharactersPrefix$bookmeterId")
    private fun sentTotalKey(bookmeterId: Long) = intPreferencesKey("$SentTotalPrefix$bookmeterId")

    private fun Preferences.serverUrl(): String = this[serverUrlKey] ?: DefaultSamazamaServerUrl

    private fun Preferences.signedIn(): Boolean =
        this[refreshTokenKey] != null && (this[refreshTokenExpiresAtKey] ?: 0L) > now()
}

private const val SentCharactersPrefix = "sentCharacters:"
private const val SentTotalPrefix = "sentTotal:"

internal data class SamazamaSentProgress(val charactersRead: Int, val totalCharacters: Int)
private const val AccessTokenRefreshMarginMillis = 60_000L

/** Reads a JWT's `exp` claim in Unix milliseconds, or null if it can't be read. */
internal fun samazamaAccessTokenExpiry(token: String): Long? = runCatching {
    val payload = String(Base64.getUrlDecoder().decode(token.split('.')[1]), Charsets.UTF_8)
    Json.parseToJsonElement(payload).jsonObject["exp"]?.jsonPrimitive?.longOrNull?.times(1000)
}.getOrNull()

/** The person declined sign-in in the browser; not an error to report. */
class SamazamaSignInCancelledException : Exception("Sign-in was cancelled")
