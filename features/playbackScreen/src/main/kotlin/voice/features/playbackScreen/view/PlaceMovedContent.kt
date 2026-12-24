@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package voice.features.playbackScreen.view

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import voice.core.audiobookshelf.DevicePlace
import voice.core.audiobookshelf.PlaceMoved
import voice.core.data.BookId
import voice.core.strings.R as StringsR
import voice.core.ui.R as UiR
import voice.core.ui.VoiceTheme
import voice.core.ui.bookText
import voice.core.ui.clockTime
import voice.core.ui.rememberCoverThumbnailRequest
import voice.core.ui.segmentedShape

@Composable
internal fun PlaceMovedContent(
  moved: PlaceMoved,
  source: MovedSource,
  onGoBack: () -> Unit,
  onKeep: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = MaterialTheme.colorScheme
  val amount = movedBy(fromMs = moved.previousPositionMs, toMs = moved.positionMs)
  Column(
    modifier
      .fillMaxWidth()
      .verticalScroll(rememberScrollState())
      .padding(start = 24.dp, end = 24.dp, bottom = 16.dp),
  ) {
    Text(
      text = moved.title,
      style = MaterialTheme.typography.bodyMedium.bookText(),
      color = colors.onSurfaceVariant,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
    Text(
      modifier = Modifier.padding(top = 4.dp),
      text =
        if (source is MovedSource.Known) {
          stringResource(StringsR.string.place_moved_by, deviceName(source.place), amount)
        } else {
          stringResource(StringsR.string.place_moved_title, amount)
        },
      style = MaterialTheme.typography.headlineSmallEmphasized,
    )
    SourceNote(source, movedAt = moved.at, modifier = Modifier.padding(top = 6.dp))
    Spacer(Modifier.height(16.dp))
    PlaceMovedTrack(moved)
    Row(
      modifier = Modifier.fillMaxWidth().padding(top = 20.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      FilledTonalButton(
        onClick = onGoBack,
        shapes = ButtonDefaults.shapes(),
        modifier = Modifier.weight(1F).heightIn(min = ButtonDefaults.MediumContainerHeight),
      ) {
        Text(stringResource(StringsR.string.place_moved_go_back))
      }
      Button(
        onClick = onKeep,
        shapes = ButtonDefaults.shapes(),
        modifier = Modifier.weight(1F).heightIn(min = ButtonDefaults.MediumContainerHeight),
      ) {
        Text(stringResource(StringsR.string.place_moved_keep))
      }
    }
  }
}

@Composable
private fun SourceNote(
  source: MovedSource,
  movedAt: Instant?,
  modifier: Modifier = Modifier,
) {
  val color = MaterialTheme.colorScheme.onSurfaceVariant
  val style = MaterialTheme.typography.bodyLarge
  if (source is MovedSource.Known) {
    val at = source.place.at
    val text = if (at != null) clockTime(at) else synced(movedAt)
    text?.let { Text(it, style = style, color = color, modifier = modifier) }
    return
  }
  Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    val iconModifier = Modifier.padding(top = 2.dp).size(20.dp)
    if (source == MovedSource.Loading) {
      LoadingIndicator(iconModifier, color = color)
    } else {
      Icon(
        painterResource(
          if (source == MovedSource.Failed) UiR.drawable.ic_cloud_off else UiR.drawable.ic_help,
        ),
        contentDescription = null,
        tint = color,
        modifier = iconModifier,
      )
    }
    val reason = sourceProblem(source)
    val text =
      if (source == MovedSource.Loading) reason
      else listOfNotNull(reason, synced(movedAt)).joinToString(" ")
    Text(text, style = style, color = color)
  }
}

@Composable
private fun synced(at: Instant?): String? = at?.let {
  stringResource(StringsR.string.place_moved_synced, clockTime(it))
}

@Composable
private fun sourceProblem(source: MovedSource): String =
  stringResource(
    when (source) {
      MovedSource.Failed -> StringsR.string.place_moved_source_failed
      MovedSource.Unknown -> StringsR.string.place_moved_source_unknown
      else -> StringsR.string.place_moved_checking
    },
  )

@Composable
internal fun PlacesMovedContent(
  moved: List<PlaceMoved>,
  source: @Composable (PlaceMoved) -> MovedSource,
  onGoBack: (PlaceMoved) -> Unit,
  onKeep: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 16.dp)) {
    Text(
      text = pluralStringResource(StringsR.plurals.place_moved_books, moved.size, moved.size),
      style = MaterialTheme.typography.headlineSmallEmphasized,
    )
    LazyColumn(
      modifier =
        Modifier.weight(1F, fill = false)
          .padding(vertical = 16.dp)
          .clip(MaterialTheme.shapes.largeIncreased),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      itemsIndexed(moved, key = { _, move -> move.bookId.value }) { index, move ->
        MovedBook(
          moved = move,
          source = source(move),
          onGoBack = { onGoBack(move) },
          modifier =
            Modifier.animateItem()
              .background(
                MaterialTheme.colorScheme.surfaceContainerHigh,
                segmentedShape(index, moved.size),
              ),
        )
      }
    }
    Button(
      onClick = onKeep,
      shapes = ButtonDefaults.shapes(),
      modifier = Modifier.fillMaxWidth().heightIn(min = ButtonDefaults.MediumContainerHeight),
    ) {
      Text(stringResource(StringsR.string.place_moved_keep_all))
    }
  }
}

