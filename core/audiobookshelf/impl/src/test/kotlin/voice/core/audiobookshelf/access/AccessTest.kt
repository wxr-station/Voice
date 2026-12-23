package voice.core.audiobookshelf.access

import android.content.Context
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil3.ImageLoader
import coil3.fetch.SourceFetchResult
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.Options
import coil3.toUri
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.IOException
import java.util.concurrent.CountDownLatch
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.runner.RunWith
import retrofit2.HttpException
import voice.core.audiobookshelf.AccessSignIn
import voice.core.audiobookshelf.AudiobookshelfServer
import voice.core.audiobookshelf.FindServerResult
import voice.core.audiobookshelf.LoginResult
import voice.core.audiobookshelf.MemoryDataStore
import voice.core.audiobookshelf.ServerCovers
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.account.AudiobookshelfAccount
import voice.core.audiobookshelf.download.AudiobookshelfMedia
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.audiobookshelf.login.AudiobookshelfLogin
import voice.core.audiobookshelf.login.LibrariesPreviews
import voice.core.audiobookshelf.login.ServerFinder
import voice.core.audiobookshelf.sync.AudiobookshelfSync

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class AccessTest {

  private val server = FakeAccessServer()
  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val accessStore = AccessStore(MemoryDataStore(AccessState()))
  private val accountStore = AccountStore(MemoryDataStore<Account?>(null))
  private val sync = mockk<AudiobookshelfSync>(relaxed = true)
  private val oauth = AccessOAuth(server.client)
  private val auth = AccessAuth(accessStore, oauth)
  private val client = auth.protect(server.client)
  private val http = AudiobookshelfHttp(accountStore, client)

  @BeforeTest fun setUp() = server.start()

  @AfterTest fun tearDown() = server.close()

  @Test
  fun `a server behind Access is signed in to in the browser and then with a password`() = runTest {
    val access = accessLogin()
    val login = audiobookshelfLogin()

    val found = login.findServer(server.origin)
    val serverUrl = assertIs<FindServerResult.BehindAccess>(found).serverUrl
    val page = assertNotNull(access.start(serverUrl, "typed")).toHttpUrl()

    assertEquals("/authorize", page.encodedPath)
    assertEquals("S256", page.queryParameter("code_challenge_method"))
    assertEquals(server.origin, page.queryParameter("resource"))
    val redirect = assertNotNull(page.queryParameter("redirect_uri"))
    assertEquals("${context.packageName}:/oauth/callback", redirect)

    access.finish("$redirect?code=code&state=${page.queryParameter("state")}")
    assertEquals(AccessSignIn.Done("typed"), access.signIn.first { it !is AccessSignIn.Finishing })

    val behind = assertIs<FindServerResult.Found>(login.findServer(server.origin)).server
    assertIs<LoginResult.Success>(login.login(behind, "paul", "voice"))
    assertEquals("access-2", server.requestsTo("/login").single().headers["cf-access-token"])
  }

  @Test
  fun `the sign-in finishes after Android stopped Voice`() = runTest {
    val page = assertNotNull(accessLogin().start(server.url, "typed")).toHttpUrl()

    val restarted = accessLogin()
    restarted.finish("app:/oauth/callback?code=code&state=${page.queryParameter("state")}")

    assertEquals(
      AccessSignIn.Done("typed"),
      restarted.signIn.first { it !is AccessSignIn.Finishing },
    )
    assertNotNull(accessStore.data.first().grants[server.origin])
  }

  @Test
  fun `a redirect that Voice didn't ask for changes nothing`() = runTest {
    val access = accessLogin()
    assertNotNull(access.start(server.url, "typed"))

    access.finish("app:/oauth/callback?code=code&state=other")

    assertNull(access.signIn.value)
    assertNotNull(accessStore.data.first().pending)
  }

  @Test
  fun `a declined sign-in can be tried again`() = runTest {
    val access = accessLogin()
    val page = assertNotNull(access.start(server.url, "typed")).toHttpUrl()

    access.finish("app:/oauth/callback?error=access_denied&state=${page.queryParameter("state")}")

    assertEquals(
      AccessSignIn.Failed("typed"),
      access.signIn.first { it !is AccessSignIn.Finishing },
    )
  }

  @Test
  fun `the challenge starts with a letter or a digit`() {
    repeat(500) { assertTrue(codeChallenge(newCodeVerifier()).first().isLetterOrDigit()) }
  }

  @Test
  fun `requests carry both tokens`() = runTest {
    signedIn()

    assertEquals("1", api().me().id)

    val request = server.requestsTo("/api/me").single()
    assertEquals("access-1", request.headers["cf-access-token"])
    assertEquals("Bearer abs-1", request.headers["Authorization"])
  }

  @Test
  fun `an expired Access token is refreshed before the request`() = runTest {
    signedIn(expiresAt = 0)

    assertEquals("1", api().me().id)

    assertEquals("access-2", server.requestsTo("/api/me").single().headers["cf-access-token"])
    assertEquals("access-refresh-2", accessStore.data.first().grants[server.origin]?.refreshToken)
  }

  @Test
  fun `a 401 of Access refreshes only the Access token`() = runTest {
    signedIn()
    server.accessToken = "revoked"

    assertEquals("1", api().me().id)

    assertEquals(1, server.requestsTo("/token").size)
    assertTrue(server.requestsTo("/auth/refresh").isEmpty())
    assertEquals("abs-1", accountStore.data.first()?.accessToken)
  }

  @Test
  fun `a 401 of Audiobookshelf refreshes only its own token`() = runTest {
    signedIn()
    server.absToken = "expired"

    assertEquals("1", api().me().id)

    assertTrue(server.requestsTo("/token").isEmpty())
    assertEquals("abs-refreshed", accountStore.data.first()?.accessToken)
    assertEquals(false, accountStore.data.first()?.needsLogin)
  }

  @Test
  fun `both tokens are refreshed when both are refused`() = runTest {
    signedIn()
    server.accessToken = "revoked"
    server.absToken = "expired"

    assertEquals("1", api().me().id)

    assertEquals("abs-refreshed", accountStore.data.first()?.accessToken)
    assertEquals(1, server.requestsTo("/token").size)
  }

  @Test
  fun `requests at the same time refresh the Access token once`() = runTest {
    signedIn()
    server.accessToken = "revoked"

    withContext(Dispatchers.IO) { List(8) { async { api().me() } }.awaitAll() }

    assertEquals(1, server.requestsTo("/token").size)
  }

  @Test
  fun `an ended Access session asks for a sign-in and keeps the Audiobookshelf login`() = runTest {
    signedIn()
    val before = accountStore.data.first()
    server.accessToken = "over"
    server.accessRefreshToken = "over"
    val account = account()
    assertEquals(false, account.connection.first()?.needsLogin)

    assertEquals(401, assertFailsWith<HttpException> { api().me() }.code())

    assertEquals(true, account.connection.first()?.needsLogin)
    assertEquals(before, accountStore.data.first())
    assertTrue(server.requestsTo("/auth/refresh").isEmpty())
  }

  @Test
  fun `after a new sign-in the connection goes on without a password`() = runTest {
    signedIn()
    server.accessToken = "over"
    server.accessRefreshToken = "over"
    assertFailsWith<HttpException> { api().me() }
    val access = accessLogin()

    val page = assertNotNull(access.start(server.url, "typed")).toHttpUrl()
    access.finish("app:/oauth/callback?code=code&state=${page.queryParameter("state")}")
    assertIs<AccessSignIn.Done>(access.signIn.first { it !is AccessSignIn.Finishing })

    assertEquals(false, account().connection.first()?.needsLogin)
    assertTrue(access.resume(AudiobookshelfServer(server.url, "2.37.1", passwordLogin = true)))
    verify { sync.sync(force = true) }
    assertEquals("1", api().me().id)
  }

  @Test
  fun `a login that Audiobookshelf declined isn't resumed`() = runTest {
    signedIn()
    accountStore.updateData { it?.copy(needsLogin = true) }

    assertFalse(
      accessLogin().resume(AudiobookshelfServer(server.url, "2.37.1", passwordLogin = true)),
    )
  }

  @Test
  fun `Access that can't be reached looks like a server that is offline`() = runTest {
    signedIn(expiresAt = 0)
    server.accessToken = "newer"
    server.tokenEndpointDown = true
    val before = accessStore.data.first()

    assertFailsWith<IOException> { api().me() }

    assertEquals(before, accessStore.data.first())
    assertEquals(false, accountStore.data.first()?.needsLogin)
  }

  @Test
  fun `Access that forbids the refresh of Audiobookshelf doesn't sign out of Audiobookshelf`() =
    runTest {
      signedIn()
      val before = accountStore.data.first()
      server.absToken = "expired"
      server.accessForbidsRefresh = true

      assertFailsWith<HttpException> { api().me() }

      assertEquals(1, server.requestsTo("/auth/refresh").size)
      assertEquals(before, accountStore.data.first())
    }

  @Test
  fun `a server that no longer has Access in front clears the sign-in`() = runTest {
    signedIn()
    accessStore.updateData { AccessState(needsSignIn = setOf(server.origin)) }
    server.protected = false

    assertEquals("1", api().me().id)

    assertTrue(accessStore.data.first().needsSignIn.isEmpty())
  }

  @Test
  fun `a server that no longer has Access in front works with an expired Access token`() = runTest {
    signedIn(expiresAt = 0)
    server.protected = false
    server.hasDiscovery = false

    assertEquals("1", api().me().id)
  }

  @Test
  fun `an address without parameters doesn't crash`() = runTest {
    val access = accessLogin()
    assertNotNull(access.start(server.url, "typed"))

    access.finish("app:x")

    assertNull(access.signIn.value)
  }

  @Test
  fun `a sign-in the listener went back from stays quiet and leaves the next one alone`() =
    runTest {
      val access = accessLogin()
      val first = assertNotNull(access.start(server.url, "first")).toHttpUrl()
      server.holdTokens = CountDownLatch(1)
      access.finish("app:/oauth/callback?code=code&state=${first.queryParameter("state")}")
      access.clear()
      val _ = access.start(server.url, "second")
      server.holdTokens?.countDown()

      val state = accessStore.data.first { it.grants.isNotEmpty() }

      assertEquals("second", state.pending?.address)
      withContext(Dispatchers.IO) { delay(200) }
      assertNull(access.signIn.value)
    }

  @Test
  fun `a login that Access refused isn't a wrong password`() = runTest {
    signedIn()
    server.accessToken = "over"
    server.accessRefreshToken = "over"

    val result =
      audiobookshelfLogin()
        .login(AudiobookshelfServer(server.url, "2.37.1", passwordLogin = true), "paul", "voice")

    assertEquals(LoginResult.BehindAccess, result)
  }

  @Test
  fun `signing out forgets the Access login`() = runTest {
    signedIn()

    account().signOut()

    assertEquals("access-1", server.requestsTo("/logout").single().headers["cf-access-token"])
    assertEquals(AccessState(), accessStore.data.first())
  }

  @Test
  fun `changing the account keeps the Access login`() = runTest {
    signedIn()

    account().signOut(keepAccess = true)

    assertNotNull(accessStore.data.first().grants[server.origin])
  }

  @Test
  fun `covers get through Access`() = runTest {
    signedIn()

    val cover = loadCover()

    assertEquals("cover", cover)
    val request = server.requestsTo("/api/items/item/cover").single()
    assertEquals("access-1", request.headers["cf-access-token"])
  }

  @Test
  fun `the Access token doesn't follow a redirect to another server`() = runTest {
    signedIn()
    val other = MockWebServer()
    other.start()
    other.use {
      other.enqueue(
        MockResponse.Builder().code(200).addHeader("Content-Type", "image/jpeg").body("x").build(),
      )
      server.redirectCoversTo = other.url("/elsewhere").toString()

      assertEquals("x", loadCover())

      assertNull(other.takeRequest().headers["cf-access-token"])
    }
  }

  @Test
  fun `books stream, download and then play offline`() {
    runBlocking { signedIn() }
    server.accessToken = "revoked"
    val media = AudiobookshelfMedia(context, http, accountStore)
    val uri = Uri.parse("abs://item/book/track/0/7")
    try {
      assertEquals(FakeAccessServer.AUDIO, media.playbackDataSourceFactory.read(uri))
      assertEquals(
        FakeAccessServer.AUDIO.substring(4),
        media.playbackDataSourceFactory.read(uri, position = 4),
      )
      assertTrue(media.cache.keys.isEmpty())

      val download = media.downloadDataSourceFactory.createDataSource() as CacheDataSource
      CacheWriter(download, DataSpec(uri), null, null).cache()
      val files = server.requests.filter { "/file/" in it.url.encodedPath }
      assertEquals("access-2", files.last().headers["cf-access-token"])
      assertEquals("Bearer abs-1", files.last().headers["Authorization"])

      server.close()
      assertEquals(FakeAccessServer.AUDIO, media.playbackDataSourceFactory.read(uri))
    } finally {
      media.cache.release()
    }
  }

  @Test
  fun `a server without Access gets no Access token and no extra requests`() = runTest {
    server.protected = false
    accountStore.updateData { storedAccount() }

    assertIs<FindServerResult.Found>(audiobookshelfLogin().findServer(server.origin))
    assertEquals("1", api().me().id)

    assertEquals(listOf("/status", "/api/me"), server.requests.map { it.url.encodedPath })
    assertTrue(server.requests.all { it.headers["cf-access-token"] == null })
    assertEquals(AccessState(), accessStore.data.first())
    assertNotEquals(true, account().connection.first()?.needsLogin)
  }

  private suspend fun signedIn(expiresAt: Long = Long.MAX_VALUE) {
    accountStore.updateData { storedAccount() }
    accessStore.updateData {
      AccessState(
        grants =
          mapOf(server.origin to AccessGrant("client", "access-1", "access-refresh-1", expiresAt)),
      )
    }
  }

  private fun storedAccount() =
    Account(
      serverUrl = server.url,
      userId = "1",
      username = "paul",
      accessToken = "abs-1",
      refreshToken = "abs-refresh-1",
      libraryIds = listOf("library"),
      serverVersion = "2.37.1",
    )

  private fun api() = http.authenticatedApi(server.url)

  private suspend fun loadCover(): String {
    val covers = ServerCovers(accountStore)
    val imageLoader =
      ImageLoader.Builder(context)
        .components {
          add(covers)
          add(AccessCovers(client))
          add(OkHttpNetworkFetcherFactory(callFactory = { server.client }))
        }
        .diskCache(null)
        .build()
    val fetcher = covers.create("abs://item/item/cover".toUri(), Options(context), imageLoader)!!
    val result = withContext(Dispatchers.IO) { fetcher.fetch() } as SourceFetchResult
    return result.source.use { it.source().readUtf8() }
  }

  private fun DataSource.Factory.read(
    uri: Uri,
    position: Long = 0,
  ): String {
    val source = createDataSource()
    try {
      @Suppress("RETURN_VALUE_NOT_USED")
      source.open(DataSpec.Builder().setUri(uri).setPosition(position).build())
      val buffer = ByteArray(64)
      var size = 0
      while (true) {
        val read = source.read(buffer, size, buffer.size - size)
        if (read == -1) return buffer.decodeToString(0, size)
        size += read
      }
    } finally {
      source.close()
    }
  }

  private fun accessLogin() = CloudflareAccessLogin(context, accessStore, oauth, accountStore, sync)

  private fun audiobookshelfLogin() =
    AudiobookshelfLogin(
      serverFinder = ServerFinder(http),
      previews = LibrariesPreviews(http, context),
      serverAccount = mockk(),
      accountStore = accountStore,
      http = http,
      sync = sync,
      analytics = mockk(relaxed = true),
    )

  private fun account() =
    AudiobookshelfAccount(
      accountStore = accountStore,
      http = http,
      previews = LibrariesPreviews(http, context),
      sync = sync,
      progressSync = mockk(relaxed = true),
      downloads = mockk(relaxed = true),
      contentRepo = mockk { coEvery { all() } returns emptyList() },
      currentBookStore = mockk { every { data } returns flowOf(null) },
      playerController = mockk(),
      analytics = mockk(relaxed = true),
      accessAuth = auth,
    )
}
