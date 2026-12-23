package voice.core.audiobookshelf.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import voice.core.audiobookshelf.PlaceSource
import voice.core.audiobookshelf.api.AbsMediaProgress

// platform: runTest skips time, so the timeout would end each real request at once
class ReadingSourceTest {

  private val server = MockWebServer()
  private lateinit var api: ReadingSourcesApi
  private val progress =
    AbsMediaProgress(libraryItemId = "item", duration = 1000.0, currentTime = 314.0)

  @Before
  fun setUp() {
    server.start()
    val url = server.url("/").toString()
    api = readingSourcesApi(url, OkHttpClient())
  }

  @After
  fun tearDown() {
    server.close()
  }

  @Test
  fun `the source of a matching place is named`() = runBlocking {
    server.enqueue(MockResponse(code = 200, body = sources(percent = 31.4, at = "1798000000")))

    assertEquals(
      PlaceSource("KOReader", "Reader", Instant.fromEpochSeconds(1_798_000_000)),
      readingSource(api, "item", progress),
    )
    assertEquals("/reading-sources?item=item", server.takeRequest().url.encodedPathAndQuery())
  }

  @Test
  fun `a source without a time is still named`() = runBlocking {
    server.enqueue(MockResponse(code = 200, body = sources(percent = 31.4, at = "null")))

    assertEquals(PlaceSource("KOReader", "Reader", null), readingSource(api, "item", progress))
  }

  @Test
  fun `a redirect to a sign-in page has no source`() = runBlocking {
    server.enqueue(
      MockResponse(code = 302, headers = okhttp3.Headers.headersOf("Location", "/login")),
    )

    assertNull(readingSource(api, "item", progress))
  }

  @Test
  fun `a rounded percent of a long book still matches`() = runBlocking {
    server.enqueue(MockResponse(code = 200, body = sources(percent = 31.3, at = "null")))

    assertEquals(
      PlaceSource("KOReader", "Reader", null),
      readingSource(
        api,
        "item",
        AbsMediaProgress(libraryItemId = "item", duration = 144_000.0, currentTime = 45_130.0),
      ),
    )
  }

  @Test
  fun `a place that differs clearly has no source`() = runBlocking {
    server.enqueue(MockResponse(code = 200, body = sources(percent = 35.0, at = "null")))

    assertNull(readingSource(api, "item", progress))
  }

  @Test
  fun `a missing or broken service has no source`() = runBlocking {
    server.enqueue(MockResponse(code = 404, body = """{"error":"no such book"}"""))
    server.enqueue(MockResponse(code = 503, body = """{"error":"down"}"""))
    server.enqueue(MockResponse(code = 200, body = "<html>Sign in</html>"))
    server.enqueue(
      MockResponse(
        code = 200,
        body = """{"current":{"percent":31.4,"source":null,"changedAt":null},"sources":[]}""",
      ),
    )

    repeat(4) { assertNull(readingSource(api, "item", progress)) }
  }

  private fun sources(
    percent: Double,
    at: String,
  ) =
    """
    {"current":{"percent":$percent,"source":"k","changedAt":$at},
     "sources":[
       {"id":"k","app":"KOReader","device":"Reader","deviceId":"d","kind":"read","at":$at,"sentAt":null,"percent":$percent,"position":null},
       {"id":"v","app":"Voice","device":"Phone","deviceId":null,"kind":"listen","at":null,"sentAt":null,"percent":20.0,"position":200.0}
     ]}
    """
}

private fun okhttp3.HttpUrl.encodedPathAndQuery() = encodedPath + "?" + encodedQuery
