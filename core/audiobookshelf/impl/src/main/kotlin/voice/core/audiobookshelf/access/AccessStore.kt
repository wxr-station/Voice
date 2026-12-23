package voice.core.audiobookshelf.access

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import voice.core.audiobookshelf.audiobookshelfJson

/** format: The keys are origins, like `https://audiobooks.example.com`. */
@Serializable
internal data class AccessState(
  val grants: Map<String, AccessGrant> = emptyMap(),
  val needsSignIn: Set<String> = emptySet(),
  val pending: PendingSignIn? = null,
)

@Serializable
internal data class AccessGrant(
  val clientId: String,
  val accessToken: String,
  val refreshToken: String?,
  val expiresAt: Long,
)

/** platform: Stored, as Android may stop Voice while the browser is open. */
@Serializable
internal data class PendingSignIn(
  val origin: String,
  val address: String,
  val clientId: String,
  val verifier: String,
  val state: String,
)

@SingleIn(AppScope::class)
internal class AccessStore(store: DataStore<AccessState>) : DataStore<AccessState> by store {

  @Inject
  constructor(
    context: Context,
  ) : this(
    DataStoreFactory.create(
      serializer = EncryptedSerializer(KeystoreKey),
      corruptionHandler = ReplaceFileCorruptionHandler { AccessState() },
    ) {
      // platform: the key never leaves this device, so a backup of the file would be of no use
      File(context.noBackupFilesDir, "audiobookshelf/access")
    },
  )
}

private const val KEY_ALIAS = "cloudflare_access"
private const val CIPHER = "AES/GCM/NoPadding"
private const val IV_BYTES = 12
private const val TAG_BITS = 128

internal interface AccessKey {
  fun get(): SecretKey

  fun delete()
}

internal class EncryptedSerializer(private val key: AccessKey) : Serializer<AccessState> {

  override val defaultValue = AccessState()

  override suspend fun readFrom(input: InputStream): AccessState {
    val stored = input.readBytes()
    if (stored.size <= IV_BYTES) throw CorruptionException("The Access login is cut off")
    val decrypted =
      try {
        withKey {
          val cipher = Cipher.getInstance(CIPHER)
          cipher.init(Cipher.DECRYPT_MODE, it, GCMParameterSpec(TAG_BITS, stored, 0, IV_BYTES))
          cipher.doFinal(stored, IV_BYTES, stored.size - IV_BYTES)
        }
      } catch (e: AEADBadTagException) {
        throw CorruptionException("The Access login has another key", e)
      }
    return try {
      audiobookshelfJson.decodeFromString(AccessState.serializer(), decrypted.decodeToString())
    } catch (e: SerializationException) {
      throw CorruptionException("Could not read the Access login", e)
    }
  }

  override suspend fun writeTo(
    t: AccessState,
    output: OutputStream,
  ) {
    val json = audiobookshelfJson.encodeToString(AccessState.serializer(), t)
    val encrypted = withKey {
      val cipher = Cipher.getInstance(CIPHER)
      cipher.init(Cipher.ENCRYPT_MODE, it)
      cipher.iv + cipher.doFinal(json.encodeToByteArray())
    }
    output.write(encrypted)
  }

  // platform: the Keystore can fail for a moment, like right after a boot. As an IOException the
  // stored login stays for the next try.
  private inline fun <T> withKey(block: (SecretKey) -> T): T =
    try {
      block(key.get())
    } catch (e: AEADBadTagException) {
      throw e
    } catch (e: GeneralSecurityException) {
      // platform: a broken key never works again. The next try gets a new one, which can't decrypt
      // the stored login, so the listener signs in to Access again.
      if (e.isBrokenKey()) key.delete()
      throw IOException("The Keystore failed", e)
    } catch (e: ProviderException) {
      throw IOException("The Keystore failed", e)
    }
}

private fun GeneralSecurityException.isBrokenKey(): Boolean {
  if (this !is UnrecoverableKeyException && this !is InvalidKeyException) return false
  if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
  return generateSequence<Throwable>(this) { it.cause }
    .none { it is android.security.KeyStoreException && it.isTransientFailure }
}

private object KeystoreKey : AccessKey {

  private val keyStore: KeyStore
    get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

  override fun get(): SecretKey {
    (keyStore.getKey(KEY_ALIAS, null) as SecretKey?)?.let {
      return it
    }
    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
    generator.init(
      KeyGenParameterSpec.Builder(
          KEY_ALIAS,
          KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .build(),
    )
    return generator.generateKey()
  }

  override fun delete() {
    try {
      keyStore.deleteEntry(KEY_ALIAS)
    } catch (_: GeneralSecurityException) {}
  }
}
