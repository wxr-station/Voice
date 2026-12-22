package voice.features.audiobookshelf.login

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.runner.RunWith
import voice.core.audiobookshelf.AccessLogin
import voice.core.audiobookshelf.AccessSignIn
import voice.core.audiobookshelf.AudiobookshelfConnection
import voice.core.audiobookshelf.AudiobookshelfServer
import voice.core.audiobookshelf.FindServerResult
import voice.core.audiobookshelf.ServerAccount
import voice.core.audiobookshelf.ServerLogin
import voice.core.common.DispatcherProvider
import voice.navigation.Destination
import voice.navigation.Navigator
import voice.navigation.Origin

@RunWith(AndroidJUnit4::class)
class AccessLoginTest {

  private val scope = TestScope(UnconfinedTestDispatcher())
  private val screen = CoroutineScope(UnconfinedTestDispatcher(scope.testScheduler))
  private val behindAccess = FindServerResult.BehindAccess("https://books.example.com/status")
  private val server =
    AudiobookshelfServer("https://books.example.com/", version = "2.37.1", passwordLogin = true)
  private val serverLogin = mockk<ServerLogin>()
  private val serverAccount =
    mockk<ServerAccount> {
      every { connection } returns
        flowOf(
          AudiobookshelfConnection(
            serverName = "books.example.com",
            username = "paul",
            libraryIds = emptyList(),
            needsLogin = true,
          ),
        )
    }
  private val signIn = MutableStateFlow<AccessSignIn?>(null)
  private val accessLogin =
    mockk<AccessLogin> {
      every { signIn } returns this@AccessLoginTest.signIn
      every { clear() } answers { this@AccessLoginTest.signIn.value = null }
      coEvery { start(any(), any()) } returns "https://team.example.com/authorize"
    }
  private val navigator = mockk<Navigator>(relaxUnitFun = true)

  @Test
  fun `the browser opens and the password step follows`() {
    coEvery { serverLogin.findServer(any()) } returnsMany
      listOf(behindAccess, FindServerResult.Found(server))
    val viewModel = viewModel(renew = false)
    viewModel.onAddressChange("books.example.com")

    viewModel.onFindServer()

    verify { navigator.goTo(match { it is Destination.Activity }) }
    assertEquals(AudiobookshelfLoginViewState.Access("books.example.com"), viewModel.state)

    signIn.value = AccessSignIn.Finishing("books.example.com")
    assertEquals(
      AudiobookshelfLoginViewState.Access("books.example.com", busy = true),
      viewModel.state,
    )
    signIn.value = AccessSignIn.Done("books.example.com")
    assertIs<AudiobookshelfLoginViewState.Credentials>(viewModel.state)
  }

  @Test
  fun `the browser doesn't open when Access can't be reached`() {
    coEvery { serverLogin.findServer(any()) } returns behindAccess
    coEvery { accessLogin.start(any(), any()) } returns null
    val viewModel = viewModel(renew = false)
    viewModel.onAddressChange("books.example.com")

    viewModel.onFindServer()

    verify(exactly = 0) { navigator.goTo(any()) }
    assertEquals(
      AudiobookshelfLoginViewState.Access("books.example.com", failed = true),
      viewModel.state,
    )
  }

  @Test
  fun `signing in to Access again needs no password`() {
    coEvery { serverLogin.findServer(any()) } returnsMany
      listOf(behindAccess, FindServerResult.Found(server))
    coEvery { accessLogin.resume(server) } returns true

    val _ = viewModel(renew = true)
    signIn.value = AccessSignIn.Done("books.example.com")

    verify(exactly = 1) { navigator.goBack() }
  }

  @Test
  fun `a login screen that closed stays out of the next sign-in`() {
    coEvery { serverLogin.findServer(any()) } returns behindAccess
    val closed = viewModel(renew = true)
    screen.cancel()

    signIn.value = AccessSignIn.Finishing("books.example.com")

    assertEquals(AudiobookshelfLoginViewState.Access("books.example.com"), closed.state)
  }

  @Test
  fun `a sign-in that finished while Voice was stopped goes on once`() {
    coEvery { serverLogin.findServer(any()) } returns FindServerResult.Found(server)
    coEvery { accessLogin.resume(server) } returns false
    signIn.value = AccessSignIn.Done("books.example.com")

    val viewModel = viewModel(renew = true)

    coVerify(exactly = 1) {
      val _ = serverLogin.findServer("books.example.com")
    }
    val state = assertIs<AudiobookshelfLoginViewState.Credentials>(viewModel.state)
    assertEquals("paul", state.username)
  }

  @Test
  fun `a declined sign-in shows and can be tried again`() {
    coEvery { serverLogin.findServer(any()) } returns behindAccess
    val viewModel = viewModel(renew = false)
    viewModel.onAddressChange("books.example.com")
    viewModel.onFindServer()

    signIn.value = AccessSignIn.Failed("books.example.com")
    assertEquals(
      AudiobookshelfLoginViewState.Access("books.example.com", failed = true),
      viewModel.state,
    )
    viewModel.onAccessSignIn()

    verify(exactly = 2) { navigator.goTo(match { it is Destination.Activity }) }
  }

  private fun viewModel(renew: Boolean): AudiobookshelfLoginViewModel {
    val viewModel = newViewModel(renew)
    screen.launch { viewModel.followAccessSignIn() }
    return viewModel
  }

  private fun newViewModel(renew: Boolean) =
    AudiobookshelfLoginViewModel(
      serverLogin = serverLogin,
      serverAccount = serverAccount,
      accessLogin = accessLogin,
      navigator = navigator,
      dispatcherProvider =
        DispatcherProvider(scope.coroutineContext, scope.coroutineContext, scope.coroutineContext),
      origin = Origin.Default,
      renew = renew,
    )
}
