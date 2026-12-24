package voice.features.playbackScreen.view

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import java.text.NumberFormat
import kotlin.math.abs
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import voice.core.audiobookshelf.DevicePlace
import voice.core.strings.R as StringsR
import voice.core.ui.formatTime

/** ux: Without the leading zero that long books have elsewhere, as these times stand alone. */
internal fun placeTime(
  positionMs: Long,
  durationMs: Long,
): String = formatTime(positionMs, minOf(durationMs, 1.hours.inWholeMilliseconds))

@Composable
internal fun placeShare(
  positionMs: Long,
  durationMs: Long,
  chapter: Int?,
): String {
  val format = remember { NumberFormat.getPercentInstance() }
  val percent = format.format(bookFraction(positionMs, durationMs).toDouble())
  if (chapter == null) return percent
  return joined(percent, stringResource(StringsR.string.bookmark_chapter, chapter))
}

internal fun bookFraction(
  positionMs: Long,
  durationMs: Long,
): Float = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0F, 1F) else 0F

@Composable
internal fun joined(
  first: String,
  second: String,
): String = stringResource(StringsR.string.sync_details_join, first, second)

/** ux: Like "5 h 37 min forward". */
@Composable
internal fun movedBy(
  fromMs: Long,
  toMs: Long,
): String {
  val amount = placeAmount(abs(toMs - fromMs))
  return stringResource(
    if (toMs < fromMs) StringsR.string.place_back else StringsR.string.place_forward,
    amount,
  )
}

@Composable
private fun placeAmount(amountMs: Long): String {
  val seconds = amountMs.milliseconds.inWholeSeconds
  val minutes = (seconds + 30) / 60
  val hours = (minutes / 60).toInt()
  val rest = (minutes % 60).toInt()
  return when {
    seconds < 60 -> stringResource(StringsR.string.place_amount_seconds, seconds.toInt())
    hours == 0 -> stringResource(StringsR.string.place_amount_minutes, rest)
    rest == 0 -> stringResource(StringsR.string.place_amount_hours, hours)
    else -> stringResource(StringsR.string.place_amount_hours_minutes, hours, rest)
  }
}

@Composable
internal fun deviceName(place: DevicePlace): String {
  if (place.thisPhone) return stringResource(StringsR.string.sync_details_this_device)
  val app = place.app
  val device = place.device
  return if (app != null && device != null) {
    stringResource(StringsR.string.sync_details_app_on_device, app, device)
  } else {
    app ?: device ?: stringResource(StringsR.string.sync_details_unknown_app)
  }
}
