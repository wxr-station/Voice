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
import voice.core.audiobookshelf.DevicePlace
import voice.core.audiobookshelf.ServerPlace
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
 * product: The last place of each device in the book, or null when they couldn't be loaded. A book
 * the service doesn't know has none.
 */
internal suspend fun readingDevices(
  api: ReadingSourcesApi,
  itemId: String,
  progress: AbsMediaProgress,
  placeMs: Long,
  isThisPhone: (app: String?, device: String?) -> Boolean,
): List<DevicePlace>? {
  if (progress.duration <= 0) return emptyList()
  val response =
    try {
      withTimeoutOrNull(5.seconds) { api.readingSources(itemId) }
    } catch (e: IOException) {
      Logger.d("Could not load the reading sources: ${e::class.simpleName}")
      return null
    } catch (_: SerializationException) {
      Logger.d("The reading sources came in an unexpected form")
      return null
    }
  if (response == null) {
    Logger.d("The reading sources took too long")
    return null
  }
  if (response.code() == HTTP_NOT_FOUND) return emptyList()
  val body = response.body()?.takeIf { response.isSuccessful }
  if (body == null) {
    Logger.d("Could not load the reading sources: HTTP ${response.code()}")
    return null
  }
  // guard: a source that names another place than the server has isn't the source of this one
  // format: the percent is rounded, which in a long book is more than a few seconds
  val tolerance = maxOf(SOURCE_MATCH_SECONDS, progress.duration * SOURCE_MATCH_SHARE)
  fun isAt(seconds: Double): Boolean {
    val percent = body.current.percent ?: return false
    return abs(percent / 100 * progress.duration - seconds) <= tolerance
  }
  // product: a finished book is at its end, whatever time the server has for it. A source at that
  // time only counts when it is as new as the end, or it stopped there before.
  val currentSource =
    body.sources
      .find { it.id == body.current.source }
      ?.takeIf { source ->
        val isNew =
          source.at != null && abs(source.at - progress.lastUpdate / 1000) <= SOURCE_NEW_SECONDS
        isAt(placeMs / 1000.0) || (isNew && isAt(progress.currentTime))
      }
      ?.id
  return body.sources.mapNotNull { source ->
    val app = source.app?.takeIf(String::isNotBlank)
    val device = source.device?.takeIf(String::isNotBlank)
    val seconds =
      source.position
        ?: source.percent?.let { it / 100 * progress.duration }
        ?: progress.currentTime.takeIf { source.id == currentSource }
        ?: return@mapNotNull null
    DevicePlace(
      app = app,
      device = device,
      positionMs = (seconds * 1000).toLong(),
      at = source.at?.let(Instant::fromEpochSeconds),
      thisPhone = isThisPhone(app, device),
      isSource = source.id == currentSource,
    )
  }
}

/**
 * product: The source of the server place first, then the other devices, newest first. What this
 * phone sent itself counts before what others know, as Voice sends seeks without a session. [known]
 * is null when the devices couldn't be loaded, and then [session] is all there is.
 */
internal fun devicePlaces(
  known: List<DevicePlace>?,
  server: ServerPlace?,
  fromThisPhone: Boolean,
  session: DevicePlace?,
  fromSession: Boolean,
): List<DevicePlace> {
  val listed = known?.ifEmpty { null } ?: listOfNotNull(session)
  // format: the service can have a friendlier name for the device of the session
  val listedSession = session?.let {
    val candidates = listed.filter { it.app == session.app && it.isNear(session) }
    candidates.find { it.device == session.device } ?: candidates.singleOrNull() ?: session
  }
  val source =
    when {
      server == null -> null
      fromThisPhone ->
        DevicePlace(
          app = null,
          device = null,
          positionMs = server.positionMs,
          at = server.updatedAt,
          thisPhone = true,
        )
      else -> listed.find { it.isSource } ?: listedSession?.takeIf { fromSession }
    }
  val sourceIsThisPhone =
    fromThisPhone || (fromSession && session?.thisPhone == true && source == listedSession)
  val first =
    source?.copy(
      isSource = true,
      // format: the time in the book of a KOReader place comes from a rounded percent
      positionMs = server?.positionMs ?: source.positionMs,
      // guard: another phone of the same model must not look like this one
      thisPhone = sourceIsThisPhone,
    )
  val others =
    listed
      .filterNot { it == source || (sourceIsThisPhone && it.thisPhone) }
      .map { it.copy(isSource = false) }
      .sortedByDescending { it.at }
  return listOfNotNull(first) + others
}

private fun DevicePlace.isNear(other: DevicePlace): Boolean =
  abs(positionMs - other.positionMs) <= SAME_PLACE_MS

internal const val HTTP_NOT_FOUND = 404
private const val SAME_PLACE_MS = 2_000L
private const val SOURCE_MATCH_SECONDS = 30.0
private const val SOURCE_NEW_SECONDS = 120
private const val SOURCE_MATCH_SHARE = 0.0005
