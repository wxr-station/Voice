package voice.core.audiobookshelf.sync

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import java.io.IOException
import kotlin.math.abs
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import retrofit2.HttpException
import voice.core.audiobookshelf.LastSession
import voice.core.audiobookshelf.PlaceMoved
import voice.core.audiobookshelf.PlaceSource
import voice.core.audiobookshelf.PlaceSync
import voice.core.audiobookshelf.ServerAccount
import voice.core.audiobookshelf.ServerPlace
import voice.core.audiobookshelf.ServerReachability
import voice.core.audiobookshelf.ServerSyncStatus
import voice.core.audiobookshelf.SyncDetails
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.account.PreferencesStore
import voice.core.audiobookshelf.account.SyncedProgress
import voice.core.audiobookshelf.account.SyncedProgressStore
import voice.core.audiobookshelf.api.AbsMediaProgress
import voice.core.audiobookshelf.api.AudiobookshelfApi
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.audiobookshelf.itemId
import voice.core.data.Book
import voice.core.data.BookId
import voice.core.data.isRemote
import voice.core.data.repo.BookRepository
import voice.core.logging.api.Logger
import voice.core.playback.playstate.PlayStateManager

@ContributesBinding(AppScope::class)
@Inject
class AudiobookshelfSyncStatus
internal constructor(
  private val serverAccount: ServerAccount,
  private val sync: AudiobookshelfSync,
  private val progressSync: ProgressSync,
  private val syncedProgressStore: SyncedProgressStore,
  private val preferencesStore: PreferencesStore,
  private val bookRepository: BookRepository,
  private val playStateManager: PlayStateManager,
  private val clock: Clock,
  private val accountStore: AccountStore,
  private val http: AudiobookshelfHttp,
) : ServerSyncStatus {

  override fun place(bookId: BookId): Flow<PlaceSync?> {
    if (!bookId.isRemote) return flowOf(null)
    val connection =
      combine(serverAccount.connection, sync.online, sync.reachability) {
        connection,
        online,
        reachability ->
        Connection(
          signedOut = connection == null || connection.needsLogin,
          online = online,
          reachable = reachability != ServerReachability.Unreachable,
        )
      }
    val local =
      combine(
        syncedProgressStore.data.map { it[bookId.value] },
        bookRepository.flow(bookId),
        playStateManager.playStateFlow.map { it == PlayStateManager.PlayState.Playing(bookId) },
        progressSync.unsent.map { bookId in it },
        ::LocalPlace,
      )
    val now = flow {
      while (true) {
        emit(clock.now())
        delay(10.seconds)
      }
    }
    return combine(connection, local, now, ::placeSync).distinctUntilChanged()
  }

  override suspend fun details(bookId: BookId): SyncDetails {
    val itemId = bookId.itemId ?: return SyncDetails.Unreachable
    val account = accountStore.data.first()
    if (account == null || serverAccount.connection.first()?.needsLogin != false) {
      return SyncDetails.SignedOut
    }
    return try {
      val api = http.authenticatedApi(account.serverUrl)
      val progress = api.progress(itemId).takeIf { it.isSuccessful }?.body()
      val session = api.listeningSessions(itemId, itemsPerPage = 1).sessions.firstOrNull()
      val deviceId = preferencesStore.data.first().deviceId
      SyncDetails.Loaded(
        server =
          progress?.let {
            ServerPlace(
              positionMs = (it.currentTime * 1000).toLong(),
              updatedAt =
                it.lastUpdate.takeIf { time -> time > 0 }?.let(Instant::fromEpochMilliseconds),
              fromLastSession =
                session != null &&
                  abs(session.currentTime - it.currentTime) <= SESSION_MATCH_SECONDS,
              source = readingSource(api, itemId, it),
            )
          },
        lastSession =
          session?.let {
            LastSession(
              app = it.deviceInfo?.clientName?.takeIf(String::isNotBlank),
              device = it.deviceInfo?.deviceName?.takeIf(String::isNotBlank),
              thisDevice = deviceId != null && it.deviceInfo?.deviceId == deviceId,
              at = Instant.fromEpochMilliseconds(it.updatedAt),
              positionMs = (it.currentTime * 1000).toLong(),
            )
          },
      )
    } catch (e: IOException) {
      Logger.d("Could not load the sync details: ${e::class.simpleName}")
      SyncDetails.Unreachable
    } catch (e: HttpException) {
      Logger.w(e, "Could not load the sync details: HTTP ${e.code()}")
      SyncDetails.Unreachable
    } catch (e: SerializationException) {
      Logger.w(e, "The server answered the sync details in an unexpected way")
      SyncDetails.Unreachable
    }
  }

  override val placeMoved: Flow<PlaceMoved?> =
    combine(
        syncedProgressStore.data,
        bookRepository.flow(),
        playStateManager.playStateFlow,
      ) { synced, books, playState ->
        // ux: never over a book that plays
        if (playState is PlayStateManager.PlayState.Playing) return@combine null
        books
          .mapNotNull { book ->
            val progress = synced[book.id.value] ?: return@mapNotNull null
            val previous = progress.movedFromMs ?: return@mapNotNull null
            // guard: a place moved here since then is newer than the move
            if (book.movedAwayFrom(progress)) return@mapNotNull null
            progress.serverLastUpdate to
              PlaceMoved(
                bookId = book.id,
                title = book.name,
                positionMs = book.position,
                previousPositionMs = previous,
                durationMs = book.duration,
                at =
                  progress.serverLastUpdate.takeIf { it > 0 }?.let(Instant::fromEpochMilliseconds),
              )
          }
          .maxByOrNull { it.first }
          ?.second
      }
      .distinctUntilChanged()

  override suspend fun dismissPlaceMoved(
    bookId: BookId,
    undo: Boolean,
  ) {
    progressSync.dismissMoved(bookId, undo)
  }

  override val lastSyncAt: Flow<Instant?> =
    combine(syncedProgressStore.data, preferencesStore.data) { synced, preferences ->
        (synced.values.mapNotNull { it.confirmedAt } + listOfNotNull(preferences.lastSyncAt))
          .maxOrNull()
      }
      .distinctUntilChanged()
      .map { it?.let(Instant::fromEpochMilliseconds) }
}

