package voice.features.playbackScreen.view

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import voice.core.audiobookshelf.DevicePlace
import voice.core.audiobookshelf.PlaceMoved
import voice.core.audiobookshelf.PlaceSync
import voice.core.audiobookshelf.ServerPlace
import voice.core.audiobookshelf.SyncDetails
import voice.core.data.BookId
import voice.core.ui.VoiceTheme

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp")
class PlaceMovedSheetTest {

  @get:Rule val compose = createComposeRule()

  private val answers = mutableListOf<Pair<List<String>, Boolean>>()
  private val atlas = move("Atlas", from = 8_047_000, to = 28_305_000)
  private val tide = move("Low Tide", from = 15_600_000, to = 11_112_000)

  @Test
  fun `the popup always says something about the source`() {
    var source by mutableStateOf<MovedSource>(MovedSource.Loading)
    compose.setContent {
      VoiceTheme { PlaceMovedContent(atlas, source, onGoBack = {}, onKeep = {}) }
    }
    compose.onNodeWithText("Your place moved 5 h 38 min forward").assertExists()
    compose.onNodeWithText("Checking which device moved it…").assertExists()

    source = MovedSource.Failed
    compose.onNodeWithText("Couldn't load which device moved it.").assertExists()

    source = MovedSource.Unknown
    compose.onNodeWithText("The server doesn't know which device moved it.").assertExists()

    source = MovedSource.Known(DevicePlace("KOReader", "Kindle", 0, at = null))
    compose.onNodeWithText("KOReader on Kindle moved you 5 h 38 min forward").assertExists()
  }

  @Test
  fun `a move back says so`() {
    compose.setContent {
      VoiceTheme { PlaceMovedContent(tide, MovedSource.Unknown, onGoBack = {}, onKeep = {}) }
    }
    compose.onNodeWithText("Your place moved 1 h 15 min back").assertExists()
  }

  @Test
  fun `one book goes back`() {
    showSheet(listOf(atlas))

    compose.onNodeWithText("Go back").performClick()
    compose.waitForIdle()

    assertEquals(listOf(listOf("Atlas") to true), answers)
  }

  @Test
  fun `of several books one goes back and the rest are kept`() {
    showSheet(listOf(atlas, tide))
    compose.onNodeWithText("2 books moved").assertExists()

    compose.onNodeWithText("Go back to 4:20:00").performClick()
    compose.onNodeWithText("1 book moved").assertExists()
    compose.onNodeWithText("Keep the new places").performClick()
    compose.waitForIdle()

    assertEquals(listOf(listOf("Low Tide") to true, listOf("Atlas") to false), answers)
  }

  @Test
  fun `the details list each device and mark an unknown time`() {
    showDetails(
      SyncDetails.Loaded(
        server = ServerPlace(28_305_000, updatedAt = null),
        devices =
          listOf(
            DevicePlace("KOReader", "Kindle", 28_305_000, at = null, isSource = true),
            DevicePlace("Voice", "Phone", 8_047_000, at = null, thisPhone = true),
          ),
        allDevices = true,
      ),
    )
    compose.onNodeWithText("This phone and the server agree").assertExists()
    compose.onNodeWithText("KOReader on Kindle", useUnmergedTree = true).assertExists()
    compose.onNodeWithText("Voice on this phone", useUnmergedTree = true).assertExists()
    compose
      .onNodeWithText("time unknown · 5 h 38 min forward", useUnmergedTree = true)
      .assertExists()
  }

  @Test
  fun `the details tell a server at another place and devices that didn't load`() {
    showDetails(
      SyncDetails.Loaded(
        server = ServerPlace(27_585_000, updatedAt = null),
        devices = emptyList(),
        allDevices = false,
      ),
    )
    compose.onNodeWithText("The server is at 7:39:45, 12 min back").assertExists()
    compose.onNodeWithText("Couldn't load the other devices.").assertExists()
    compose.onNodeWithText("Try again").assertExists()
  }

  @Test
  fun `only a playing book may be one report ahead of the server`() {
    val details =
      SyncDetails.Loaded(ServerPlace(100_000, updatedAt = null), emptyList(), allDevices = true)
    fun agrees(
      positionMs: Long,
      speed: Float?,
    ): Boolean {
      val state =
        detailsState(
          PlaceSync.NotSynced(PlaceSync.Reason.Pending),
          CheckedDetails(details, positionMs, speed),
        )
      return (state as DetailsState.Compared).agrees
    }

    assertEquals(true, agrees(140_000, speed = 1F))
    assertEquals(true, agrees(180_000, speed = 2F))
    assertEquals(false, agrees(180_000, speed = 1F))
    assertEquals(false, agrees(140_000, speed = null))
  }

  @Test
  fun `signed out, the details offer no sync`() {
    showDetails(SyncDetails.SignedOut)
    compose.onNodeWithText("Not synced, sign in again").assertExists()
    compose.onAllNodesWithText("Sync now").assertCountEquals(0)
    compose.onAllNodesWithText("Try again").assertCountEquals(0)
  }

  @Test
  fun `labels of close places never overlap or leave the screen`() {
    assertEquals(100 to 500, labelPositions(100, 500, 200, 200, gap = 16, width = 1000))
    assertEquals(100 to 316, labelPositions(100, 110, 200, 200, gap = 16, width = 1000))
    assertEquals(584 to 800, labelPositions(960, 990, 200, 200, gap = 16, width = 1000))
    assertEquals(0 to 216, labelPositions(-5, -5, 200, 200, gap = 16, width = 1000))
  }

  private fun showSheet(moves: List<PlaceMoved>) {
    var moved by mutableStateOf(moves)
    compose.setContent {
      VoiceTheme {
        if (moved.isNotEmpty()) {
          PlaceMovedSheet(
            moved = moved,
            source = { MovedSource.Unknown },
            onAnswer = { answered, undo ->
              answers += answered.map { it.title } to undo
              moved = moved - answered.toSet()
            },
            onClose = {},
          )
        }
      }
    }
  }

  private fun showDetails(details: SyncDetails) {
    compose.setContent {
      VoiceTheme {
        PlaceSyncDetails(
          title = "Atlas",
          placeSync = PlaceSync.NotSynced(PlaceSync.Reason.Pending),
          positionMs = 28_305_000,
          durationMs = 88_764_000,
          chapter = 7,
          checked = CheckedDetails(details, positionMs = 28_305_000, playbackSpeed = null),
          syncing = false,
          onSyncNow = {},
        )
      }
    }
  }

  private fun move(
    title: String,
    from: Long,
    to: Long,
  ) =
    PlaceMoved(
      bookId = BookId(title),
      title = title,
      cover = null,
      positionMs = to,
      previousPositionMs = from,
      durationMs = 88_764_000,
      at = null,
    )
}
