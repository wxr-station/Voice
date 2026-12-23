@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package voice.features.playbackScreen.view

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesTo
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import voice.core.audiobookshelf.LastSession
import voice.core.audiobookshelf.PlaceSync
import voice.core.audiobookshelf.ServerLibrary
import voice.core.audiobookshelf.ServerPlace
import voice.core.audiobookshelf.ServerSyncStatus
import voice.core.audiobookshelf.SyncDetails
import voice.core.common.rootGraphAs
import voice.core.data.BookId
import voice.core.strings.R as StringsR
import voice.core.ui.VoiceTheme
import voice.core.ui.clockTime
import voice.core.ui.formatTime

@ContributesTo(AppScope::class)
interface PlaceSyncGraph {
  val serverSyncStatus: ServerSyncStatus
  val serverLibrary: ServerLibrary
}

@Composable
internal fun PlaceSyncButton(
  placeSync: PlaceSync,
  bookId: BookId,
  positionMs: Long,
  durationMs: Long,
  modifier: Modifier = Modifier,
) {
  var open by rememberSaveable { mutableStateOf(false) }
  PlaceSyncLine(placeSync, onClick = { open = true }, modifier = modifier)
  if (!open) return
  val graph = remember { rootGraphAs<PlaceSyncGraph>() }
  val scope = rememberCoroutineScope()
  var reload by remember { mutableIntStateOf(0) }
  var details by remember { mutableStateOf<SyncDetails?>(null) }
  val syncing by graph.serverLibrary.syncing.collectAsState()
  LaunchedEffect(reload) {
    details = null
    details = graph.serverSyncStatus.details(bookId)
  }
  ModalBottomSheet(onDismissRequest = { open = false }) {
    PlaceSyncDetails(
      placeSync = placeSync,
      positionMs = positionMs,
      durationMs = durationMs,
      details = details,
      syncing = syncing || details == null,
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

@Composable
private fun PlaceSyncDetails(
  placeSync: PlaceSync,
  positionMs: Long,
  durationMs: Long,
  details: SyncDetails?,
  syncing: Boolean,
  onSyncNow: () -> Unit,
) {
  Column(
    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 32.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
      Text(
        modifier = Modifier.fillMaxWidth(),
        text = stringResource(StringsR.string.sync_details_title),
        style = MaterialTheme.typography.headlineSmallEmphasized,
        textAlign = TextAlign.Center,
      )
      PlaceSyncLine(placeSync)
    }
    DetailRow(
      label = stringResource(StringsR.string.sync_details_this_phone),
      value = formatTime(positionMs, durationMs),
    )
    when (details) {
      null -> LoadingIndicator(Modifier.size(48.dp).align(Alignment.CenterHorizontally))
      SyncDetails.Unreachable ->
        DetailRow(
          label = stringResource(StringsR.string.sync_details_server),
          value = stringResource(StringsR.string.sync_details_unreachable),
        )
      SyncDetails.SignedOut ->
        DetailRow(
          label = stringResource(StringsR.string.sync_details_server),
          value = stringResource(StringsR.string.sync_details_signed_out),
        )
      is SyncDetails.Loaded -> {
        val server = details.server
        val session = details.lastSession
        DetailRow(
          label = stringResource(StringsR.string.sync_details_server),
          value =
            server?.let {
              val time = formatTime(it.positionMs, durationMs)
              it.updatedAt?.let { at ->
                stringResource(StringsR.string.sync_details_place_synced, time, clockTime(at))
              } ?: time
            } ?: stringResource(StringsR.string.sync_details_nothing),
          detail = sourceText(details),
        )
        if (session != null && server?.fromLastSession != true) {
          DetailRow(
            label = stringResource(StringsR.string.sync_details_last_session),
            value = sessionText(session),
            detail =
              stringResource(
                StringsR.string.sync_details_place_at,
                formatTime(session.positionMs, durationMs),
                clockTime(session.at),
              ),
          )
        }
      }
    }
    Button(
      onClick = onSyncNow,
      enabled = !syncing,
      shapes = ButtonDefaults.shapes(),
      modifier = Modifier.fillMaxWidth().heightIn(min = ButtonDefaults.MediumContainerHeight),
    ) {
      Text(stringResource(StringsR.string.sync_details_sync_now))
    }
  }
}

@Composable
private fun sessionText(session: LastSession): String {
  if (session.thisDevice) return stringResource(StringsR.string.sync_details_this_device)
  val app = session.app
  val device = session.device
  return when {
    app != null && device != null ->
      stringResource(StringsR.string.sync_details_app_on_device, app, device)
    else -> app ?: device ?: stringResource(StringsR.string.sync_details_nothing)
  }
}

@Composable
private fun DetailRow(
  label: String,
  value: String,
  detail: String? = null,
) {
  Column(Modifier.fillMaxWidth()) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelLarge,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(text = value, style = MaterialTheme.typography.bodyLarge)
    if (detail != null) {
      Text(
        text = detail,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@Preview
@Composable
private fun PlaceSyncDetailsPreview() {
  val now = Clock.System.now()
  VoiceTheme {
    PlaceSyncDetails(
      placeSync = PlaceSync.Synced(now - 9.hours, fromOtherDevice = true),
      positionMs = (1.hours + 2.minutes + 31.seconds).inWholeMilliseconds,
      durationMs = 10.hours.inWholeMilliseconds,
      details =
        SyncDetails.Loaded(
          server =
            ServerPlace(
              positionMs = (1.hours + 40.minutes).inWholeMilliseconds,
              updatedAt = now - 2.hours,
              fromLastSession = false,
            ),
          lastSession =
            LastSession(
              app = "Voice",
              device = "Pixel 9",
              thisDevice = true,
              at = now - 9.hours,
              positionMs = (1.hours + 2.minutes + 31.seconds).inWholeMilliseconds,
            ),
        ),
      syncing = false,
      onSyncNow = {},
    )
  }
}

@Composable
internal fun sourceText(details: SyncDetails.Loaded): String? {
  val server = details.server ?: return null
  if (server.fromThisPhone) {
    return stringResource(
      StringsR.string.sync_details_from,
      stringResource(StringsR.string.sync_details_this_device),
    )
  }
  server.source?.let { source ->
    val app = source.app
    val device = source.device
    val who =
      if (app != null && device != null) {
        stringResource(StringsR.string.sync_details_app_on_device, app, device)
      } else {
        app ?: device.orEmpty()
      }
    return source.at?.let {
      stringResource(StringsR.string.sync_details_from_at, who, clockTime(it))
    } ?: stringResource(StringsR.string.sync_details_from, who)
  }
  val session = details.lastSession
  return if (server.fromLastSession && session != null) {
    stringResource(StringsR.string.sync_details_from, sessionText(session))
  } else {
    stringResource(StringsR.string.sync_details_from_other_app)
  }
}
