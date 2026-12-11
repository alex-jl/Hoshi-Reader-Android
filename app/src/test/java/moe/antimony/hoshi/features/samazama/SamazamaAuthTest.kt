package moe.antimony.hoshi.features.samazama

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File
import java.nio.file.Files
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class SamazamaAuthTest {
    private val now = 1_000_000_000_000L
    private lateinit var server: MockWebServer
    private lateinit var directory: File
    private lateinit var serverUrl: String

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        serverUrl = server.url("/").toString().trimEnd('/')
        directory = Files.createTempDirectory("samazama-auth").toFile()
    }

    @After
    fun tearDown() {
        server.shutdown()
        directory.deleteRecursively()
    }

    private suspend fun TestScope.signedInAuth(accessToken: String): SamazamaAuth {
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) {
            directory.resolve("auth.preferences_pb")
        }
        val auth = SamazamaAuth({ error("unused") }, dataStore, SamazamaClient(OkHttpClient(), Dispatchers.Unconfined)) { now }
        dataStore.edit {
            it[stringPreferencesKey("serverUrl")] = serverUrl
            it[stringPreferencesKey("accessToken")] = accessToken
            it[stringPreferencesKey("refreshToken")] = "refresh-1"
            it[longPreferencesKey("refreshTokenExpiresAt")] = now + 86_400_000
        }
        return auth
    }

    private fun jwt(expiresAtMillis: Long): String {
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val payload = encoder.encodeToString("""{"exp":${expiresAtMillis / 1000}}""".toByteArray())
        return "header.$payload.signature"
    }

    private fun rotated(accessToken: String) = MockResponse().setBody(
        """{"status":"success","value":{"kind":"rotated","tokens":{"accessToken":"$accessToken","refreshToken":"refresh-2","refreshTokenExpiresAt":${now + 86_400_000}.5}}}""",
    )

    @Test
    fun readsAccessTokenExpiry() {
        assertEquals(now, samazamaAccessTokenExpiry(jwt(now)))
        assertNull(samazamaAccessTokenExpiry("not-a-jwt"))
    }

    @Test
    fun usesStoredTokenUntilItNearsExpiry() = runTest {
        val token = jwt(now + 3_600_000)
        val auth = signedInAuth(token)

        val used = auth.withAccessToken { _, accessToken -> accessToken }

        assertEquals(token, used)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun refreshesExpiringTokenAndKeepsRotatedRefreshToken() = runTest {
        val fresh = jwt(now + 3_600_000)
        server.enqueue(rotated(fresh))
        val auth = signedInAuth(jwt(now + 30_000))

        val used = auth.withAccessToken { _, accessToken -> accessToken }

        assertEquals(fresh, used)
        assertTrue(server.takeRequest().body.readUtf8().contains("\"refreshToken\":\"refresh-1\""))
        // The next refresh uses the rotated refresh token, since the old one is single use.
        server.enqueue(rotated(jwt(now + 7_200_000)))
        auth.withAccessToken { _, accessToken ->
            if (accessToken == fresh) throw SamazamaUnauthorizedException("books:recordProgress")
        }
        assertTrue(server.takeRequest().body.readUtf8().contains("\"refreshToken\":\"refresh-2\""))
    }

    @Test
    fun retriesOnceWithRefreshedTokenWhenRejected() = runTest {
        val stale = jwt(now + 3_600_000)
        val fresh = jwt(now + 7_200_000)
        server.enqueue(rotated(fresh))
        val auth = signedInAuth(stale)
        val attempts = mutableListOf<String>()

        auth.withAccessToken { _, accessToken ->
            attempts += accessToken
            if (accessToken == stale) throw SamazamaUnauthorizedException("books:recordProgress")
        }

        assertEquals(listOf(stale, fresh), attempts)
    }

    @Test
    fun endedSessionSignsOutAndForgetsSentPositions() = runTest {
        server.enqueue(MockResponse().setBody("""{"status":"success","value":{"kind":"noSession"}}"""))
        val auth = signedInAuth(jwt(now - 1))
        auth.recordSentProgress(42, SamazamaSentProgress(1000, 2000))
        assertEquals(SamazamaSentProgress(1000, 2000), auth.sentProgress(42))

        try {
            auth.withAccessToken { _, _ -> }
            fail("Expected the session to be gone")
        } catch (_: SamazamaSignedOutException) {
        }

        assertFalse(auth.account.first().signedIn)
        assertNull(auth.sentProgress(42))
    }
}
