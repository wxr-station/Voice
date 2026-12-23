package voice.core.ui

import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.delay
import voice.core.strings.R as StringsR

/** ux: "just now" or "2 min. ago", kept fresh while it shows. */
@Composable
fun syncedAgo(at: Instant): String {
  var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
  LaunchedEffect(Unit) {
    while (true) {
      delay(15.seconds)
      now = System.currentTimeMillis()
    }
  }
  val atMs = at.toEpochMilliseconds()
  if (now - atMs < DateUtils.MINUTE_IN_MILLIS) {
    return stringResource(StringsR.string.sync_status_just_now)
  }
  return DateUtils.getRelativeTimeSpanString(
      atMs,
      now,
      DateUtils.MINUTE_IN_MILLIS,
      DateUtils.FORMAT_ABBREV_RELATIVE,
    )
    .toString()
}

/** ux: "yesterday at 10:32 PM", so a listener can match it with what they did. */
@Composable
fun clockTime(at: Instant): String {
  val context = LocalContext.current
  val atMs = at.toEpochMilliseconds()
  val time = DateUtils.formatDateTime(context, atMs, DateUtils.FORMAT_SHOW_TIME)
  return when {
    DateUtils.isToday(atMs) -> stringResource(StringsR.string.sync_details_today, time)
    DateUtils.isToday(atMs + DateUtils.DAY_IN_MILLIS) ->
      stringResource(StringsR.string.sync_details_yesterday, time)
    else ->
      DateUtils.formatDateTime(
        context,
        atMs,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
      )
  }
}
