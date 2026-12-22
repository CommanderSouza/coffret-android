package local.coffret.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Coffret's private files. What the server encrypted stays so, and the whole file is sealed once more with a
 * key that this phone's hardware guards, so that not even addresses, dates or the login token lie open.
 */
class Store(context: Context) {
    private val dir = context.noBackupFilesDir
    private val key by lazy { fileKey() }

    fun read(name: String): JSONObject? = try {
        val sealed = AtomicFile(File(dir, name)).readFully()
        JSONObject(gcm(Cipher.DECRYPT_MODE, key, sealed.copyOf(IV)).doFinal(sealed, IV, sealed.size - IV).decodeToString())
    } catch (_: java.io.FileNotFoundException) {
        null
    }

    fun write(name: String, value: JSONObject) {
        val iv = ByteArray(IV).also(SecureRandom()::nextBytes)
        val file = AtomicFile(File(dir, name))
        val sealed = iv + gcm(Cipher.ENCRYPT_MODE, key, iv).doFinal(value.toString().toByteArray())
        val stream = file.startWrite()
        try {
            stream.write(sealed)
            file.finishWrite(stream)
        } catch (e: java.io.IOException) {
            file.failWrite(stream)
            throw e
        }
    }

    fun delete(name: String) = AtomicFile(File(dir, name)).delete()

    /** The hardware's key is slow, so it only wraps the one that seals the files. */
    private fun fileKey(): SecretKey {
        val file = AtomicFile(File(dir, "key"))
        val guard = keys.getKey(GUARD, null) as SecretKey?
        if (guard != null && file.baseFile.exists()) {
            val wrapped = file.readFully()
            return SecretKeySpec(gcm(Cipher.DECRYPT_MODE, guard, wrapped.copyOf(IV)).doFinal(wrapped, IV, wrapped.size - IV), "AES")
        }
        val new = ByteArray(32).also(SecureRandom()::nextBytes)
        val cipher = Cipher.getInstance(GCM).apply { init(Cipher.ENCRYPT_MODE, guard ?: generate(GUARD) {}) }
        val stream = file.startWrite()
        stream.write(cipher.iv + cipher.doFinal(new))
        file.finishWrite(stream)
        return SecretKeySpec(new, "AES")
    }

    /** The user key kept behind the fingerprint. */
    object Fingerprint {
        /** To keep the user key: its [Cipher.getIV] is needed to open it again. */
        fun closing(): Cipher = Cipher.getInstance(GCM).apply {
            init(Cipher.ENCRYPT_MODE, generate(FINGER) {
                setUserAuthenticationRequired(true).setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG).setInvalidatedByBiometricEnrollment(true)
            })
        }

        /** Null once the phone's fingerprints have changed. */
        fun opening(iv: ByteArray): Cipher? = try {
            (keys.getKey(FINGER, null) as SecretKey?)?.let { gcm(Cipher.DECRYPT_MODE, it, iv) }
        } catch (_: KeyPermanentlyInvalidatedException) {
            null
        } catch (_: GeneralSecurityException) {
            null
        }

        fun forget() = keys.deleteEntry(FINGER)
    }

    private companion object {
        const val IV = 12
        const val GCM = "AES/GCM/NoPadding"
        const val GUARD = "files"
        const val FINGER = "fingerprint"
        val keys: KeyStore by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

        fun gcm(mode: Int, key: SecretKey, iv: ByteArray): Cipher = Cipher.getInstance(GCM).apply { init(mode, key, GCMParameterSpec(128, iv)) }

        fun generate(name: String, more: KeyGenParameterSpec.Builder.() -> Unit): SecretKey =
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(
                    KeyGenParameterSpec.Builder(name, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setKeySize(256)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).apply(more).build(),
                )
                generateKey()
            }
    }
}