// guard: the service may be missing or down, then the details stay as Audiobookshelf has them
internal suspend fun readingSource(
  api: AudiobookshelfApi,
  itemId: String,
  progress: AbsMediaProgress,
): PlaceSource? {
  if (progress.duration <= 0) return null
  val response =
    try {
      withTimeoutOrNull(READING_SOURCES_TIMEOUT) { api.readingSources(itemId) }
    } catch (e: IOException) {
      Logger.d("Could not load the reading sources: ${e::class.simpleName}")
      null
    } catch (e: SerializationException) {
      Logger.d("The reading sources came in an unexpected form")
      null
    } ?: return null
  if (!response.isSuccessful) return null
  val current = response.body()?.current ?: return null
  val percent = current.percent ?: return null
  // guard: a place that differs from the one on the server isn't its source
  if (abs(percent - progress.currentTime / progress.duration * 100) > SOURCE_MATCH_PERCENT) {
    return null
  }
  val source = response.body()?.sources?.find { it.id == current.source } ?: return null
  if (source.app.isNullOrBlank() && source.device.isNullOrBlank()) return null
  return PlaceSource(
    app = source.app?.takeIf(String::isNotBlank),
    device = source.device?.takeIf(String::isNotBlank),
    at = source.at?.let(Instant::fromEpochSeconds),
  )
}

internal data class Connection(
  val signedOut: Boolean,
  val online: Boolean,
  val reachable: Boolean,
)

internal data class LocalPlace(
  val synced: SyncedProgress?,
  val book: Book?,
  val playing: Boolean,
  val unsent: Boolean,
)

/** product: Says synced only when nothing newer than the confirmed place waits to go up. */
internal fun placeSync(
  connection: Connection,
  local: LocalPlace,
  now: Instant,
): PlaceSync? {
  val book = local.book
  // guard: while playing, the stored position and the last report each lag up to a report interval
  val slackMs =
    if (local.playing && book != null) (PLAYING_SLACK_MS * book.content.playbackSpeed).toLong()
    else 0L
  val moved = book != null && book.movedAwayFrom(local.synced, slackMs)
  val confirmedAt = local.synced?.confirmedAt
  val problem =
    when {
      !connection.online -> PlaceSync.Reason.Offline
      !connection.reachable -> PlaceSync.Reason.ServerUnreachable
      else -> null
    }
  // product: while playing, a report goes up every 30 seconds, an older place shows it doesn't
  val reportsLag = confirmedAt == null || now.toEpochMilliseconds() - confirmedAt > PLAYING_SLACK_MS
  return when {
    connection.signedOut && (local.playing || moved || local.unsent) ->
      PlaceSync.NotSynced(PlaceSync.Reason.SignedOut)
    local.unsent -> PlaceSync.NotSynced(problem ?: PlaceSync.Reason.ServerUnreachable)
    moved -> PlaceSync.NotSynced(problem ?: PlaceSync.Reason.Pending)
    local.playing && reportsLag && problem != null -> PlaceSync.NotSynced(problem)
    confirmedAt != null ->
      PlaceSync.Synced(Instant.fromEpochMilliseconds(confirmedAt), local.synced.fromOtherDevice)
    else -> null
  }
}

private const val PLAYING_SLACK_MS = 45_000L

private const val SESSION_MATCH_SECONDS = 2.0

private const val SOURCE_MATCH_PERCENT = 1.0

private val READING_SOURCES_TIMEOUT = 5.seconds
