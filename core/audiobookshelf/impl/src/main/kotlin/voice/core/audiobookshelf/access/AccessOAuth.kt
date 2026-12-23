package voice.core.audiobookshelf.access

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.io.encoding.Base64
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import voice.core.audiobookshelf.audiobookshelfJson

/**
 * format: The OAuth side of Cloudflare Access (Managed OAuth), for one origin at a time. All calls
 * block, and throw an [IOException] when Access can't be reached or answers with something else.
 */
@SingleIn(AppScope::class)
@Inject
internal class AccessOAuth(okHttpClient: OkHttpClient) {

  private val client =
    okHttpClient
      .newBuilder()
      .followRedirects(false)
      .connectTimeout(10, TimeUnit.SECONDS)
      .readTimeout(15, TimeUnit.SECONDS)
      .build()

  private val endpoints = ConcurrentHashMap<String, Endpoints>()

  fun register(
    origin: String,
    clientName: String,
    redirectUri: String,
  ): String {
    val registration =
      Registration(
        clientName = clientName,
        clientUri = origin,
        redirectUris = listOf(redirectUri),
        tokenEndpointAuthMethod = "none",
        grantTypes = listOf("authorization_code", "refresh_token"),
        responseTypes = listOf("code"),
        resource = origin,
      )
    val body =
      audiobookshelfJson
        .encodeToString(Registration.serializer(), registration)
        .toRequestBody("application/json".toMediaType())
    val request = Request.Builder().url(endpoints(origin).registration).post(body).build()
    return request.read(Registered.serializer()).clientId
  }

  fun authorizationUrl(
    pending: PendingSignIn,
    redirectUri: String,
  ): String =
    endpoints(pending.origin)
      .authorization
      .newBuilder()
      .addQueryParameter("response_type", "code")
      .addQueryParameter("client_id", pending.clientId)
      .addQueryParameter("redirect_uri", redirectUri)
      .addQueryParameter("code_challenge", codeChallenge(pending.verifier))
      .addQueryParameter("code_challenge_method", "S256")
      .addQueryParameter("state", pending.state)
      .addQueryParameter("resource", pending.origin)
      .build()
      .toString()

  fun exchange(
    pending: PendingSignIn,
    code: String,
    redirectUri: String,
  ): AccessGrant? =
    token(
      origin = pending.origin,
      clientId = pending.clientId,
      refreshToken = null,
      "grant_type" to "authorization_code",
      "code" to code,
      "code_verifier" to pending.verifier,
      "redirect_uri" to redirectUri,
    )

  fun refresh(
    origin: String,
    clientId: String,
    refreshToken: String,
  ): AccessGrant? =
    token(
      origin = origin,
      clientId = clientId,
      refreshToken = refreshToken,
      "grant_type" to "refresh_token",
      "refresh_token" to refreshToken,
    )

  /** format: Null when Access refused the grant, which only a new sign-in changes. */
  private fun token(
    origin: String,
    clientId: String,
    refreshToken: String?,
    vararg fields: Pair<String, String>,
  ): AccessGrant? {
    val form =
      FormBody.Builder()
        .apply { fields.forEach { (name, value) -> add(name, value) } }
        .add("client_id", clientId)
        .add("resource", origin)
        .build()
    val request = Request.Builder().url(endpoints(origin).token).post(form).build()
    client.newCall(request).execute().use { response ->
      val body = response.body.string()
      if (response.isSuccessful) {
        val tokens = decode(Tokens.serializer(), body)
        return AccessGrant(
          clientId = clientId,
          accessToken = tokens.accessToken,
          refreshToken = tokens.refreshToken ?: refreshToken,
          expiresAt = System.currentTimeMillis() + tokens.expiresIn * 1000,
        )
      }
      if (response.code in listOf(400, 401)) {
        if (decode(OAuthError.serializer(), body).error in REFUSALS) return null
      }
      throw IOException("Access answered with HTTP ${response.code}")
    }
  }

  private fun endpoints(origin: String): Endpoints {
    endpoints[origin]?.let {
      return it
    }
    val resource =
      Request.Builder()
        .url("$origin/.well-known/oauth-protected-resource")
        .build()
        .read(ProtectedResource.serializer())
    val issuer =
      resource.authorizationServers.firstOrNull()?.trimEnd('/')
        ?: throw IOException("The server names no sign-in")
    val metadata =
      Request.Builder()
        .url(httpsUrl("$issuer/.well-known/oauth-authorization-server"))
        .build()
        .read(AuthorizationServer.serializer())
    return Endpoints(
        authorization = httpsUrl(metadata.authorizationEndpoint),
        token = httpsUrl(metadata.tokenEndpoint),
        // compat: Access didn't always list it
        registration =
          httpsUrl(metadata.registrationEndpoint ?: "$issuer/cdn-cgi/access/oauth/registration"),
      )
      .also { endpoints[origin] = it }
  }

  private fun <T> Request.read(serializer: KSerializer<T>): T =
    client.newCall(this).execute().use { response ->
      if (!response.isSuccessful) throw IOException("Access answered with HTTP ${response.code}")
      decode(serializer, response.body.string())
    }
}

private fun <T> decode(
  serializer: KSerializer<T>,
  body: String,
): T =
  try {
    audiobookshelfJson.decodeFromString(serializer, body)
  } catch (_: SerializationException) {
    // guard: without the cause, as its message quotes the answer, which can hold tokens
    throw IOException("Access answered in an unexpected way")
  }

private fun httpsUrl(url: String): HttpUrl =
  url.toHttpUrlOrNull()?.takeIf { it.isHttps } ?: throw IOException("Access has no https address")

private val REFUSALS = listOf("invalid_grant", "invalid_client", "unauthorized_client")

private val base64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

internal fun randomToken(bytes: Int): String =
  base64.encode(ByteArray(bytes).also(SecureRandom()::nextBytes))

internal fun codeChallenge(verifier: String): String =
  base64.encode(MessageDigest.getInstance("SHA-256").digest(verifier.encodeToByteArray()))

internal fun newCodeVerifier(): String {
  // format: Access fails on a challenge that starts with a dash or an underscore
  return generateSequence { randomToken(32) }.first { codeChallenge(it).first().isLetterOrDigit() }
}

private class Endpoints(
  val authorization: HttpUrl,
  val token: HttpUrl,
  val registration: HttpUrl,
)

@Serializable
private class ProtectedResource(
  @SerialName("authorization_servers") val authorizationServers: List<String> = emptyList(),
)

@Serializable
private class AuthorizationServer(
  @SerialName("authorization_endpoint") val authorizationEndpoint: String,
  @SerialName("token_endpoint") val tokenEndpoint: String,
  @SerialName("registration_endpoint") val registrationEndpoint: String? = null,
)

@Serializable
private class Registration(
  @SerialName("client_name") val clientName: String,
  @SerialName("client_uri") val clientUri: String,
  @SerialName("redirect_uris") val redirectUris: List<String>,
  @SerialName("token_endpoint_auth_method") val tokenEndpointAuthMethod: String,
  @SerialName("grant_types") val grantTypes: List<String>,
  @SerialName("response_types") val responseTypes: List<String>,
  val resource: String,
)

@Serializable private class Registered(@SerialName("client_id") val clientId: String)

@Serializable
private class Tokens(
  @SerialName("access_token") val accessToken: String,
  @SerialName("refresh_token") val refreshToken: String? = null,
  @SerialName("expires_in") val expiresIn: Long = 900,
)

@Serializable private class OAuthError(val error: String? = null)
