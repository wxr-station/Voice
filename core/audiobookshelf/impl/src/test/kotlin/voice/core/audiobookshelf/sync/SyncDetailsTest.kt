package voice.core.audiobookshelf.sync

import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import voice.core.audiobookshelf.AudiobookshelfConnection
import voice.core.audiobookshelf.MemoryBookRepository
import voice.core.audiobookshelf.MemoryDataStore
import voice.core.audiobookshelf.ServerAccount
import voice.core.audiobookshelf.SyncDetails
import voice.core.audiobookshelf.access.AccessAuth
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.account.Preferences
import voice.core.audiobookshelf.account.PreferencesStore
import voice.core.audiobookshelf.account.SyncedProgressStore
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.data.Book
import voice.core.data.BookId
import voice.core.data.CustomMetadata
import voice.core.playback.playstate.PlayStateManager

// platform: runTest skips time, so the timeout would end each real request at once
class SyncDetailsTest {

  private val server = MockWebServer()
  private val bookId = BookId("abs://item/item")
  private var progress = MockResponse(code = 404)
  private var sources = MockResponse(code = 404)

  @Before
  fun setUp() {
    server.dispatcher =
      object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse =
          when (request.url.encodedPath) {
            "/api/me/progress/item" -> progress
            "/reading-sources" -> sources
            else -> MockResponse(code = 200, body = """{"sessions":[]}""")
          }
      }
    server.start()
  }

  @After
  fun tearDown() {
    server.close()
  }

  @Test
  fun `a book finished on another device has its source, at the end of the book`() = runBlocking {
    progress =
      MockResponse(
        code = 200,
        body = """{"duration":120.0,"currentTime":50.0,"isFinished":true,"lastUpdate":10}""",
      )
    sources =
      MockResponse(
        code = 200,
        body =
          """
          {"current":{"percent":100.0,"source":"k"},
           "sources":[{"id":"k","app":"KOReader","device":"Reader","at":10,"percent":100.0}]}
          """,
      )

    val details = details() as SyncDetails.Loaded

    assertEquals(120_000, details.server?.positionMs)
    assertEquals("KOReader", details.source?.app)
  }

  @Test
  fun `only a missing place means that the server has none`() = runBlocking {
    progress = MockResponse(code = 503)
    assertEquals(SyncDetails.Unreachable, details())

    progress = MockResponse(code = 404)
    assertEquals(SyncDetails.Loaded(null, emptyList(), allDevices = true), details())
  }

  private suspend fun details(): SyncDetails {
    val accountStore =
      AccountStore(
        MemoryDataStore<Account?>(
          Account(
            serverUrl = server.url("/").toString(),
            userId = "user",
            username = "paul",
            accessToken = "access",
            refreshToken = "refresh",
            libraryIds = listOf("library"),
            serverVersion = "2.37.1",
          ),
        ),
      )
    val connection = mockk<AudiobookshelfConnection> { every { needsLogin } returns false }
    val serverAccount = mockk<ServerAccount>()
    every { serverAccount.connection } returns flowOf(connection)
    val accessAuth = mockk<AccessAuth>()
    every { accessAuth.withTokenOnly(any()) } returns OkHttpClient()
    return AudiobookshelfSyncStatus(
        serverAccount = serverAccount,
        sync = mockk(),
        progressSync = mockk { every { unsent } returns MutableStateFlow(emptySet()) },
        syncedProgressStore = SyncedProgressStore(MemoryDataStore(emptyMap())),
        preferencesStore = PreferencesStore(MemoryDataStore(Preferences())),
        bookRepository = MemoryBookRepository(book()),
        playStateManager = PlayStateManager(),
        clock = Clock.System,
        accountStore = accountStore,
        http = AudiobookshelfHttp(accountStore, OkHttpClient()),
        accessAuth = accessAuth,
        okHttpClient = OkHttpClient(),
      )
      .details(bookId)
  }

  private fun book(): Book {
    val item =
      item(
        tracks = listOf(track(1, 0.0, 60.0, "a.mp3"), track(2, 60.0, 60.0, "b.mp3")),
        id = "item",
      )
    val chapters = item.chapters()!!
    val content = item.toBookContent(chapters, existing = null)
    return Book(content, chapters, CustomMetadata(content.id))
  }
}
