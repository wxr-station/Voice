package voice.features.playbackScreen.view

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import voice.core.audiobookshelf.PlaceMoved
import voice.core.strings.R as StringsR

/** ux: The whole book with the old and the new place. Like the player, it runs left to right. */
@Composable
internal fun PlaceMovedTrack(
  moved: PlaceMoved,
  modifier: Modifier = Modifier,
) {
  val from = bookFraction(moved.previousPositionMs, moved.durationMs)
  val to = bookFraction(moved.positionMs, moved.durationMs)
  CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    Column(modifier.fillMaxWidth()) {
      Track(from = from, to = to)
      TrackLabels(from = from, to = to, moved = moved)
    }
  }
}

@Composable
private fun Track(
  from: Float,
  to: Float,
) {
  val colors = MaterialTheme.colorScheme
  BoxWithConstraints {
    // ux: between two markers that touch, an arrow would be a blot
    val hasArrow = maxWidth * abs(to - from) >= 28.dp
    val top = if (hasArrow) 60.dp else 16.dp
    Canvas(Modifier.fillMaxWidth().height(top + 30.dp)) {
      val barTop = top.toPx()
      val barHeight = 16.dp.toPx()
      val fromX = markerX(from, size.width)
      val toX = markerX(to, size.width)
      val left = minOf(fromX, toX)
      val right = maxOf(fromX, toX)
      val bar =
        Path().apply {
          addRoundRect(
            RoundRect(
              Rect(Offset(0F, barTop), Size(size.width, barHeight)),
              CornerRadius(barHeight / 2),
            ),
          )
        }
      clipPath(bar) {
        drawRect(colors.surfaceContainerHighest)
        drawRect(colors.outlineVariant, size = Size(left, size.height))
        drawRect(
          colors.primaryContainer,
          topLeft = Offset(left, 0F),
          size = Size(right - left, size.height),
        )
      }
      val middle = barTop + barHeight / 2
      marker(fromX, middle, width = 6.dp.toPx(), height = 28.dp.toPx(), colors.onSurfaceVariant)
      marker(toX, middle, width = 10.dp.toPx(), height = 36.dp.toPx(), colors.primary)
      if (hasArrow) arrow(fromX, toX, colors.primary)
    }
  }
}

private fun DrawScope.markerX(
  fraction: Float,
  width: Float,
): Float {
  val inset = 5.dp.toPx()
  return inset + fraction * (width - 2 * inset)
}

private fun DrawScope.marker(
  x: Float,
  middle: Float,
  width: Float,
  height: Float,
  color: Color,
) {
  drawRoundRect(
    color = color,
    topLeft = Offset(x - width / 2, middle - height / 2),
    size = Size(width, height),
    cornerRadius = CornerRadius(width / 2),
  )
}

private fun DrawScope.arrow(
  fromX: Float,
  toX: Float,
  color: Color,
) {
  val direction = if (toX > fromX) 1 else -1
  val lift = (abs(toX - fromX) / 4).coerceAtMost(16.dp.toPx())
  val startY = 50.dp.toPx()
  val tipY = 44.dp.toPx()
  val topY = 8.dp.toPx()
  val path =
    Path().apply {
      moveTo(fromX, startY)
      cubicTo(fromX + direction * lift, topY, toX - direction * lift, topY, toX, tipY)
      moveTo(toX - direction * 10.dp.toPx(), tipY - 6.dp.toPx())
      lineTo(toX, tipY)
      lineTo(toX + direction * 4.dp.toPx(), tipY - 11.dp.toPx())
    }
  drawPath(
    path,
    color,
    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
  )
}

@Composable
private fun TrackLabels(
  from: Float,
  to: Float,
  moved: PlaceMoved,
) {
  val colors = MaterialTheme.colorScheme
  val typography = MaterialTheme.typography
  val before: @Composable () -> Unit = {
    TrackLabel(
      name = stringResource(StringsR.string.place_moved_this_phone),
      time = placeTime(moved.previousPositionMs, moved.durationMs),
      share = placeShare(moved.previousPositionMs, moved.durationMs, moved.previousChapter),
      timeStyle = typography.bodyLarge,
      timeColor = colors.onSurface,
      color = colors.onSurfaceVariant,
    )
  }
  val now: @Composable () -> Unit = {
    TrackLabel(
      name = stringResource(StringsR.string.place_moved_now),
      time = placeTime(moved.positionMs, moved.durationMs),
      share = placeShare(moved.positionMs, moved.durationMs, moved.chapter),
      timeStyle =
        typography.titleLarge.copy(
          fontFamily = typography.bodyLarge.fontFamily,
          fontWeight = FontWeight.Medium,
        ),
      timeColor = colors.primary,
      color = colors.primary,
    )
  }
  val back = to < from
  Layout(
    content = {
      if (back) now() else before()
      if (back) before() else now()
    },
    modifier = Modifier.fillMaxWidth(),
  ) { measurables, constraints ->
    val gap = 16.dp.roundToPx()
    val width = constraints.maxWidth
    val labels = measurables.map {
      it.measure(constraints.copy(minWidth = 0, maxWidth = (width - gap) / 2))
    }
    val (firstX, secondX) =
      labelPositions(
        first = (minOf(from, to) * width).roundToInt() - 5.dp.roundToPx(),
        second = (maxOf(from, to) * width).roundToInt() - 5.dp.roundToPx(),
        firstWidth = labels[0].width,
        secondWidth = labels[1].width,
        gap = gap,
        width = width,
      )
    layout(width, labels.maxOf { it.height }) {
      labels[0].place(firstX, 0)
      labels[1].place(secondX, 0)
    }
  }
}

/** ux: Each label starts at its marker, as far as both fit next to each other. */
internal fun labelPositions(
  first: Int,
  second: Int,
  firstWidth: Int,
  secondWidth: Int,
  gap: Int,
  width: Int,
): Pair<Int, Int> {
  val minSecond = firstWidth + gap
  val secondX =
    maxOf(second, first.coerceAtLeast(0) + minSecond)
      .coerceIn(minSecond, maxOf(minSecond, width - secondWidth))
  val firstX = first.coerceIn(0, secondX - minSecond)
  return firstX to maxOf(secondX, firstX + minSecond)
}

@Composable
private fun TrackLabel(
  name: String,
  time: String,
  share: String,
  timeStyle: TextStyle,
  timeColor: Color,
  color: Color,
) {
  Column {
    Text(name, style = MaterialTheme.typography.labelMedium, color = color)
    Text(time, style = timeStyle, color = timeColor)
    Text(share, style = MaterialTheme.typography.bodySmall, color = color)
  }
}
