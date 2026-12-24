@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package voice.features.playbackScreen.view

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue.Expanded
import androidx.compose.material3.SheetValue.Hidden
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import voice.core.audiobookshelf.PlaceMoved
import voice.core.common.rootGraphAs
import voice.core.ui.CoverTheme

/** product: Tells the listener once when another device moved places, with a way back for each. */
@Composable
fun PlaceMovedPopup() {
  val status = remember { rootGraphAs<PlaceSyncGraph>().serverSyncStatus }
  val moved by remember { status.placesMoved }.collectAsState(initial = emptyList())
  var answered by remember { mutableStateOf(emptySet<PlaceMoved>()) }
  var round by remember { mutableIntStateOf(0) }
  val open = moved.filter { it !in answered }
  if (open.isEmpty()) return
  // guard: a move that comes in while the sheet slides away needs a sheet of its own
  key(round) {
    PlaceMovedSheet(
      moved = open,
      source = { move ->
        // guard: each move loads its own source, so none shows the one of another move
        val source by
          produceState<MovedSource>(MovedSource.Loading, move) {
            movedSource(move) { status.details(move.bookId) }.collect { value = it }
          }
        source
      },
      onAnswer = { moves, undo ->
        // ux: the work can take a few seconds on a slow server, the sheet goes at once
        answered = answered + moves
        moves.forEach { status.dismissPlaceMoved(it, undo) }
      },
      onClose = { round++ },
    )
  }
}

@Composable
internal fun PlaceMovedSheet(
  moved: List<PlaceMoved>,
  source: @Composable (PlaceMoved) -> MovedSource,
  onAnswer: (moves: List<PlaceMoved>, undo: Boolean) -> Unit,
  onClose: () -> Unit,
) {
  val sheetState =
    rememberBottomSheetState(initialValue = Hidden, enabledValues = setOf(Hidden, Expanded))
  val scope = rememberCoroutineScope()
  // guard: the first choice wins, so taps while the sheet slides away can't change it
  var closing by remember { mutableStateOf(false) }
  // ux: a list stays a list when the listener takes all books but one back
  var wasList by remember { mutableStateOf(false) }
  val close: (Boolean) -> Unit = { undo ->
    if (!closing) {
      closing = true
      scope.launch {
        try {
          sheetState.hide()
        } finally {
          onAnswer(moved, undo)
          onClose()
        }
      }
    }
  }
  ModalBottomSheet(
    onDismissRequest = {
      if (!closing) {
        closing = true
        onAnswer(moved, false)
        onClose()
      }
    },
    sheetState = sheetState,
  ) {
    val single = moved.singleOrNull()
    if (single != null && !wasList) {
      CoverTheme(single.cover) {
        PlaceMovedContent(
          moved = single,
          source = source(single),
          onGoBack = { close(true) },
          onKeep = { close(false) },
        )
      }
    } else {
      PlacesMovedContent(
        moved = moved,
        source = source,
        onGoBack = { move ->
          if (moved.size == 1) {
            close(true)
          } else if (!closing) {
            wasList = true
            onAnswer(listOf(move), true)
          }
        },
        onKeep = { close(false) },
      )
    }
  }
}
