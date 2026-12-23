package voice.features.playbackScreen.view

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import voice.core.audiobookshelf.PlaceSync
import voice.core.strings.R as StringsR
import voice.core.ui.R as UiR
import voice.core.ui.VoiceTheme
import voice.core.ui.syncedAgo

@Composable
internal fun PlaceSyncLine(
  placeSync: PlaceSync,
  modifier: Modifier = Modifier,
  onClick: (() -> Unit)? = null,
) {
  val colors = MaterialTheme.colorScheme
  val (icon, text) =
    when (placeSync) {
      is PlaceSync.Synced ->
        UiR.drawable.ic_cloud_done to
          stringResource(
            if (placeSync.fromOtherDevice) StringsR.string.sync_status_from_other_device
            else StringsR.string.sync_status_synced,
            syncedAgo(placeSync.at),
          )
      is PlaceSync.NotSynced ->
        when (placeSync.reason) {
          PlaceSync.Reason.Pending -> UiR.drawable.ic_sync to StringsR.string.sync_status_pending
          PlaceSync.Reason.Offline ->
            UiR.drawable.ic_cloud_off to StringsR.string.sync_status_offline
          PlaceSync.Reason.ServerUnreachable ->
            UiR.drawable.ic_cloud_off to StringsR.string.sync_status_unreachable
          PlaceSync.Reason.SignedOut ->
            UiR.drawable.ic_person to StringsR.string.sync_status_signed_out
        }.let { (icon, text) -> icon to stringResource(text) }
    }
  // ux: only a place that didn't go up asks for attention
  val failed = placeSync is PlaceSync.NotSynced && placeSync.reason != PlaceSync.Reason.Pending
  val color = if (failed) colors.error else colors.onSurfaceVariant
  val openLabel = stringResource(StringsR.string.sync_details_open)
  Row(
    modifier =
      modifier
        .padding(top = 4.dp)
        .clip(MaterialTheme.shapes.small)
        .then(
          if (onClick != null) {
            Modifier.clickable(role = Role.Button, onClickLabel = openLabel, onClick = onClick)
          } else {
            Modifier
          },
        )
        .padding(vertical = 2.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(
      painterResource(icon),
      contentDescription = null,
      tint = color,
      modifier = Modifier.size(16.dp),
    )
    Spacer(Modifier.width(6.dp))
    Text(
      text = text,
      style = MaterialTheme.typography.labelMedium,
      color = color,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
    if (onClick != null) {
      Icon(
        painterResource(UiR.drawable.ic_chevron_right),
        contentDescription = null,
        tint = color,
        modifier = Modifier.size(16.dp),
      )
    }
  }
}

@Preview
@Composable
private fun PlaceSyncLinePreview() {
  VoiceTheme {
    androidx.compose.foundation.layout.Column {
      PlaceSyncLine(PlaceSync.Synced(Clock.System.now() - 2.minutes, fromOtherDevice = false))
      PlaceSyncLine(PlaceSync.Synced(Clock.System.now() - 5.minutes, fromOtherDevice = true))
      PlaceSync.Reason.entries.forEach { PlaceSyncLine(PlaceSync.NotSynced(it)) }
    }
  }
}
