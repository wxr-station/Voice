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
  private val synced = PlaceSync.Synced(Instant.fromEpochMilliseconds(5_000), false)
  private val connected = Connection(signedOut = false, online = true, reachable = true)
  private val offline = connected.copy(online = false)
  private val serverAway = connected.copy(reachable = false)
  private val signedOut = connected.copy(signedOut = true)
  private val soon = Instant.fromEpochMilliseconds(10_000)
  private val later = Instant.fromEpochMilliseconds(600_000)

  @Test
  fun `a confirmed place is synced`() {
    assertEquals(synced, place(connected, local(positionMs = 30_000)))
  }

  @Test
  fun `a place from another device says so`() {
    assertEquals(
      synced.copy(fromOtherDevice = true),
      place(connected, local(positionMs = 30_000, synced = confirmed.copy(fromOtherDevice = true))),
    )
  }

  @Test
  fun `a failed send is never synced`() {
    assertEquals(
      PlaceSync.NotSynced(Reason.ServerUnreachable),
      place(connected, local(positionMs = 30_000, unsent = true)),
    )
    assertEquals(
      PlaceSync.NotSynced(Reason.Offline),
      place(offline, local(positionMs = 30_000, playing = true, unsent = true)),
    )
  }

  @Test
  fun `a place that moved after a restart waits to go up`() {
    assertEquals(PlaceSync.NotSynced(Reason.Pending), place(connected, local(positionMs = 90_000)))
    assertEquals(PlaceSync.NotSynced(Reason.Offline), place(offline, local(positionMs = 90_000)))
    assertEquals(
      PlaceSync.NotSynced(Reason.ServerUnreachable),
      place(serverAway, local(positionMs = 90_000)),
    )
  }

  @Test
  fun `pressing play on a place that never went up doesn't make it synced`() {
    assertEquals(
      PlaceSync.NotSynced(Reason.Pending),
      place(connected, local(positionMs = 3_600_000, playing = true), later),
    )
  }

  @Test
  fun `while playing the last report counts`() {
    assertEquals(synced, place(connected, local(positionMs = 60_000, playing = true), later))
  }

  @Test
  fun `while playing without the server an old report isn't enough`() {
    assertEquals(
      PlaceSync.NotSynced(Reason.Offline),
      place(offline, local(positionMs = 30_000, playing = true), later),
    )
    assertEquals(
      PlaceSync.NotSynced(Reason.ServerUnreachable),
      place(serverAway, local(positionMs = 30_000, playing = true), later),
    )
  }

  @Test
  fun `fresh reports win over a stale connection state`() {
    assertEquals(synced, place(offline, local(positionMs = 30_000, playing = true), soon))
    assertEquals(synced, place(serverAway, local(positionMs = 30_000, playing = true), soon))
  }

  @Test
  fun `signed out a new place can't go up`() {
    assertEquals(
      PlaceSync.NotSynced(Reason.SignedOut),
      place(signedOut, local(positionMs = 30_000, playing = true)),
    )
    assertEquals(synced, place(signedOut, local(positionMs = 30_000)))
  }

  @Test
  fun `a place stored before this version shows nothing`() {
    val stored =
      audiobookshelfJson.decodeFromString(
        MapSerializer(String.serializer(), SyncedProgress.serializer()),
        """{"abs://item/item":{"positionMs":30000,"finished":false,"serverLastUpdate":10}}""",
      )
    val old = stored.getValue("abs://item/item")
    assertEquals(SyncedProgress(30_000, finished = false, serverLastUpdate = 10), old)
    assertNull(place(connected, local(positionMs = 30_000, synced = old)))
  }

  @Test
  fun `all moved places come newest first, with their chapters`() {
    val moved = confirmed.copy(positionMs = 2_000_000, movedFromMs = 30_000)
    val books = listOf(book(2_000_000, "a"), book(2_000_000, "b"), book(2_000_000, "c"))

    val places =
      placesMoved(
        mapOf(
          "abs://item/a" to moved.copy(serverLastUpdate = 10),
          "abs://item/b" to moved.copy(serverLastUpdate = 20),
          "abs://item/c" to moved.copy(movedFromMs = null),
        ),
        books,
      )

    assertEquals(listOf("abs://item/b", "abs://item/a"), places.map { it.bookId.value })
    assertEquals(listOf(2, 1), places.first().let { listOf(it.chapter, it.previousChapter) })
  }

  @Test
  fun `a book played here since the move isn't told anymore`() {
    val moved = confirmed.copy(positionMs = 2_000_000, movedFromMs = 30_000)

    assertEquals(
      emptyList(),
      placesMoved(mapOf("abs://item/a" to moved), listOf(book(2_500_000, "a"))),
    )
  }

  private fun place(
    connection: Connection,
    local: LocalPlace,
    now: Instant = soon,
  ) = placeSync(connection, local, now)

  private fun local(
    positionMs: Long,
    synced: SyncedProgress = confirmed,
    playing: Boolean = false,
    unsent: Boolean = false,
  ) = LocalPlace(synced, book(positionMs), playing, unsent)

  private fun book(
    positionMs: Long,
    id: String = "item",
  ): Book {
    val item =
      item(
        tracks =
          listOf(
            track(1, 0.0, 1800.0, "a.mp3"),
            track(2, 1800.0, 1800.0, "b.mp3"),
            track(3, 3600.0, 60.0, "c.mp3"),
          ),
        id = id,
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
