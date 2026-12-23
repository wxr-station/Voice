package voice.core.audiobookshelf

import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow
import voice.core.data.BookId

interface ServerSyncStatus {

  /** product: Null for a book that isn't on a server, or that Voice never confirmed with it. */
  fun place(bookId: BookId): Flow<PlaceSync?>

  val lastSyncAt: Flow<Instant?>

  /** product: Asks the server, so the listener can check the place before they switch devices. */
  suspend fun details(bookId: BookId): SyncDetails

  /** product: A place another device moved, until the listener dismisses it or plays. */
  val placeMoved: Flow<PlaceMoved?>

  /**
   * product: Runs on after the popup is gone. With [undo], goes back to the place of this phone.
   */
  fun dismissPlaceMoved(
    moved: PlaceMoved,
    undo: Boolean,
  )
}

data class PlaceMoved(
  val bookId: BookId,
  val title: String,
  val positionMs: Long,
  val previousPositionMs: Long,
  val durationMs: Long,
  val at: Instant?,
)

sealed interface SyncDetails {

  /**
   * product: The server keeps no session for some apps, so the [lastSession] can be older than the
   * [server] place.
   */
  data class Loaded(
    val server: ServerPlace?,
    val lastSession: LastSession?,
  ) : SyncDetails

  data object Unreachable : SyncDetails

  data object SignedOut : SyncDetails
}

data class ServerPlace(
  val positionMs: Long,
  val updatedAt: Instant?,
  val fromLastSession: Boolean,
  val fromThisPhone: Boolean = false,
  val source: PlaceSource? = null,
)

/** product: The app and device that last moved the place, when the server can tell. */
data class PlaceSource(
  val app: String?,
  val device: String?,
  val at: Instant?,
)

data class LastSession(
  val app: String?,
  val device: String?,
  val thisDevice: Boolean,
  val at: Instant,
  val positionMs: Long,
)

sealed interface PlaceSync {

  data class Synced(
    val at: Instant,
    val fromOtherDevice: Boolean,
  ) : PlaceSync

  data class NotSynced(val reason: Reason) : PlaceSync

  enum class Reason {
    Pending,
    Offline,
    ServerUnreachable,
    SignedOut,
  }
}
