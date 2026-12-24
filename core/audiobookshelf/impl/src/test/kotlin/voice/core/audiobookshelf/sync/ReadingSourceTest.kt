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
import voice.core.audiobookshelf.DevicePlace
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
  fun `the source of a matching place and the other devices are named`() = runBlocking {
    server.enqueue(MockResponse(code = 200, body = sources(percent = 31.4, at = "1798000000")))

    assertEquals(
      listOf(
        DevicePlace(
          app = "KOReader",
          device = "Reader",
          positionMs = 314_000,
          at = Instant.fromEpochSeconds(1_798_000_000),
          isSource = true,
        ),
        DevicePlace(
          app = "Voice",
          device = "Phone",
          positionMs = 200_000,
          at = null,
          thisPhone = true,
        ),
      ),
      devices(),
    )
    assertEquals("/reading-sources?item=item", server.takeRequest().url.encodedPathAndQuery())
  }

  @Test
  fun `a rounded percent of a long book still matches`() = runBlocking {
    server.enqueue(MockResponse(code = 200, body = sources(percent = 31.3, at = "null")))

    val devices =
      devices(
        AbsMediaProgress(libraryItemId = "item", duration = 144_000.0, currentTime = 45_130.0),
      )

    assertEquals("KOReader", devices!!.single { it.isSource }.app)
  }

  @Test
  fun `a finished book has the source of its end, not of an older place`() = runBlocking {
    server.enqueue(MockResponse(code = 200, body = sources(percent = 100.0, at = "null")))
    server.enqueue(MockResponse(code = 200, body = sources(percent = 31.4, at = "1798000000")))
    server.enqueue(MockResponse(code = 200, body = sources(percent = 31.4, at = "1797000000")))
    val finished = progress.copy(isFinished = true, lastUpdate = 1_798_000_010_000)

    val named = List(3) { devices(finished, placeMs = 1_000_000)!!.any { it.isSource } }

    assertEquals(listOf(true, true, false), named)
  }

  @Test
  fun `a place that differs clearly has devices but no source`() = runBlocking {
    server.enqueue(MockResponse(code = 200, body = sources(percent = 35.0, at = "null")))

    assertEquals(listOf(false, false), devices()!!.map { it.isSource })
  }

  @Test
  fun `a book the service doesn't know has no devices`() = runBlocking {
    server.enqueue(MockResponse(code = 404, body = """{"error":"no such book"}"""))

    assertEquals(emptyList(), devices())
  }

  @Test
  fun `a service that is down, broken or behind a sign-in is told apart from no devices`() =
    runBlocking {
      server.enqueue(MockResponse(code = 503, body = """{"error":"down"}"""))
      server.enqueue(MockResponse(code = 200, body = "<html>Sign in</html>"))
      server.enqueue(
        MockResponse(code = 302, headers = okhttp3.Headers.headersOf("Location", "/login")),
      )

      repeat(3) { assertNull(devices()) }
    }

  private suspend fun devices(
    progress: AbsMediaProgress = this.progress,
    placeMs: Long = (progress.currentTime * 1000).toLong(),
  ) =
    readingDevices(api, "item", progress, placeMs) { app, device ->
      app == "Voice" && device == "Phone"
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
