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
}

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
