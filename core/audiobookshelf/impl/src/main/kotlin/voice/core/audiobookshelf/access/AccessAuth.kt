package voice.core.audiobookshelf.access

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.Qualifier
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import voice.core.logging.api.Logger

private const val ACCESS_HEADER = "cf-access-token"
private const val REFRESH_EARLY_MS = 60_000

/** product: The client for everything that goes to the Audiobookshelf server. */
@Qualifier annotation class AccessClient

@BindingContainer
@ContributesTo(AppScope::class)
object AccessModule {

  @Provides
  @SingleIn(AppScope::class)
  @AccessClient
  private fun accessClient(
    client: OkHttpClient,
    auth: AccessAuth,
  ): OkHttpClient = auth.protect(client)
}

/**
 * product: Sends the token of Cloudflare Access to the servers the listener signed in to with it,
 * and keeps it fresh. Servers without Access never notice.
 */
@SingleIn(AppScope::class)
@Inject
internal class AccessAuth(
  private val store: AccessStore,
  private val oauth: AccessOAuth,
) {

  val needsSignIn: Flow<Set<String>> =
    store.data
      .map { it.needsSignIn }
      .catch { if (it is IOException) emit(emptySet()) else throw it }
      .distinctUntilChanged()

  fun protect(client: OkHttpClient): OkHttpClient =
    client
      .newBuilder()
      .addInterceptor(SessionInterceptor())
      .addNetworkInterceptor(TokenInterceptor())
      .build()

  /** guard: Sends the token only, so a refusal by a service next to the server changes nothing. */
  fun withTokenOnly(client: OkHttpClient): OkHttpClient =
    client.newBuilder().addNetworkInterceptor(TokenInterceptor()).build()

  // guard: a network interceptor runs for each redirect on its own, so the token never follows one
  // to another server
  private inner class TokenInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
      val request = chain.request()
      val grant = grant(request.url) ?: return chain.proceed(request)
      return chain.proceed(
        request.newBuilder().header(ACCESS_HEADER, grant.accessToken).build(),
      )
    }
  }

  private inner class SessionInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
      val request = chain.request()
      refreshExpired(request.url)
      val response = chain.proceed(request)
      val url = response.request.url
      if (!response.isAccessChallenge()) {
        if (response.isSuccessful) setNeedsSignIn(url.origin, false)
        return response
      }
      if (!url.isHttps) return response
      val refreshed =
        try {
          refresh(url.origin, refusedToken = response.sentAccessToken())
        } catch (e: IOException) {
          response.close()
          throw e
        }
      if (!refreshed) return response
      response.close()
      return chain.proceed(request).also {
        if (it.isAccessChallenge()) setNeedsSignIn(url.origin, true)
      }
    }
  }

  private fun refreshExpired(url: HttpUrl) {
    val grant = grant(url) ?: return
    if (System.currentTimeMillis() < grant.expiresAt - REFRESH_EARLY_MS) return
    try {
      @Suppress("RETURN_VALUE_NOT_USED") refresh(url.origin, refusedToken = grant.accessToken)
    } catch (_: IOException) {
      // guard: the server may no longer be behind Access. If it is, its challenge refreshes again.
    }
  }

  /**
   * guard: Returns whether there is another token than [refusedToken] now. Throws when Access can't
   * be reached, which looks like a server that is offline and must not end the session.
   */
  @Synchronized
  private fun refresh(
    origin: String,
    refusedToken: String?,
  ): Boolean {
    val grant = state().grants[origin]
    if (grant != null && grant.accessToken != refusedToken) return true
    val refreshed = grant?.refreshToken?.let { oauth.refresh(origin, grant.clientId, it) }
    if (refreshed == null) {
      Logger.d("Access wants a new sign-in")
      update { it.copy(grants = it.grants - origin, needsSignIn = it.needsSignIn + origin) }
      return false
    }
    update { it.copy(grants = it.grants + (origin to refreshed)) }
    return true
  }

  suspend fun forget(origin: String) {
    try {
      store.updateData {
        it.copy(grants = it.grants - origin, needsSignIn = it.needsSignIn - origin)
      }
    } catch (e: IOException) {
      Logger.d("Could not forget the Access login: ${e::class.simpleName}")
    }
  }

  private fun setNeedsSignIn(
    origin: String,
    needed: Boolean,
  ) {
    if (origin in state().needsSignIn == needed) return
    update {
      it.copy(needsSignIn = if (needed) it.needsSignIn + origin else it.needsSignIn - origin)
    }
  }

  private fun grant(url: HttpUrl): AccessGrant? =
    if (url.isHttps) state().grants[url.origin] else null

  private fun state(): AccessState = runBlocking { store.data.first() }

  private fun update(transform: (AccessState) -> AccessState) {
    runBlocking { store.updateData { transform(it) } }
  }
}

internal val HttpUrl.origin: String
  get() = "$scheme://$host" + if (port == HttpUrl.defaultPort(scheme)) "" else ":$port"

internal fun Response.isAccessChallenge(): Boolean =
  code == 401 &&
    headers("WWW-Authenticate").any {
      it.startsWith("Bearer", ignoreCase = true) && "resource_metadata" in it
    }

/** guard: Whether Access turned the request down, so the server behind it never saw it. */
internal fun Response.isRefusedByAccess(): Boolean =
  isAccessChallenge() || (code == 403 && sentAccessToken() != null)

private fun Response.sentAccessToken(): String? = networkResponse?.request?.header(ACCESS_HEADER)
