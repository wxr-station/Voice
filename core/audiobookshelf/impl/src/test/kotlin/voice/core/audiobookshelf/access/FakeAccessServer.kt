package voice.core.audiobookshelf.access

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Headers.Companion.headersOf
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer

/**
 * product: Plays Cloudflare Access and the Audiobookshelf server behind it. Each has its own tokens
 * and its own 401, and Audiobookshelf only sees what Access lets through.
 */
internal class FakeAccessServer {

  private val certificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
  private val server = MockWebServer()

  val url: String
    get() = server.url("/").newBuilder().host("localhost").build().toString()

  val origin: String
    get() = url.removeSuffix("/")

  val client: OkHttpClient =
    HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build().let {
      OkHttpClient.Builder().sslSocketFactory(it.sslSocketFactory(), it.trustManager).build()
    }

  val requests = CopyOnWriteArrayList<RecordedRequest>()

  @Volatile var protected = true
  @Volatile var accessToken = "access-1"
  @Volatile var accessRefreshToken = "access-refresh-1"
  @Volatile var accessTokenLifetime = 900
  @Volatile var tokenEndpointDown = false
  @Volatile var accessForbidsRefresh = false
  @Volatile var hasDiscovery = true
  @Volatile var holdTokens: CountDownLatch? = null
  @Volatile var absToken = "abs-1"
  @Volatile var absRefreshToken = "abs-refresh-1"
  @Volatile var redirectCoversTo: String? = null
  private var issued = 1

  fun start() {
    val certificates = HandshakeCertificates.Builder().heldCertificate(certificate).build()
    server.useHttps(certificates.sslSocketFactory())
    server.dispatcher =
      object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
          requests += request
          return answer(request)
        }
      }
    server.start()
  }

  fun close() = server.close()

  fun requestsTo(path: String): List<RecordedRequest> = requests.filter {
    it.url.encodedPath == path
  }

  private fun answer(request: RecordedRequest): MockResponse {
    val path = request.url.encodedPath
    if (!hasDiscovery && path.startsWith("/.well-known/")) return MockResponse(code = 404)
    if (path == "/token") holdTokens?.await()
    access(path, request)?.let {
      return it
    }
    if (protected && request.headers["cf-access-token"] != accessToken) {
      return MockResponse(
        code = 401,
        headers =
          headersOf(
            "WWW-Authenticate",
            """Bearer realm="OAuth", error="invalid_token", resource_metadata="$origin/.well-known/cloudflare-access-protected-resource$path"""",
          ),
        body = "{}",
      )
    }
    if (accessForbidsRefresh && path == "/auth/refresh") {
      return MockResponse(code = 403, body = "<html>Forbidden</html>")
    }
    return audiobookshelf(path, request)
  }

  private fun access(
    path: String,
    request: RecordedRequest,
  ): MockResponse? =
    when (path) {
      "/.well-known/oauth-protected-resource" ->
        json("""{"resource":"$origin","authorization_servers":["$origin"]}""")
      "/.well-known/oauth-authorization-server" ->
        json(
          """{"authorization_endpoint":"$origin/authorize","token_endpoint":"$origin/token"}""",
        )
      "/cdn-cgi/access/oauth/registration" ->
        if ("\"resource\":\"$origin\"" in request.body!!.utf8()) json("""{"client_id":"client"}""")
        else MockResponse(code = 400, body = """{"error":"invalid_request"}""")
      "/token" -> token(request.form())
      else -> null
    }

  @Synchronized
  private fun token(form: HttpUrl): MockResponse {
    if (tokenEndpointDown) return MockResponse(code = 503, body = "<html>down</html>")
    val known =
      when (form.queryParameter("grant_type")) {
        "refresh_token" -> form.queryParameter("refresh_token") == accessRefreshToken
        else ->
          form.queryParameter("code") == "code" && form.queryParameter("code_verifier") != null
      }
    if (!known || form.queryParameter("resource") != origin) {
      return MockResponse(code = 400, body = """{"error":"invalid_grant"}""")
    }
    issued++
    accessToken = "access-$issued"
    accessRefreshToken = "access-refresh-$issued"
    return json(
      """{"access_token":"$accessToken","refresh_token":"$accessRefreshToken","expires_in":$accessTokenLifetime}""",
    )
  }

  private fun audiobookshelf(
    path: String,
    request: RecordedRequest,
  ): MockResponse {
    when (path) {
      "/status" ->
        return json(
          """{"app":"audiobookshelf","serverVersion":"2.37.1","isInit":true,"authMethods":["local"]}""",
        )
      "/login" -> return json(userJson())
      "/auth/refresh" -> {
        if (request.headers["x-refresh-token"] != absRefreshToken) return MockResponse(code = 401)
        absToken = "abs-refreshed"
        absRefreshToken = "abs-refresh-refreshed"
        return json(userJson())
      }
    }
    if (path.endsWith("/cover")) {
      redirectCoversTo?.let {
        return MockResponse(code = 302, headers = headersOf("Location", it))
      }
      return MockResponse(
        code = 200,
        headers = headersOf("Content-Type", "image/jpeg"),
        body = "cover",
      )
    }
    if (request.headers["Authorization"] != "Bearer $absToken") return MockResponse(code = 401)
    return when {
      path == "/api/me" -> json("""{"id":"1","username":"paul"}""")
      "/file/" in path -> audio(request)
      else -> MockResponse(code = 200, body = "{}")
    }
  }

  private fun userJson() =
    """{"user":{"id":"1","username":"paul","accessToken":"$absToken","refreshToken":"$absRefreshToken"}}"""

  private fun audio(request: RecordedRequest): MockResponse {
    val from =
      request.headers["Range"]?.removePrefix("bytes=")?.substringBefore('-')?.toInt()
        ?: return MockResponse.Builder().code(200).body(Buffer().writeUtf8(AUDIO)).build()
    return MockResponse.Builder()
      .code(206)
      .addHeader("Content-Range", "bytes $from-${AUDIO.length - 1}/${AUDIO.length}")
      .body(Buffer().writeUtf8(AUDIO.substring(from)))
      .build()
  }

  private fun json(body: String) =
    MockResponse(code = 200, headers = headersOf("Content-Type", "application/json"), body = body)

  private fun RecordedRequest.form(): HttpUrl = "https://form/?${body!!.utf8()}".toHttpUrl()

  companion object {
    const val AUDIO = "0123456789"
  }
}
