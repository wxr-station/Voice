package voice.core.audiobookshelf

import kotlin.time.Instant
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import voice.core.data.BookId

interface ServerSyncStatus {

  /** product: Null for a book that isn't on a server, or that Voice never confirmed with it. */
  fun place(bookId: BookId): Flow<PlaceSync?>

  val lastSyncAt: Flow<Instant?>

  /** product: Asks the server, so the listener can check the place before they switch devices. */
  suspend fun details(bookId: BookId): SyncDetails

  /**
   * product: The places other devices moved, newest first, until the listener dismisses them or
   * plays.
   */
  val placesMoved: Flow<List<PlaceMoved>>

  /**
   * product: Runs on after the popup is gone, until the job completes. With [undo], goes back to
   * the place of this phone.
   */
  fun dismissPlaceMoved(
    moved: PlaceMoved,
    undo: Boolean,
  ): Job
}

data class PlaceMoved(
  val bookId: BookId,
  val title: String,
  val cover: String?,
  val positionMs: Long,
  val previousPositionMs: Long,
  val durationMs: Long,
  val at: Instant?,
  val chapter: Int? = null,
  val previousChapter: Int? = null,
)

sealed interface SyncDetails {

  /**
   * product: The source of the [server] place comes first in [devices], then the others, newest
   * first. Without [allDevices], the list only has what Audiobookshelf itself knows.
   */
  data class Loaded(
    val server: ServerPlace?,
    val devices: List<DevicePlace>,
    val allDevices: Boolean,
  ) : SyncDetails {
    val source: DevicePlace?
      get() = devices.find { it.isSource }
  }

  data object Unreachable : SyncDetails

  data object SignedOut : SyncDetails
}

data class ServerPlace(
  val positionMs: Long,
  val updatedAt: Instant?,
)

/** product: The last place of an app on a device. */
data class DevicePlace(
  val app: String?,
  val device: String?,
  val positionMs: Long,
  val at: Instant?,
  val thisPhone: Boolean = false,
  val isSource: Boolean = false,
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