@Composable
private fun MovedBook(
  moved: PlaceMoved,
  source: MovedSource,
  onGoBack: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = MaterialTheme.colorScheme
  val typography = MaterialTheme.typography
  val previous = placeTime(moved.previousPositionMs, moved.durationMs)
  val now = placeTime(moved.positionMs, moved.durationMs)
  Row(
    modifier = modifier.fillMaxWidth().padding(14.dp),
    horizontalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    AsyncImage(
      modifier = Modifier.size(64.dp).clip(MaterialTheme.shapes.medium),
      model = rememberCoverThumbnailRequest(moved.cover),
      placeholder = ColorPainter(colors.surfaceContainerHighest),
      error = painterResource(UiR.drawable.album_art),
      contentScale = ContentScale.Crop,
      contentDescription = null,
    )
    Column(Modifier.weight(1F)) {
      Text(
        text = moved.title,
        style = typography.titleMedium.bookText(),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      Text(
        text = movedBookSource(source),
        style = typography.bodyMedium,
        color = colors.onSurfaceVariant,
      )
      val fromTo = stringResource(StringsR.string.place_moved_from_to, previous, now)
      Row(
        modifier =
          Modifier.padding(top = 4.dp).clearAndSetSemantics { contentDescription = fromTo },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(previous, style = typography.bodyLarge)
        Icon(
          painterResource(UiR.drawable.ic_arrow_forward),
          contentDescription = null,
          modifier = Modifier.size(16.dp),
        )
        Text(
          now,
          style = typography.bodyLarge,
          fontWeight = FontWeight.Medium,
          color = colors.primary,
        )
      }
      // ux: a place that went back is more often wrong than one that went on
      val back = moved.positionMs < moved.previousPositionMs
      Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        if (back) {
          Icon(
            painterResource(UiR.drawable.ic_history),
            contentDescription = null,
            tint = colors.error,
            modifier = Modifier.size(18.dp),
          )
        }
        Text(
          text = movedBy(fromMs = moved.previousPositionMs, toMs = moved.positionMs),
          style = typography.bodyMedium,
          fontWeight = if (back) FontWeight.Medium else null,
          color = if (back) colors.error else colors.onSurfaceVariant,
        )
      }
      FilledTonalButton(
        onClick = onGoBack,
        shapes = ButtonDefaults.shapes(),
        modifier = Modifier.padding(top = 6.dp),
      ) {
        Text(stringResource(StringsR.string.place_moved_go_back_to, previous))
      }
    }
  }
}

@Composable
private fun movedBookSource(source: MovedSource): String {
  if (source !is MovedSource.Known) return sourceProblem(source)
  val name = deviceName(source.place)
  return source.place.at?.let { joined(name, clockTime(it)) } ?: name
}

@Preview
@Composable
private fun PlaceMovedContentPreview() {
  VoiceTheme {
    PlaceMovedContent(
      moved = previewMove("The Lantern Keeper's Atlas", from = 134.minutes, to = 471.minutes),
      source =
        MovedSource.Known(
          DevicePlace("KOReader", "Kindle", positionMs = 0, at = Clock.System.now() - 1.hours),
        ),
      onGoBack = {},
      onKeep = {},
    )
  }
}

@Preview
@Composable
private fun PlacesMovedContentPreview() {
  VoiceTheme {
    PlacesMovedContent(
      moved =
        listOf(
          previewMove("The Lantern Keeper's Atlas", from = 134.minutes, to = 471.minutes),
          previewMove("Low Tide", from = 260.minutes, to = 185.minutes),
        ),
      source = { MovedSource.Failed },
      onGoBack = {},
      onKeep = {},
    )
  }
}

private fun previewMove(
  title: String,
  from: Duration,
  to: Duration,
) =
  PlaceMoved(
    bookId = BookId(title),
    title = title,
    cover = null,
    positionMs = to.inWholeMilliseconds,
    previousPositionMs = from.inWholeMilliseconds,
    durationMs = 24.hours.inWholeMilliseconds,
    at = Clock.System.now() - 1.hours,
    chapter = 7,
    previousChapter = 3,
  )
