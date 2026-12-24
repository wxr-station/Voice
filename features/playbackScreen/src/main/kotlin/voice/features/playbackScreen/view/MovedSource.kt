package voice.features.playbackScreen.view

import kotlin.math.abs
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import voice.core.audiobookshelf.DevicePlace
import voice.core.audiobookshelf.PlaceMoved
import voice.core.audiobookshelf.SyncDetails

/** ux: Each state shows in the popup, so a source that doesn't load is never just left out. */
internal sealed interface MovedSource {
  data object Loading : MovedSource

  data object Failed : MovedSource

  data object Unknown : MovedSource

  data class Known(val place: DevicePlace) : MovedSource
}

/** guard: The popup often opens before a phone that just woke up is online, so it tries again. */
internal fun movedSource(
  moved: PlaceMoved,
  details: suspend () -> SyncDetails,
): Flow<MovedSource> = flow {
  emit(MovedSource.Loading)
  for (wait in RETRY_WAITS + null) {
    val source = details().sourceOf(moved)
    emit(source)
    if (source != MovedSource.Failed || wait == null) return@flow
    delay(wait)
  }
}

private fun SyncDetails.sourceOf(moved: PlaceMoved): MovedSource {
  if (this !is SyncDetails.Loaded) return MovedSource.Failed
  val server = server ?: return MovedSource.Unknown
  // guard: the server moved on since, and that source would be the wrong one for this move
  if (abs(server.positionMs - moved.positionMs) > SAME_PLACE_MS) return MovedSource.Failed
  val source = source
  return when {
    source != null -> MovedSource.Known(source)
    allDevices -> MovedSource.Unknown
    else -> MovedSource.Failed
  }
}

private val RETRY_WAITS = listOf(2.seconds, 5.seconds, 10.seconds, 30.seconds)
private const val SAME_PLACE_MS = 5_000L
