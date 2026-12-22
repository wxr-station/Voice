package voice.core.audiobookshelf

import kotlinx.coroutines.flow.StateFlow

/**
 * product: Some servers are behind Cloudflare Access, which lets nothing through before the
 * listener signed in there with a browser. That login comes on top of the one of Audiobookshelf.
 */
interface AccessLogin {

  val signIn: StateFlow<AccessSignIn?>

  /** format: Returns the page to open in the browser, or null when Access can't be reached. */
  suspend fun start(
    serverUrl: String,
    address: String,
  ): String?

  fun finish(redirect: String)

  fun clear()

  /**
   * guard: Returns false when the stored Audiobookshelf login isn't enough to go on with [server].
   */
  suspend fun resume(server: AudiobookshelfServer): Boolean
}

sealed interface AccessSignIn {
  val address: String

  data class Finishing(override val address: String) : AccessSignIn

  data class Done(override val address: String) : AccessSignIn

  data class Failed(override val address: String) : AccessSignIn
}
