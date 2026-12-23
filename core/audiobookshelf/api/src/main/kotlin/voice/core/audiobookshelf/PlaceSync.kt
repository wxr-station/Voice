package voice.core.audiobookshelf

import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow
import voice.core.data.BookId

interface ServerSyncStatus {

  /** product: Null for a book that isn't on a server, or that Voice never confirmed with it. */
  fun place(bookId: BookId): Flow<PlaceSync?>

  val lastSyncAt: Flow<Instant?>
}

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
