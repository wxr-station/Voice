package voice.core.audiobookshelf.access

import android.content.Context
import androidx.core.net.toUri
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import voice.core.audiobookshelf.AccessLogin
import voice.core.audiobookshelf.AccessSignIn
import voice.core.audiobookshelf.AudiobookshelfServer
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.sync.AudiobookshelfSync
import voice.core.logging.api.Logger

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@Inject
class CloudflareAccessLogin
internal constructor(
  private val context: Context,
  private val store: AccessStore,
  private val oauth: AccessOAuth,
  private val accountStore: AccountStore,
  private val sync: AudiobookshelfSync,
) : AccessLogin {

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  // mirror: app/src/foss/AndroidManifest.xml takes the redirect
  private val redirectUri = "${context.packageName}:/oauth/callback"

  override val signIn: StateFlow<AccessSignIn?>
    field = MutableStateFlow<AccessSignIn?>(null)

  override suspend fun start(
    serverUrl: String,
    address: String,
  ): String? =
    withContext(Dispatchers.IO) {
      try {
        val origin = serverUrl.toHttpUrl().origin
        val pending =
          PendingSignIn(
            origin = origin,
            address = address,
            clientId =
              oauth.register(
                origin = origin,
                clientName = context.applicationInfo.loadLabel(context.packageManager).toString(),
                redirectUri = redirectUri,
              ),
            verifier = newCodeVerifier(),
            state = randomToken(16),
          )
        store.updateData { it.copy(pending = pending) }
        oauth.authorizationUrl(pending, redirectUri)
      } catch (e: IOException) {
        Logger.d("Could not start the Access sign-in: ${e::class.simpleName}")
        null
      }
    }

  override fun finish(redirect: String) {
    val uri = redirect.toUri()
    // guard: any app or website can open an address without parameters, and reading them would
    // crash
    if (!uri.isHierarchical) return
    val pending =
      try {
        runBlocking { store.data.first().pending }
      } catch (_: IOException) {
        null
      }
    // guard: any app or website can open the redirect, only the page Voice opened knows the state
    if (pending == null || uri.getQueryParameter("state") != pending.state) return
    val finishing = AccessSignIn.Finishing(pending.address)
    signIn.value = finishing
    scope.launch {
      val done = finish(pending, uri.getQueryParameter("code"))
      // guard: the listener may have gone back, and then the answer must not take over another step
      signIn.compareAndSet(
        finishing,
        if (done) AccessSignIn.Done(pending.address) else AccessSignIn.Failed(pending.address),
      )
    }
  }

  private suspend fun finish(
    pending: PendingSignIn,
    code: String?,
  ): Boolean =
    try {
      val grant = code?.let { oauth.exchange(pending, it, redirectUri) }
      store.updateData {
        // guard: the listener may have started another sign-in in the meantime
        val next = it.copy(pending = it.pending.takeIf { current -> current != pending })
        if (grant == null) {
          next
        } else {
          next.copy(
            grants = it.grants + (pending.origin to grant),
            needsSignIn = it.needsSignIn - pending.origin,
          )
        }
      }
      grant != null
    } catch (e: IOException) {
      Logger.d("Could not finish the Access sign-in: ${e::class.simpleName}")
      false
    }

  override fun clear() {
    signIn.value = null
  }

  override suspend fun resume(server: AudiobookshelfServer): Boolean {
    val account = accountStore.data.first() ?: return false
    if (account.needsLogin || account.serverUrl != server.url) return false
    sync.sync(force = true)
    return true
  }
}
