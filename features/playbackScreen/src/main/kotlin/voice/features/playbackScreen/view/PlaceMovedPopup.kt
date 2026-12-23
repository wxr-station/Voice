package voice.features.playbackScreen.view

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import voice.core.audiobookshelf.PlaceMoved
import voice.core.audiobookshelf.SyncDetails
import voice.core.common.rootGraphAs
import voice.core.data.BookId
import voice.core.strings.R as StringsR
import voice.core.ui.VoiceTheme
import voice.core.ui.bookText
import voice.core.ui.clockTime
import voice.core.ui.formatTime

/** product: Tells the listener once when another device moved a place, with a way back. */
@Composable
fun PlaceMovedPopup() {
  val graph = remember { rootGraphAs<PlaceSyncGraph>() }
  val moved by remember { graph.serverSyncStatus.placeMoved }.collectAsState(initial = null)
  var dismissed by remember { mutableStateOf<PlaceMoved?>(null) }
  val current = moved?.takeIf { it != dismissed } ?: return
  // guard: each move loads its own source, so the popup never shows the one of another move
  key(current) {
    val details by
      produceState<SyncDetails?>(initialValue = null) {
        value = graph.serverSyncStatus.details(current.bookId)
      }
    PlaceMovedDialog(
      moved = current,
      source = (details as? SyncDetails.Loaded)?.let { sourceText(it) },
      onDismiss = { undo ->
        // ux: the work can take a few seconds on a slow server, the popup goes at once
        dismissed = current
        graph.serverSyncStatus.dismissPlaceMoved(current, undo)
      },
    )
  }
}

@Composable
private fun PlaceMovedDialog(
  moved: PlaceMoved,
  source: String?,
  onDismiss: (undo: Boolean) -> Unit,
) {
  val previous = formatTime(moved.previousPositionMs, moved.durationMs)
  AlertDialog(
    onDismissRequest = { onDismiss(false) },
    title = { Text(stringResource(StringsR.string.place_moved_title)) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
          text = moved.title,
          style = MaterialTheme.typography.titleMedium.bookText(),
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        val now = formatTime(moved.positionMs, moved.durationMs)
        Text(
          moved.at?.let { stringResource(StringsR.string.place_moved_now, now, clockTime(it)) }
            ?: now,
        )
        source?.let { Text(it) }
        Text(stringResource(StringsR.string.place_moved_before, previous))
      }
    },
    confirmButton = {
      TextButton(onClick = { onDismiss(false) }) {
        Text(stringResource(StringsR.string.place_moved_ok))
      }
    },
    dismissButton = {
      TextButton(onClick = { onDismiss(true) }) {
        Text(stringResource(StringsR.string.place_moved_undo, previous))
      }
    },
  )
}

@Preview
@Composable
private fun PlaceMovedDialogPreview() {
  VoiceTheme {
    PlaceMovedDialog(
      moved =
        PlaceMoved(
          bookId = BookId("abs://item/1"),
          title = "The Fabulous Geysha",
          positionMs = (1.hours + 2.minutes).inWholeMilliseconds,
          previousPositionMs = 58.minutes.inWholeMilliseconds,
          durationMs = 10.hours.inWholeMilliseconds,
          at = Clock.System.now() - 9.hours,
        ),
      source = "From another app",
      onDismiss = {},
    )
  }
}
