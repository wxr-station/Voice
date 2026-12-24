@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package voice.features.playbackScreen.view

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import voice.core.audiobookshelf.DevicePlace
import voice.core.audiobookshelf.PlaceSync
import voice.core.audiobookshelf.ServerPlace
import voice.core.audiobookshelf.SyncDetails
import voice.core.strings.R as StringsR
import voice.core.ui.R as UiR
import voice.core.ui.VoiceTheme
import voice.core.ui.bookText
import voice.core.ui.clockTime

@Composable
internal fun PlaceSyncDetails(
  title: String,
  placeSync: PlaceSync,
  positionMs: Long,
  durationMs: Long,
  chapter: Int?,
  checked: CheckedDetails?,
  syncing: Boolean,
  onSyncNow: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val state = detailsState(placeSync, checked)
  Column(modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 16.dp)) {
    Column(
      modifier = Modifier.weight(1F, fill = false).verticalScroll(rememberScrollState()),
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      PlaceHero(
        title = title,
        time = placeTime(positionMs, durationMs),
        share = placeShare(positionMs, durationMs, chapter),
        warning = state.isWarning,
        status = statusText(state, durationMs),
        icon = state.icon,
      )
      when (state) {
        DetailsState.Offline,
        DetailsState.Unreachable -> Note(stringResource(StringsR.string.sync_details_later))
        DetailsState.SignedOut -> Note(stringResource(StringsR.string.sync_details_sign_in))
        DetailsState.Checking -> {
          DevicesHeading(StringsR.string.sync_details_came_from)
          LoadingIndicator(Modifier.size(48.dp).align(Alignment.CenterHorizontally))
        }
        is DetailsState.Compared ->
          Devices(details = state.details, agrees = state.agrees, durationMs = durationMs)
      }
    }
    if (state != DetailsState.SignedOut) {
      val differs = state is DetailsState.Compared && !state.agrees
      val failed =
        state == DetailsState.Offline ||
          state == DetailsState.Unreachable ||
          (state is DetailsState.Compared && !state.details.allDevices)
      SyncButton(
        text =
          if (failed) StringsR.string.sync_details_try_again
          else StringsR.string.sync_details_sync_now,
        colors =
          if (differs) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors(),
        enabled = !syncing && state != DetailsState.Checking,
        onClick = onSyncNow,
      )
    }
  }
}

/** guard: Without a [playbackSpeed], the book is paused. */
internal data class CheckedDetails(
  val details: SyncDetails,
  val positionMs: Long,
  val playbackSpeed: Float?,
)

internal sealed interface DetailsState {
  data object Checking : DetailsState

  data object Offline : DetailsState

  data object Unreachable : DetailsState

  data object SignedOut : DetailsState

  data class Compared(
    val details: SyncDetails.Loaded,
    val positionMs: Long,
    val agrees: Boolean,
  ) : DetailsState
}

internal fun detailsState(
  placeSync: PlaceSync,
  checked: CheckedDetails?,
): DetailsState =
  when (val details = checked?.details) {
    null -> DetailsState.Checking
    SyncDetails.SignedOut -> DetailsState.SignedOut
    SyncDetails.Unreachable ->
      if (placeSync == PlaceSync.NotSynced(PlaceSync.Reason.Offline)) DetailsState.Offline
      else DetailsState.Unreachable
    is SyncDetails.Loaded -> {
      // guard: while a book plays, the server is up to one report behind
      val toleranceMs =
        checked.playbackSpeed?.let { (REPORT_LAG_MS * it).toLong() } ?: SAME_PLACE_MS
      val server = details.server
      DetailsState.Compared(
        details = details,
        positionMs = checked.positionMs,
        agrees = server != null && abs(server.positionMs - checked.positionMs) <= toleranceMs,
      )
    }
  }

private const val REPORT_LAG_MS = 45_000L
internal const val SAME_PLACE_MS = 5_000L

