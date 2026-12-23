package voice.core.audiobookshelf.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import voice.core.audiobookshelf.PlaceSync
import voice.core.audiobookshelf.PlaceSync.Reason
import voice.core.audiobookshelf.account.SyncedProgress
import voice.core.audiobookshelf.audiobookshelfJson
import voice.core.data.Book
import voice.core.data.CustomMetadata

class PlaceSyncTest {

  private val confirmed =
    SyncedProgress(30_000, finished = false, serverLastUpdate = 10, confirmedAt = 5_000)

  @Test
  fun `a confirmed place is synced`() {
    assertEquals(
      PlaceSync.Synced(Instant.fromEpochMilliseconds(5_000), fromOtherDevice = false),
      placeSync(null, local(positionMs = 30_000)),
    )
  }

  @Test
  fun `a place from another device says so`() {
    assertEquals(
      PlaceSync.Synced(Instant.fromEpochMilliseconds(5_000), fromOtherDevice = true),
      placeSync(null, local(positionMs = 30_000, synced = confirmed.copy(fromOtherDevice = true))),
    )
  }

  @Test
  fun `a failed send is never synced`() {
    assertEquals(
      PlaceSync.NotSynced(Reason.ServerUnreachable),
      placeSync(null, local(positionMs = 30_000, unsent = true)),
    )
    assertEquals(
      PlaceSync.NotSynced(Reason.Offline),
      placeSync(Reason.Offline, local(positionMs = 30_000, playing = true, unsent = true)),
    )
  }

  @Test
  fun `a place that moved after a restart waits to go up`() {
    assertEquals(
      PlaceSync.NotSynced(Reason.Pending),
      placeSync(null, local(positionMs = 90_000)),
    )
    assertEquals(
      PlaceSync.NotSynced(Reason.Offline),
      placeSync(Reason.Offline, local(positionMs = 90_000)),
    )
  }

  @Test
  fun `while playing the last report counts`() {
    assertEquals(
      PlaceSync.Synced(Instant.fromEpochMilliseconds(5_000), fromOtherDevice = false),
      placeSync(null, local(positionMs = 90_000, playing = true)),
    )
  }

  @Test
  fun `while playing offline nothing goes up`() {
    assertEquals(
      PlaceSync.NotSynced(Reason.Offline),
      placeSync(Reason.Offline, local(positionMs = 30_000, playing = true)),
    )
    assertEquals(
      PlaceSync.NotSynced(Reason.ServerUnreachable),
      placeSync(Reason.ServerUnreachable, local(positionMs = 30_000, playing = true)),
    )
  }

  @Test
  fun `signed out a new place can't go up`() {
    assertEquals(
      PlaceSync.NotSynced(Reason.SignedOut),
      placeSync(Reason.SignedOut, local(positionMs = 30_000, playing = true)),
    )
    assertEquals(
      PlaceSync.Synced(Instant.fromEpochMilliseconds(5_000), fromOtherDevice = false),
      placeSync(Reason.SignedOut, local(positionMs = 30_000)),
    )
  }

  @Test
  fun `a place stored before this version shows nothing`() {
    val stored =
      audiobookshelfJson.decodeFromString(
        MapSerializer(String.serializer(), SyncedProgress.serializer()),
        """{"abs://item/item":{"positionMs":30000,"finished":false,"serverLastUpdate":10}}""",
      )
    val synced = stored.getValue("abs://item/item")
    assertEquals(SyncedProgress(30_000, finished = false, serverLastUpdate = 10), synced)
    assertNull(placeSync(null, local(positionMs = 30_000, synced = synced)))
  }

  private fun local(
    positionMs: Long,
    synced: SyncedProgress = confirmed,
    playing: Boolean = false,
    unsent: Boolean = false,
  ) = LocalPlace(synced, book(positionMs), playing, unsent)

  private fun book(positionMs: Long): Book {
    val item =
      item(
        tracks = listOf(track(1, 0.0, 60.0, "a.mp3"), track(2, 60.0, 60.0, "b.mp3")),
        id = "item",
      )
    val chapters = item.chapters()!!
    val content = item.toBookContent(chapters, existing = null)
    return Book(content, chapters, CustomMetadata(content.id)).let { book ->
      val position = book.positionAt(positionMs)
      book.update {
        it.copy(currentChapter = position.chapterId, positionInChapter = position.positionInChapter)
      }
    }
  }
}
