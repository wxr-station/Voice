package voice.core.audiobookshelf.sync

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import voice.core.audiobookshelf.PlaceSync
import voice.core.audiobookshelf.ServerAccount
import voice.core.audiobookshelf.ServerReachability
import voice.core.audiobookshelf.ServerSyncStatus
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
  private val bookRepository: BookRepository,
  private val playStateManager: PlayStateManager,
) : ServerSyncStatus {

  override fun place(bookId: BookId): Flow<PlaceSync?> {
    if (!bookId.isRemote) return flowOf(null)
    val problem =
      combine(serverAccount.connection, sync.online, sync.reachability) {
        connection,
        online,
        reachability ->
        when {
          connection == null || connection.needsLogin -> PlaceSync.Reason.SignedOut
          !online -> PlaceSync.Reason.Offline
          reachability == ServerReachability.Unreachable -> PlaceSync.Reason.ServerUnreachable
          else -> null
        }
      }
    val local =
      combine(
        syncedProgressStore.data.map { it[bookId.value] },
        bookRepository.flow(bookId),
        playStateManager.playStateFlow.map { it == PlayStateManager.PlayState.Playing(bookId) },
        progressSync.unsent.map { bookId in it },
        ::LocalPlace,
      )
    return combine(problem, local, ::placeSync).distinctUntilChanged()
  }

  override val lastSyncAt: Flow<Instant?> =
    syncedProgressStore.data
      .map { synced -> synced.values.mapNotNull { it.confirmedAt }.maxOrNull() }
      .distinctUntilChanged()
      .map { it?.let(Instant::fromEpochMilliseconds) }
}

internal data class LocalPlace(
  val synced: SyncedProgress?,
  val book: Book?,
  val playing: Boolean,
  val unsent: Boolean,
)

/** product: Says synced only when nothing newer than the confirmed place waits to go up. */
internal fun placeSync(
  problem: PlaceSync.Reason?,
  local: LocalPlace,
): PlaceSync? {
  // guard: while playing, the stored position lags behind what the last report sent
  val moved = !local.playing && local.book != null && local.book.movedAwayFrom(local.synced)
  val confirmedAt = local.synced?.confirmedAt
  return when {
    // product: a place that moves while the server is away can't be in sync
    problem != null && (local.playing || moved || local.unsent) -> PlaceSync.NotSynced(problem)
    local.unsent -> PlaceSync.NotSynced(PlaceSync.Reason.ServerUnreachable)
    moved -> PlaceSync.NotSynced(PlaceSync.Reason.Pending)
    confirmedAt != null ->
      PlaceSync.Synced(Instant.fromEpochMilliseconds(confirmedAt), local.synced.fromOtherDevice)
    else -> null
  }
}