private val DetailsState.isWarning: Boolean
  get() =
    when (this) {
      DetailsState.Checking -> false
      is DetailsState.Compared -> !agrees
      else -> true
    }

private val DetailsState.icon: Int
  get() =
    when (this) {
      DetailsState.Checking -> UiR.drawable.ic_sync
      DetailsState.Offline,
      DetailsState.Unreachable -> UiR.drawable.ic_cloud_off
      DetailsState.SignedOut -> UiR.drawable.ic_person
      is DetailsState.Compared ->
        if (agrees) UiR.drawable.ic_cloud_done else UiR.drawable.ic_sync_problem
    }

@Composable
private fun statusText(
  state: DetailsState,
  durationMs: Long,
): String =
  when (state) {
    DetailsState.Checking -> stringResource(StringsR.string.sync_details_checking)
    DetailsState.Offline -> stringResource(StringsR.string.sync_status_offline)
    DetailsState.Unreachable -> stringResource(StringsR.string.sync_details_unreachable)
    DetailsState.SignedOut -> stringResource(StringsR.string.sync_status_signed_out)
    is DetailsState.Compared -> {
      val server = state.details.server
      when {
        server == null -> stringResource(StringsR.string.sync_details_no_server_place)
        state.agrees -> stringResource(StringsR.string.sync_details_agrees)
        else ->
          stringResource(
            StringsR.string.sync_details_differs,
            placeTime(server.positionMs, durationMs),
            movedBy(fromMs = state.positionMs, toMs = server.positionMs),
          )
      }
    }
  }

@Composable
private fun PlaceHero(
  title: String,
  time: String,
  share: String,
  warning: Boolean,
  status: String,
  icon: Int,
) {
  val colors = MaterialTheme.colorScheme
  val typography = MaterialTheme.typography
  val content = if (warning) colors.onSurface else colors.onPrimaryContainer
  val statusColor = if (warning) colors.error else content
  Column(
    Modifier.fillMaxWidth()
      .background(
        if (warning) colors.surfaceContainerHighest else colors.primaryContainer,
        MaterialTheme.shapes.extraLarge,
      )
      .padding(20.dp),
  ) {
    Text(
      text = title,
      style = typography.titleSmall.bookText(),
      color = content,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
    Text(
      text = time,
      style = typography.displayMedium.copy(fontFamily = typography.bodyLarge.fontFamily),
      color = content,
    )
    Text(text = share, style = typography.bodyLarge, color = content)
    Row(
      modifier = Modifier.padding(top = 14.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
        painterResource(icon),
        contentDescription = null,
        tint = statusColor,
        modifier = Modifier.size(20.dp),
      )
      Text(text = status, style = typography.labelLarge, color = statusColor)
    }
  }
}

@Composable
private fun DevicesHeading(text: Int) {
  Text(
    text = stringResource(text),
    style = MaterialTheme.typography.titleLarge,
    modifier = Modifier.semantics { heading() },
  )
}

@Composable
private fun Note(text: String) {
  Text(
    text = text,
    style = MaterialTheme.typography.bodyLarge,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
  )
}

@Composable
private fun Devices(
  details: SyncDetails.Loaded,
  agrees: Boolean,
  durationMs: Long,
) {
  val devices = details.devices
  val source = details.source
  Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
    DevicesHeading(
      if (agrees) StringsR.string.sync_details_came_from
      else StringsR.string.sync_details_other_devices,
    )
    when {
      !details.allDevices && devices.isNotEmpty() ->
        Note(stringResource(StringsR.string.sync_details_devices_failed_last))
      !details.allDevices -> Note(stringResource(StringsR.string.sync_details_devices_failed))
      source == null && details.server != null ->
        Note(stringResource(StringsR.string.sync_details_source_unknown))
    }
    val phone = devices.find { it.thisPhone && !it.isSource }
    Column {
      devices.forEachIndexed { index, device ->
        val time =
          device.at?.let { clockTime(it) }
            ?: stringResource(StringsR.string.sync_details_time_unknown)
        DeviceRow(
          name = deviceName(device),
          place = placeTime(device.positionMs, durationMs),
          detail =
            when {
              !device.isSource -> time
              !agrees -> joined(time, stringResource(StringsR.string.sync_details_on_server))
              phone != null ->
                joined(time, movedBy(fromMs = phone.positionMs, toMs = device.positionMs))
              else -> time
            },
          isSource = device.isSource,
          isLast = index == devices.lastIndex,
        )
      }
    }
  }
}

