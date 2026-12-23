package voice.core.audiobookshelf.sync

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import voice.core.audiobookshelf.PlaceSync
import voice.core.audiobookshelf.ServerAccount
import voice.core.audiobookshelf.ServerReachability
import voice.core.audiobookshelf.ServerSyncStatus
import voice.core.audiobookshelf.account.PreferencesStore
import voice.core.audiobookshelf.account.SyncedProgress
import voice.core.audiobookshelf.account.SyncedProgressStore
import voice.core.data.Book
import voice.core.data.BookId
import voice.core.data.isRemote
import voice.core.data.repo.BookRepository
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

  override val lastSyncAt: Flow<Instant?> =
    combine(syncedProgressStore.data, preferencesStore.data) { synced, preferences ->
        (synced.values.mapNotNull { it.confirmedAt } + listOfNotNull(preferences.lastSyncAt))
          .maxOrNull()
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
