package voice.core.audiobookshelf.sync

import java.io.IOException
import kotlin.math.abs
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.create
import retrofit2.http.GET
import retrofit2.http.Query
import voice.core.audiobookshelf.PlaceSource
import voice.core.audiobookshelf.api.AbsMediaProgress
import voice.core.audiobookshelf.api.ReadingSourcesResponse
import voice.core.audiobookshelf.audiobookshelfJson
import voice.core.logging.api.Logger

/** format: Not part of Audiobookshelf. A small service next to it, which may be missing. */
internal interface ReadingSourcesApi {

  @GET("reading-sources")
  suspend fun readingSources(@Query("item") itemId: String): Response<ReadingSourcesResponse>
}

internal fun readingSourcesApi(
  serverUrl: String,
  client: OkHttpClient,
): ReadingSourcesApi =
  Retrofit.Builder()
    .baseUrl(serverUrl)
    .client(client.newBuilder().followRedirects(false).build())
    .addConverterFactory(audiobookshelfJson.asConverterFactory("application/json".toMediaType()))
    .build()
    .create()

/**
 * guard: When the service is missing, down or slow, the details stay as Audiobookshelf has them.
 */
internal suspend fun readingSource(
  api: ReadingSourcesApi,
  itemId: String,
  progress: AbsMediaProgress,
): PlaceSource? {
  if (progress.duration <= 0) return null
  val response =
    try {
      withTimeoutOrNull(5.seconds) { api.readingSources(itemId) }
    } catch (e: IOException) {
      Logger.d("Could not load the reading sources: ${e::class.simpleName}")
      null
    } catch (_: SerializationException) {
      Logger.d("The reading sources came in an unexpected form")
      null
    } ?: return null
  val body = response.body()?.takeIf { response.isSuccessful } ?: return null
  val percent = body.current.percent ?: return null
  // guard: a source that names another place than the server has isn't the source of this one
  // format: the percent is rounded, which in a long book is more than a few seconds
  val tolerance = maxOf(SOURCE_MATCH_SECONDS, progress.duration * SOURCE_MATCH_SHARE)
  if (abs(percent / 100 * progress.duration - progress.currentTime) > tolerance) {
    return null
  }
  val source = body.sources.find { it.id == body.current.source } ?: return null
  val app = source.app?.takeIf(String::isNotBlank)
  val device = source.device?.takeIf(String::isNotBlank)
  if (app == null && device == null) return null
  return PlaceSource(app = app, device = device, at = source.at?.let(Instant::fromEpochSeconds))
}

private const val SOURCE_MATCH_SECONDS = 30.0
private const val SOURCE_MATCH_SHARE = 0.0005