@Composable
private fun DeviceRow(
  name: String,
  place: String,
  detail: String,
  isSource: Boolean,
  isLast: Boolean,
) {
  val colors = MaterialTheme.colorScheme
  val typography = MaterialTheme.typography
  val weight = if (isSource) FontWeight.Medium else null
  Row(
    modifier =
      Modifier.fillMaxWidth().height(IntrinsicSize.Min).semantics(mergeDescendants = true) {},
    horizontalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    Box(Modifier.width(20.dp).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
      if (!isLast) {
        Box(
          Modifier.padding(top = 24.dp)
            .width(2.dp)
            .fillMaxHeight()
            .background(colors.outlineVariant),
        )
      }
      if (isSource) {
        Box(
          Modifier.padding(top = 2.dp)
            .size(20.dp)
            .background(colors.primary, MaterialTheme.shapes.small),
        )
      } else {
        Box(
          Modifier.padding(top = 5.dp).size(14.dp).background(colors.outlineVariant, CircleShape),
        )
      }
    }
    Column(Modifier.weight(1F).padding(bottom = if (isLast) 0.dp else 18.dp)) {
      Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
          text = name,
          style = typography.bodyLarge,
          fontWeight = weight,
          modifier = Modifier.weight(1F),
        )
        Text(text = place, style = typography.bodyLarge, fontWeight = weight)
      }
      Text(text = detail, style = typography.bodyMedium, color = colors.onSurfaceVariant)
    }
  }
}

@Composable
private fun SyncButton(
  text: Int,
  colors: ButtonColors,
  enabled: Boolean,
  onClick: () -> Unit,
) {
  Button(
    onClick = onClick,
    enabled = enabled,
    shapes = ButtonDefaults.shapes(),
    colors = colors,
    modifier =
      Modifier.fillMaxWidth()
        .padding(top = 20.dp)
        .heightIn(min = ButtonDefaults.MediumContainerHeight),
  ) {
    Text(stringResource(text))
  }
}

@Preview
@Composable
private fun PlaceSyncDetailsPreview() {
  val now = Clock.System.now()
  VoiceTheme {
    PlaceSyncDetails(
      title = "The Lantern Keeper's Atlas",
      placeSync = PlaceSync.Synced(now - 1.hours, fromOtherDevice = true),
      positionMs = 471.minutes.inWholeMilliseconds,
      durationMs = 24.hours.inWholeMilliseconds,
      chapter = 7,
      checked =
        CheckedDetails(
          positionMs = 471.minutes.inWholeMilliseconds,
          playbackSpeed = null,
          details =
            SyncDetails.Loaded(
              server = ServerPlace(471.minutes.inWholeMilliseconds, now - 1.hours),
              devices =
                listOf(
                  DevicePlace(
                    app = "KOReader",
                    device = "Kindle",
                    positionMs = 471.minutes.inWholeMilliseconds,
                    at = now - 1.hours,
                    isSource = true,
                  ),
                  DevicePlace(
                    app = "Voice",
                    device = "Phone",
                    positionMs = 134.minutes.inWholeMilliseconds,
                    at = now - 14.hours,
                    thisPhone = true,
                  ),
                  DevicePlace(
                    app = "Abs Web",
                    device = "Firefox",
                    positionMs = 32.minutes.inWholeMilliseconds,
                    at = null,
                  ),
                ),
              allDevices = true,
            ),
        ),
      syncing = false,
      onSyncNow = {},
    )
  }
}
