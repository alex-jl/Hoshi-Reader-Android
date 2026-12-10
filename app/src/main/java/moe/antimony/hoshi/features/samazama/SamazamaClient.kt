package moe.antimony.hoshi.features.samazama

import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import moe.antimony.hoshi.di.IoDispatcher

/** The samazama deployment that the samazama Android app signs in to. */
internal const val DefaultSamazamaServerUrl = "https://elegant-mastiff-811.convex.cloud"

/** Backend route that forwards the sign-in result to [SamazamaRedirectUri]. */
private const val HoshiReturnPath = "/oauth/hoshi-return"
internal const val SamazamaRedirectScheme = "hoshi"
internal const val SamazamaRedirectHost = "samazama"
internal const val SamazamaRedirectPath = "/oauth"

open class SamazamaServerException(message: String) : IOException(message)

/** The server rejected the access token (HTTP 401). */
class SamazamaUnauthorizedException(path: String) : SamazamaServerException("$path was not authorized")

/** A Convex function ran and threw; retrying the same request will not help. */
class SamazamaFunctionException(message: String) : SamazamaServerException(message)

internal data class SamazamaSignInStart(val url: String, val state: String)

internal data class SamazamaTokens(
    val accessToken: String,
    val refreshToken: String,
    val refreshTokenExpiresAt: Long,
)

internal sealed interface SamazamaSignInRedirect {
    data class Code(val code: String) : SamazamaSignInRedirect
    data class Error(val error: String) : SamazamaSignInRedirect
}

/**
 * Normalizes a samazama Convex deployment URL (`https://<name>.convex.cloud`).
 * Returns null for anything else, since the sign-in return route lives on the
 * matching `.convex.site` origin.
 */
internal fun normalizeSamazamaServerUrl(input: String): String? {
    val url = input.trim().trimEnd('/').toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.query != null || url.fragment != null || url.encodedPath != "/" ||
        !url.host.endsWith(".convex.cloud") || url.port != 443
    ) return null
    return "https://${url.host}"
}

internal fun samazamaSiteUrl(serverUrl: String): String =
    serverUrl.removeSuffix(".convex.cloud") + ".convex.site"

internal fun parseSamazamaSignInRedirect(uri: String): SamazamaSignInRedirect? {
    val parsed = runCatching { URI(uri) }.getOrNull() ?: return null
    if (parsed.scheme != SamazamaRedirectScheme || parsed.host != SamazamaRedirectHost ||
        parsed.path != SamazamaRedirectPath
    ) return null
    val query = "https://redirect/?${parsed.rawQuery.orEmpty()}".toHttpUrl()
    query.queryParameter("convexAuthCode")?.takeIf { it.isNotEmpty() }?.let { return SamazamaSignInRedirect.Code(it) }
    return SamazamaSignInRedirect.Error(query.queryParameter("convexAuthError") ?: "missing code")
}

