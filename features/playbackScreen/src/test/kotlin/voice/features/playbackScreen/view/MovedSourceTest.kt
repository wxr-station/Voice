package voice.features.playbackScreen.view

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import voice.core.audiobookshelf.DevicePlace
import voice.core.audiobookshelf.PlaceMoved
import voice.core.audiobookshelf.ServerPlace
import voice.core.audiobookshelf.SyncDetails
import voice.core.data.BookId

class MovedSourceTest {

  private val moved =
    PlaceMoved(
      bookId = BookId("book"),
      title = "Low Tide",
      cover = null,
      positionMs = 80_000,
      previousPositionMs = 20_000,
      durationMs = 100_000,
      at = null,
    )
  private val reader = DevicePlace("KOReader", "Kindle", 80_000, at = null, isSource = true)

  @Test
  fun `a source that didn't load at first is named after a retry`() = runTest {
    assertEquals(
      listOf(MovedSource.Loading, MovedSource.Failed, MovedSource.Known(reader)),
      sources(SyncDetails.Unreachable, loaded(reader)),
    )
  }

  @Test
  fun `a source that never loads is told, and the retries end`() = runTest {
    val sources = sources(*Array(5) { SyncDetails.Unreachable })

    assertEquals(listOf(MovedSource.Loading) + List(5) { MovedSource.Failed }, sources)
  }

  @Test
  fun `devices that didn't load are a failure, a server that can't tell is not`() = runTest {
    assertEquals(
      listOf(MovedSource.Loading, MovedSource.Failed, MovedSource.Unknown),
      sources(loaded(allDevices = false), loaded()),
    )
  }

  @Test
  fun `the source of a newer place isn't named for this move`() = runTest {
    assertEquals(
      listOf(MovedSource.Loading, MovedSource.Failed, MovedSource.Known(reader)),
      sources(loaded(reader, positionMs = 95_000), loaded(reader)),
    )
  }

  private suspend fun sources(vararg answers: SyncDetails): List<MovedSource> {
    val left = answers.toMutableList()
    return movedSource(moved) { left.removeAt(0) }.toList()
  }

  private fun loaded(
    vararg devices: DevicePlace,
    positionMs: Long = 80_000,
    allDevices: Boolean = true,
  ) = SyncDetails.Loaded(ServerPlace(positionMs, updatedAt = null), devices.toList(), allDevices)
}
