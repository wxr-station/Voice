@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package voice.features.playbackScreen.view

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue.Expanded
import androidx.compose.material3.SheetValue.Hidden
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import voice.core.audiobookshelf.PlaceMoved
import voice.core.audiobookshelf.ServerSyncStatus
import voice.core.common.rootGraphAs
import voice.core.data.BookId
import voice.core.ui.CoverTheme

/** product: Tells the listener once when another device moved places, with a way back for each. */
@Composable
fun PlaceMovedPopup() {
  PlaceMovedPopup(remember { rootGraphAs<PlaceSyncGraph>().serverSyncStatus })
}

@Composable
internal fun PlaceMovedPopup(status: ServerSyncStatus) {
  val moved by remember { status.placesMoved }.collectAsState(initial = emptyList())
  // guard: each answer hides its move until it is stored, and after that the same device can make
  // the same move again
  val answered = remember { mutableStateMapOf<Move, Job>() }
  val scope = rememberCoroutineScope()
  val currentMoved by rememberUpdatedState(moved)
  var round by remember { mutableIntStateOf(0) }
  LaunchedEffect(moved) { answered.forgetStored(moved) }
  val open = moved.filter { it.move !in answered }
  if (open.isEmpty()) return
  val sources = remember { mutableStateMapOf<Move, MovedSource>() }
  // perf: many moved books must not flood a slow server
  val loads = remember { Semaphore(permits = 3) }
  open.forEach { moved ->
    // guard: each move loads its own source, so none shows the one of another move
    key(moved.move) {
      LaunchedEffect(moved.move) {
        movedSource(moved) { loads.withPermit { status.details(moved.bookId) } }
          .collect { sources[moved.move] = it }
      }
    }
  }
  // guard: a move that comes in while the sheet slides away needs a sheet of its own
  key(round) {
    PlaceMovedSheet(
      moved = open,
      source = { sources[it.move] ?: MovedSource.Loading },
      onAnswer = { moves, undo ->
        // ux: the work can take a few seconds on a slow server, the sheet goes at once
        moves.forEach { move ->
          val job = status.dismissPlaceMoved(move, undo)
          answered[move.move] = job
          scope.launch {
            job.join()
            answered.forgetStored(currentMoved)
          }
        }
      },
      onClose = { round++ },
    )
  }
}

/** guard: The time of a move can still change after the listener answered it. */
private data class Move(
  val bookId: BookId,
  val previousPositionMs: Long,
  val positionMs: Long,
)

private fun MutableMap<Move, Job>.forgetStored(moved: List<PlaceMoved>) {
  val waiting = moved.map { it.move }
  keys.filter { getValue(it).isCompleted && it !in waiting }.forEach { remove(it) }
}

private val PlaceMoved.move
  get() = Move(bookId, previousPositionMs, positionMs)

@Composable
internal fun PlaceMovedSheet(
  moved: List<PlaceMoved>,
  source: (PlaceMoved) -> MovedSource,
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
  val single = moved.singleOrNull()?.takeIf { !wasList }
  CoverTheme(single?.cover) {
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
      if (single != null) {
        PlaceMovedContent(
          moved = single,
          source = source(single),
          onGoBack = { close(true) },
          onKeep = { close(false) },
        )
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
}
