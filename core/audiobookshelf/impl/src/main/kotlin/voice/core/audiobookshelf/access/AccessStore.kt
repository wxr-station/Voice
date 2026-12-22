package voice.core.audiobookshelf.access

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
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
import java.security.KeyStore
import java.security.ProviderException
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
      serializer = EncryptedSerializer,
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

private object EncryptedSerializer : Serializer<AccessState> {

  override val defaultValue = AccessState()

  override suspend fun readFrom(input: InputStream): AccessState {
    val stored = input.readBytes()
    if (stored.size <= IV_BYTES) throw CorruptionException("The Access login is cut off")
    val decrypted =
      try {
        withKeystore {
          val cipher = Cipher.getInstance(CIPHER)
          cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, stored, 0, IV_BYTES))
          cipher.doFinal(stored, IV_BYTES, stored.size - IV_BYTES)
        }
      } catch (e: AEADBadTagException) {
        throw CorruptionException("The Access login has another key", e)
      } catch (e: KeyPermanentlyInvalidatedException) {
        throw CorruptionException("The key of the Access login is gone", e)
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
    val encrypted = withKeystore {
      val cipher = Cipher.getInstance(CIPHER)
      cipher.init(Cipher.ENCRYPT_MODE, key())
      cipher.iv + cipher.doFinal(json.encodeToByteArray())
    }
    output.write(encrypted)
  }

  // platform: the Keystore can fail for a moment, like right after a boot. As an IOException the
  // stored login stays for the next try.
  private inline fun <T> withKeystore(block: () -> T): T =
    try {
      block()
    } catch (e: AEADBadTagException) {
      throw e
    } catch (e: KeyPermanentlyInvalidatedException) {
      throw e
    } catch (e: GeneralSecurityException) {
      throw IOException("The Keystore failed", e)
    } catch (e: ProviderException) {
      throw IOException("The Keystore failed", e)
    }

  private fun key(): SecretKey {
    val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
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
}
