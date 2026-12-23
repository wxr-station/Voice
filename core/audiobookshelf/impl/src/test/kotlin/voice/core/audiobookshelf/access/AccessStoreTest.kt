package voice.core.audiobookshelf.access

import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.io.IOException
import java.security.KeyStoreException
import java.security.UnrecoverableKeyException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AccessStoreTest {

  @get:Rule val folder = TemporaryFolder()

  private val key = FakeKey()
  private val state = AccessState(needsSignIn = setOf("https://books.example.com"))

  @Test
  fun `the login is stored encrypted`() = runTest {
    val file = stored()

    assertFalse("example" in file.readBytes().decodeToString())
    assertEquals(state, store(file).data.first())
  }

  @Test
  fun `a broken key is replaced, so a new sign-in works`() = runTest {
    val file = stored()
    key.failure = UnrecoverableKeyException()
    val store = store(file)

    assertFailsWith<IOException> { store.data.first() }

    assertEquals(AccessState(), store.data.first())
    assertEquals(state, store.updateData { state })
  }

  @Test
  fun `a Keystore that fails for a moment keeps the login`() = runTest {
    val file = stored()
    key.failure = KeyStoreException()
    val store = store(file)

    assertFailsWith<IOException> { store.data.first() }
    key.failure = null

    assertEquals(state, store.data.first())
  }

  private fun stored(): File {
    val file = File(folder.root, "access")
    runTest {
      val _ = store(file).updateData { state }
    }
    return file
  }

  private fun TestScope.store(file: File): DataStore<AccessState> =
    DataStoreFactory.create(
      serializer = EncryptedSerializer(key),
      corruptionHandler = ReplaceFileCorruptionHandler { AccessState() },
      scope = backgroundScope,
    ) {
      file
    }

  private class FakeKey : AccessKey {
    private var key = newKey()
    var failure: Exception? = null

    override fun get(): SecretKey {
      failure?.let { throw it }
      return key
    }

    override fun delete() {
      failure = null
      key = newKey()
    }

    private fun newKey(): SecretKey = KeyGenerator.getInstance("AES").generateKey()
  }
}
