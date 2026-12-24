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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesTo
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import voice.core.audiobookshelf.PlaceSync
import voice.core.audiobookshelf.ServerLibrary
import voice.core.audiobookshelf.ServerSyncStatus
import voice.core.audiobookshelf.SyncDetails
import voice.core.common.rootGraphAs
import voice.core.data.BookId

@ContributesTo(AppScope::class)
interface PlaceSyncGraph {
  val serverSyncStatus: ServerSyncStatus
  val serverLibrary: ServerLibrary
}

@Composable
internal fun PlaceSyncButton(
  placeSync: PlaceSync,
  bookId: BookId,
  title: String,
  positionMs: Long,
  durationMs: Long,
  chapter: Int?,
  playbackSpeed: Float?,
  modifier: Modifier = Modifier,
) {
  var open by rememberSaveable { mutableStateOf(false) }
  PlaceSyncLine(placeSync, onClick = { open = true }, modifier = modifier)
  if (!open) return
  val graph = remember { rootGraphAs<PlaceSyncGraph>() }
  val scope = rememberCoroutineScope()
  var reload by remember { mutableIntStateOf(0) }
  var checked by remember { mutableStateOf<CheckedDetails?>(null) }
  val currentPositionMs by rememberUpdatedState(positionMs)
  val currentSpeed by rememberUpdatedState(playbackSpeed)
  val syncing by graph.serverLibrary.syncing.collectAsState()
  LaunchedEffect(reload) { checked = null }
  // guard: a sync, a report or a jump while the sheet is open makes the last answer an old one
  val pausedAtMs = positionMs.takeIf { playbackSpeed == null }
  LaunchedEffect(reload, placeSync, pausedAtMs) {
    val last = checked
    if (last != null) {
      // ux: the last result doesn't fit the new place, so it must not show next to it
      if (pausedAtMs != null && abs(pausedAtMs - last.positionMs) > SAME_PLACE_MS) checked = null
      // order: the place of a pause or a jump goes up a moment later
      delay(RECHECK_WAIT)
    }
    val details = graph.serverSyncStatus.details(bookId)
    // ux: a list that is there stays when only a check in the background fails
    if (details == SyncDetails.Unreachable && checked != null) return@LaunchedEffect
    // guard: a book that plays moves on from this answer of the server
    checked = CheckedDetails(details, currentPositionMs, currentSpeed)
  }
  ModalBottomSheet(
    onDismissRequest = { open = false },
    sheetState =
      rememberBottomSheetState(initialValue = Hidden, enabledValues = setOf(Hidden, Expanded)),
  ) {
    PlaceSyncDetails(
      title = title,
      placeSync = placeSync,
      positionMs = positionMs,
      durationMs = durationMs,
      chapter = chapter,
      checked = checked,
      syncing = syncing,
      onSyncNow = {
        scope.launch {
          graph.serverLibrary.sync(force = true)
          // order: the sync starts a moment later, and the details are read once it is done
          withTimeoutOrNull(2.seconds) { graph.serverLibrary.syncing.first { it } }
          graph.serverLibrary.syncing.first { !it }
          reload++
        }
      },
    )
  }
}

private val RECHECK_WAIT = 1500.milliseconds
