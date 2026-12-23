package voice.features.audiobookshelf.login

import android.content.Intent
import android.os.Bundle
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import voice.core.strings.R as StringsR
import voice.core.ui.OnboardingScaffold
import voice.core.ui.OnboardingStep
import voice.core.ui.VoiceTheme
import voice.features.audiobookshelf.R
import voice.features.audiobookshelf.views.ServerHero

@Composable
internal fun AccessStep(
  state: AudiobookshelfLoginViewState.Access,
  step: OnboardingStep?,
  onBack: () -> Unit,
  onSignIn: () -> Unit,
) {
  OnboardingScaffold(
    step = step,
    onBack = onBack,
    title = stringResource(R.string.access_login_title),
    subtitle = stringResource(R.string.access_login_subtitle, state.address),
    hero = { clock -> ServerHero(clock = clock, modifier = Modifier.fillMaxSize()) },
    details = {
      if (state.failed) {
        Spacer(Modifier.height(24.dp))
        Text(
          modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
          text = stringResource(StringsR.string.audiobookshelf_login_error_failed),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.error,
          textAlign = TextAlign.Center,
        )
      }
    },
    actions = {
      BusyButton(
        text = stringResource(StringsR.string.audiobookshelf_login_credentials_action),
        busy = state.busy,
        enabled = true,
        onClick = onSignIn,
      )
    },
  )
}

// platform: this extra is all that makes a browser open the page as a Custom Tab
internal fun customTab(url: String): Intent =
  Intent(Intent.ACTION_VIEW, url.toUri())
    .putExtras(Bundle().apply { putBinder("android.support.customtabs.extra.SESSION", null) })

@Composable
@PreviewLightDark
private fun AccessStepPreview() {
  VoiceTheme {
    AccessStep(
      state = AudiobookshelfLoginViewState.Access(address = "audiobooks.example.com"),
      step = null,
      onBack = {},
      onSignIn = {},
    )
  }
}
