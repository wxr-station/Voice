package voice.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesTo
import voice.core.audiobookshelf.AccessLogin
import voice.core.common.rootGraphAs

@ContributesTo(AppScope::class)
interface AccessRedirectGraph {
  val accessLogin: AccessLogin
}

class AccessRedirectActivity : Activity() {

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    intent.dataString?.let(rootGraphAs<AccessRedirectGraph>().accessLogin::finish)
    // platform: closes the Custom Tab, which is on top of the main activity
    startActivity(
      Intent(this, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
    )
    finish()
  }
}
