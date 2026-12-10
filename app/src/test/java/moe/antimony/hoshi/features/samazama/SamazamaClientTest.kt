package moe.antimony.hoshi.features.samazama

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SamazamaClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: SamazamaClient

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        client = SamazamaClient(OkHttpClient(), Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun normalizesOnlyHttpsConvexCloudDeployments() {
        assertEquals(DefaultSamazamaServerUrl, normalizeSamazamaServerUrl(" $DefaultSamazamaServerUrl/ "))
        assertNull(normalizeSamazamaServerUrl("http://elegant-mastiff-811.convex.cloud"))
        assertNull(normalizeSamazamaServerUrl("https://elegant-mastiff-811.convex.site"))
        assertNull(normalizeSamazamaServerUrl("https://elegant-mastiff-811.convex.cloud/api"))
        assertNull(normalizeSamazamaServerUrl("https://user:pw@elegant-mastiff-811.convex.cloud"))
        assertNull(normalizeSamazamaServerUrl("https://elegant-mastiff-811.convex.cloud?x=1"))
        assertNull(normalizeSamazamaServerUrl("not a url"))
    }

    @Test
    fun siteUrlUsesConvexSiteOrigin() {
        assertEquals("https://elegant-mastiff-811.convex.site", samazamaSiteUrl(DefaultSamazamaServerUrl))
    }

    @Test
    fun parsesSignInRedirect() {
        assertEquals(
            SamazamaSignInRedirect.Code("abc+/="),
            parseSamazamaSignInRedirect("hoshi://samazama/oauth?convexAuthCode=abc%2B%2F%3D"),
        )
        assertEquals(
            SamazamaSignInRedirect.Error("access_denied"),
            parseSamazamaSignInRedirect("hoshi://samazama/oauth?convexAuthError=access_denied"),
        )
        assertEquals(SamazamaSignInRedirect.Error("missing code"), parseSamazamaSignInRedirect("hoshi://samazama/oauth"))
        assertNull(parseSamazamaSignInRedirect("hoshi://bookmeter/books/1?convexAuthCode=abc"))
        assertNull(parseSamazamaSignInRedirect("samazama://oauth?convexAuthCode=abc"))
    }

    @Test
    fun startSignInSendsHoshiReturnUrl() = runTest {
        server.enqueue(
            MockResponse().setBody("""{"status":"success","value":{"redirect":"https://accounts.example/auth","state":"s1"}}"""),
        )

        val start = client.startGoogleSignIn(server.url("/").toString().trimEnd('/'))

        assertEquals(SamazamaSignInStart("https://accounts.example/auth", "s1"), start)
        val request = server.takeRequest()
        assertEquals("/api/mutation", request.path)
        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertEquals("auth:startSignInWithGoogle", body["path"]!!.jsonPrimitive.content)
        assertTrue(body["args"]!!.jsonObject["redirectTo"]!!.jsonPrimitive.content.endsWith(".convex.site/oauth/hoshi-return"))
    }

    @Test
    fun completeSignInReturnsTokens() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"status":"success","value":{"status":"complete","tokens":{"accessToken":"a","refreshToken":"r","refreshTokenExpiresAt":42}}}""",
            ),
        )

        val tokens = client.completeGoogleSignIn(server.url("/").toString().trimEnd('/'), "code", "state")

        assertEquals(SamazamaTokens("a", "r", 42), tokens)
    }

    @Test
    fun completeSignInAcceptsFractionalExpiry() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"status":"success","value":{"status":"complete","tokens":{"accessToken":"a","refreshToken":"r","refreshTokenExpiresAt":1767826543210.456}}}""",
            ),
        )

        val tokens = client.completeGoogleSignIn(server.url("/").toString().trimEnd('/'), "code", "state")

        assertEquals(1767826543210L, tokens.refreshTokenExpiresAt)
    }

    @Test
    fun failuresKeepServerMessageButNotRequestSecrets() = runTest {
        server.enqueue(MockResponse().setBody("""{"status":"error","errorMessage":"Invalid state"}"""))

        val error = assertThrows(SamazamaServerException::class.java) {
            kotlinx.coroutines.runBlocking {
                client.completeGoogleSignIn(server.url("/").toString().trimEnd('/'), "secret-code", "secret-state")
            }
        }

        assertTrue(error.message!!.contains("Invalid state"))
        assertFalse(error.message!!.contains("secret"))
    }

    @Test
    fun recordCharacterProgressSendsBearerTokenAndArgs() = runTest {
        server.enqueue(MockResponse().setBody("""{"status":"success","value":null}"""))

        client.recordCharacterProgress(server.url("/").toString().trimEnd('/'), "token", 123456, 5000, 120000)

        val request = server.takeRequest()
        assertEquals("Bearer token", request.getHeader("Authorization"))
        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertEquals("books:recordProgress", body["path"]!!.jsonPrimitive.content)
        assertEquals(
            Json.parseToJsonElement("""{"bookmeterId":123456,"source":"hoshi","unit":"characters","read":5000,"total":120000}"""),
            body["args"],
        )
    }

    @Test
    fun unauthorizedResponseIsDistinct() {
        server.enqueue(MockResponse().setResponseCode(401))

        assertThrows(SamazamaUnauthorizedException::class.java) {
            kotlinx.coroutines.runBlocking { client.recordCharacterProgress(server.url("/").toString().trimEnd('/'), "t", 1, 0, 1) }
        }
    }

    @Test
    fun refreshSessionReportsEndedSession() = runTest {
        server.enqueue(MockResponse().setBody("""{"status":"success","value":{"kind":"noSession"}}"""))

        assertNull(client.refreshSession(server.url("/").toString().trimEnd('/'), "refresh"))
    }

    @Test
    fun rejectsNonSuccessHttpStatus() {
        server.enqueue(MockResponse().setResponseCode(500))

        val error = assertThrows(SamazamaServerException::class.java) {
            kotlinx.coroutines.runBlocking { client.signOut(server.url("/").toString().trimEnd('/'), "refresh") }
        }

        assertEquals("auth:signOut failed with HTTP 500", error.message)
    }
}