/** Calls samazama's Convex Auth mutations over Convex's HTTP API. */
@Singleton
class SamazamaClient internal constructor(
    private val client: OkHttpClient,
    private val ioDispatcher: CoroutineDispatcher,
) {
    @Inject constructor(@IoDispatcher ioDispatcher: CoroutineDispatcher) : this(
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .build(),
        ioDispatcher,
    )

    internal suspend fun startGoogleSignIn(serverUrl: String): SamazamaSignInStart {
        val redirectTo = samazamaSiteUrl(serverUrl) + HoshiReturnPath
        val value = mutation(serverUrl.toHttpUrl(), "auth:startSignInWithGoogle", buildJsonObject { put("redirectTo", redirectTo) })
            .asObject("auth:startSignInWithGoogle")
        return SamazamaSignInStart(url = value.string("redirect"), state = value.string("state"))
    }

    internal suspend fun completeGoogleSignIn(serverUrl: String, code: String, state: String): SamazamaTokens {
        val result = mutation(
            serverUrl.toHttpUrl(),
            "auth:completeSignInWithGoogle",
            buildJsonObject {
                put("code", code)
                put("state", state)
            },
        ).asObject("auth:completeSignInWithGoogle")
        if (result["status"]?.jsonPrimitive?.contentOrNull != "complete") {
            throw SamazamaServerException("Sign-in was rejected: ${result["userError"] ?: "unknown error"}")
        }
        return result["tokens"].asObject("auth:completeSignInWithGoogle").toTokens("auth:completeSignInWithGoogle")
    }

    internal suspend fun signOut(serverUrl: String, refreshToken: String) {
        mutation(serverUrl.toHttpUrl(), "auth:signOut", buildJsonObject { put("refreshToken", refreshToken) })
    }

    /** Returns rotated tokens, or null when the server no longer has this session. */
    internal suspend fun refreshSession(serverUrl: String, refreshToken: String): SamazamaTokens? {
        val path = "auth:refreshSession"
        val result = mutation(serverUrl.toHttpUrl(), path, buildJsonObject { put("refreshToken", refreshToken) })
            .asObject(path)
        return when (val kind = (result["kind"] as? JsonPrimitive)?.contentOrNull) {
            "rotated" -> result["tokens"].asObject(path).toTokens(path)
            "noSession" -> null
            else -> throw SamazamaServerException("$path returned an unexpected result: $kind")
        }
    }

    /** Records how far into a Bookmeter book the reader is, creating the book on the server if needed. */
    /** Records the reading position, in characters, of a Bookmeter book as read in Hoshi. */
    internal suspend fun recordCharacterProgress(
        serverUrl: String,
        accessToken: String,
        bookmeterId: Long,
        charactersRead: Int,
        totalCharacters: Int,
    ) {
        mutation(
            serverUrl.toHttpUrl(),
            "books:recordProgress",
            buildJsonObject {
                put("bookmeterId", bookmeterId)
                put("source", "hoshi")
                put("unit", "characters")
                put("read", charactersRead)
                put("total", totalCharacters)
            },
            accessToken,
        )
    }

    private suspend fun mutation(
        server: HttpUrl,
        path: String,
        args: JsonObject,
        accessToken: String? = null,
    ): JsonElement? = withContext(ioDispatcher) {
        val body = buildJsonObject {
            put("path", path)
            put("args", args)
            put("format", "json")
        }.toString().toRequestBody(JsonMediaType)
        val request = Request.Builder()
            .url(server.newBuilder().encodedPath("/api/mutation").build())
            .post(body)
            .apply { accessToken?.let { header("Authorization", "Bearer $it") } }
            .build()
        client.newCall(request).execute().use { response ->
            if (response.code == 401) throw SamazamaUnauthorizedException(path)
            if (response.code != 200) throw SamazamaServerException("$path failed with HTTP ${response.code}")
            parseSamazamaFunctionResult(path, response.body?.string().orEmpty())
        }
    }

    private companion object {
        val JsonMediaType = "application/json".toMediaType()
    }
}

/** Server error messages are kept; request arguments (codes and tokens) never enter exceptions. */
internal fun parseSamazamaFunctionResult(path: String, json: String): JsonElement? {
    val result = runCatching { Json.parseToJsonElement(json).jsonObject }.getOrNull()
        ?: throw SamazamaServerException("$path returned an unreadable response")
    if (result["status"]?.jsonPrimitive?.contentOrNull != "success") {
        val message = (result["errorMessage"] as? JsonPrimitive)?.contentOrNull ?: "unknown error"
        throw SamazamaFunctionException("$path failed: $message")
    }
    return result["value"]
}

private fun JsonObject.toTokens(path: String) = SamazamaTokens(
    accessToken = string("accessToken"),
    refreshToken = string("refreshToken"),
    // Convex Auth derives this from `_creationTime`, which has fractional milliseconds.
    refreshTokenExpiresAt = (this["refreshTokenExpiresAt"] as? JsonPrimitive)?.doubleOrNull?.toLong()
        ?: throw SamazamaServerException("$path returned no refresh token expiry"),
)

private fun JsonElement?.asObject(path: String): JsonObject =
    this as? JsonObject ?: throw SamazamaServerException("$path returned an unexpected response")

private fun JsonObject.string(key: String): String =
    (this[key] as? JsonPrimitive)?.contentOrNull ?: throw SamazamaServerException("Response is missing $key")
