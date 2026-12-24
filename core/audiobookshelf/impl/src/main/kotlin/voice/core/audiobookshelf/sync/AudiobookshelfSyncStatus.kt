package voice.core.audiobookshelf.sync

import android.os.Build
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import okhttp3.OkHttpClient
import retrofit2.HttpException
import voice.core.audiobookshelf.DevicePlace
import voice.core.audiobookshelf.PlaceMoved
import voice.core.audiobookshelf.PlaceSync
import voice.core.audiobookshelf.ServerAccount
import voice.core.audiobookshelf.ServerPlace
import voice.core.audiobookshelf.ServerReachability
import voice.core.audiobookshelf.ServerSyncStatus
import voice.core.audiobookshelf.SyncDetails
import voice.core.audiobookshelf.access.AccessAuth
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.account.PreferencesStore
import voice.core.audiobookshelf.account.SyncedProgress
import voice.core.audiobookshelf.account.SyncedProgressStore
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.audiobookshelf.itemId
import voice.core.data.Book
import voice.core.data.BookId
import voice.core.data.isRemote
import voice.core.data.markForPosition
import voice.core.data.repo.BookRepository
import voice.core.logging.api.Logger
import voice.core.playback.playstate.PlayStateManager

@SingleIn(AppScope::class)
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
  private val accessAuth: AccessAuth,
  private val okHttpClient: OkHttpClient,
) : ServerSyncStatus {

  // guard: dismissing a popup must never take the app down
  private val scope =
    CoroutineScope(
      SupervisorJob() +
        Dispatchers.IO +
        CoroutineExceptionHandler { _, throwable ->
          Logger.w(throwable, "Dismissing the moved place failed")
        },
    )
  private val readingSourcesApis = ConcurrentHashMap<String, ReadingSourcesApi>()

  private fun readingSourcesApi(serverUrl: String): ReadingSourcesApi =
    readingSourcesApis.getOrPut(serverUrl) {
      readingSourcesApi(serverUrl, accessAuth.withTokenOnly(okHttpClient))
    }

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
      loadDetails(bookId, itemId, account.serverUrl)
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

  private suspend fun loadDetails(
    bookId: BookId,
    itemId: String,
    serverUrl: String,
  ): SyncDetails.Loaded = coroutineScope {
    val api = http.authenticatedApi(serverUrl)
    // order: this request renews an expired Access token, which the service can't do by itself
    val response = api.progress(itemId)
    // guard: only this answer means no place, a server that just wakes up can send other errors
    if (!response.isSuccessful && response.code() != HTTP_NOT_FOUND) throw HttpException(response)
    val progress = response.body()
    val book = bookRepository.get(bookId)
    val server = progress?.let {
      ServerPlace(
        // mirror: a finished book is at its end, like in [ProgressSync]
        positionMs = book?.progressOnServer(it)?.positionMs ?: (it.currentTime * 1000).toLong(),
        updatedAt = it.lastUpdate.takeIf { time -> time > 0 }?.let(Instant::fromEpochMilliseconds),
      )
    }
    val known = async {
      if (progress == null || server == null) return@async null
      readingDevices(
        api = readingSourcesApi(serverUrl),
        itemId = itemId,
        progress = progress,
        placeMs = server.positionMs,
        isThisPhone = ::isThisPhone,
      )
    }
    val session = api.listeningSessions(itemId, itemsPerPage = 1).sessions.firstOrNull()
    val deviceId = preferencesStore.data.first().deviceId
    val synced = syncedProgressStore.data.first()[bookId.value]
    val devices = known.await()
    SyncDetails.Loaded(
      server = server,
      devices =
        devicePlaces(
          known = devices,
          server = server,
          fromThisPhone =
            server != null &&
              synced?.sentHere == true &&
              abs(synced.positionMs - server.positionMs) <= SESSION_MATCH_SECONDS * 1000,
          session =
            session?.let {
              DevicePlace(
                app = it.deviceInfo?.clientName?.takeIf(String::isNotBlank),
                device = it.deviceInfo?.deviceName?.takeIf(String::isNotBlank),
                positionMs = (it.currentTime * 1000).toLong(),
                at = Instant.fromEpochMilliseconds(it.updatedAt),
                thisPhone = deviceId != null && it.deviceInfo?.deviceId == deviceId,
              )
            },
          fromSession =
            progress != null &&
              session != null &&
              abs(session.currentTime - progress.currentTime) <= SESSION_MATCH_SECONDS &&
              abs(session.updatedAt - progress.lastUpdate) <= SESSION_MATCH_MS,
        ),
      allDevices = progress == null || devices != null,
    )
  }

  // format: the service has no id of this phone, only the names Voice gives the server, so another
  // phone of the same model looks like this one
  private fun isThisPhone(
    app: String?,
    device: String?,
  ): Boolean = app == VOICE_CLIENT_NAME && device?.endsWith(Build.MODEL, ignoreCase = true) == true

  override val placesMoved: Flow<List<PlaceMoved>> =
    combine(
        syncedProgressStore.data,
        bookRepository.flow(),
        playStateManager.playStateFlow,
      ) { synced, books, playState ->
        // ux: never over a book that plays
        if (playState is PlayStateManager.PlayState.Playing) emptyList()
        else placesMoved(synced, books)
      }
      .distinctUntilChanged()

  override fun dismissPlaceMoved(
    moved: PlaceMoved,
    undo: Boolean,
  ): Job {
    // guard: the popup leaves as soon as the move is dismissed, so its scope can't do the work
    return scope.launch {
      val account = accountStore.data.first()?.takeUnless { it.needsLogin }
      val done =
        progressSync.dismissMoved(
          account = account,
          bookId = moved.bookId,
          previousMs = moved.previousPositionMs,
          movedToMs = moved.positionMs,
          undo = undo,
        )
      // guard: the debounce of local changes can miss a move and its undo in a few seconds
      if (undo || !done) sync.sync(force = true)
    }
  }

  override val lastSyncAt: Flow<Instant?> =
    combine(syncedProgressStore.data, preferencesStore.data, progressSync.unsent) {
        synced,
        preferences,
        unsent ->
        // product: while a place is not up, only a full sync where all went up counts
        val confirmed =
          if (unsent.isEmpty()) synced.values.mapNotNull { it.confirmedAt } else emptyList()
        (confirmed + listOfNotNull(preferences.lastSyncAt)).maxOrNull()
      }
      .distinctUntilChanged()
      .map { it?.let(Instant::fromEpochMilliseconds) }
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

internal fun placesMoved(
  synced: Map<String, SyncedProgress>,
  books: List<Book>,
): List<PlaceMoved> =
  books
    .mapNotNull { book ->
      val progress = synced[book.id.value] ?: return@mapNotNull null
      val previous = progress.movedFromMs ?: return@mapNotNull null
      // guard: a place moved here since then is newer than the move
      if (book.movedAwayFrom(progress)) return@mapNotNull null
      PlaceMoved(
        bookId = book.id,
        title = book.name,
        cover = book.coverUrl,
        positionMs = book.position,
        previousPositionMs = previous,
        durationMs = book.duration,
        at = progress.serverLastUpdate.takeIf { it > 0 }?.let(Instant::fromEpochMilliseconds),
        chapter = book.chapterNumberAt(book.position),
        previousChapter = book.chapterNumberAt(previous),
      )
    }
    .sortedByDescending { it.at }

private fun Book.chapterNumberAt(positionMs: Long): Int? {
  if (chapters.sumOf { it.chapterMarks.size } <= 1) return null
  val position = positionAt(positionMs)
  val index = chapters.indexOfFirst { it.id == position.chapterId }
  val chapter = chapters.getOrNull(index) ?: return null
  return chapters.take(index).sumOf { it.chapterMarks.size } +
    chapter.chapterMarks.indexOf(chapter.markForPosition(position.positionInChapter)) +
    1
}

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

private const val SESSION_MATCH_MS = 120_000L
