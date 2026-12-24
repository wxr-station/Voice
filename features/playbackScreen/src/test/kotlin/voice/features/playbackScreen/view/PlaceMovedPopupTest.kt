package voice.features.playbackScreen.view

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import voice.core.audiobookshelf.PlaceMoved
import voice.core.audiobookshelf.ServerSyncStatus
import voice.core.audiobookshelf.SyncDetails
import voice.core.data.BookId
import voice.core.ui.VoiceTheme

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp")
class PlaceMovedPopupTest {

  @get:Rule val compose = createComposeRule()

  @Test
  fun `an answered move stays away until it is stored, then the same move shows again`() {
    val move =
      PlaceMoved(
        bookId = BookId("book"),
        title = "Low Tide",
        cover = null,
        positionMs = 80_000,
        previousPositionMs = 20_000,
        durationMs = 100_000,
        at = null,
      )
    val moved = MutableStateFlow(listOf(move))
    val stored = CompletableDeferred<Unit>()
    val status = mockk<ServerSyncStatus>()
    every { status.placesMoved } returns moved
    coEvery { status.details(any()) } returns SyncDetails.SignedOut
    every { status.dismissPlaceMoved(any(), any()) } returns stored
    compose.setContent { VoiceTheme { PlaceMovedPopup(status) } }

    compose.onNodeWithText("Go back").performClick()
    compose.waitForIdle()
    compose.onNodeWithText("Low Tide").assertDoesNotExist()

    moved.value = emptyList()
    compose.waitForIdle()
    moved.value = listOf(move)
    compose.waitForIdle()
    compose.onNodeWithText("Low Tide").assertDoesNotExist()

    moved.value = emptyList()
    val _ = stored.complete(Unit)
    compose.waitForIdle()
    moved.value = listOf(move)
    compose.waitForIdle()
    compose.onNodeWithText("Low Tide").assertExists()
  }
}
