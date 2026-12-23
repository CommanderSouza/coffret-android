package local.coffret.core

import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.KeyParameter
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

/** A value that does not decrypt: the wrong key, a damaged value, or a format Coffret does not know. */
class CryptoException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** How the master password becomes a key. [memory] is in MiB; it and [parallelism] are for Argon2 only. */
data class Kdf(val argon2: Boolean, val iterations: Int, val memory: Int = 0, val parallelism: Int = 0) {
    fun toJson(): JSONObject = JSONObject().put("kdf", if (argon2) 1 else 0).put("kdfIterations", iterations)
        .put("kdfMemory", if (argon2) memory else JSONObject.NULL).put("kdfParallelism", if (argon2) parallelism else JSONObject.NULL)

    companion object {
        /**
         * Refuses settings weaker than Bitwarden allows, so that a false server cannot ask for a hash that is
         * quick to crack, and ones that would not fit in the phone's memory.
         */
        fun from(json: JSONObject): Kdf {
            val kdf = Kdf(json.getInt("kdf") == 1, json.getInt("kdfIterations"), json.optInt("kdfMemory"), json.optInt("kdfParallelism"))
            val sound = if (kdf.argon2) kdf.iterations in 2..10 && kdf.memory in 15..1024 && kdf.parallelism in 1..16
            else kdf.iterations in 5_000..2_000_000
            if (!sound) throw CryptoException("The server asks for unsafe key settings")
            return kdf
        }
    }
}

/** A 256-bit AES key with its 256-bit HMAC key. */
class SymKey(val enc: ByteArray, val mac: ByteArray) {
    fun bytes() = enc + mac

    fun wipe() {
        enc.fill(0); mac.fill(0)
    }

    companion object {
        fun of(bytes: ByteArray): SymKey {
            if (bytes.size != 64) throw CryptoException("A key of ${bytes.size} bytes is not supported")
            return SymKey(bytes.copyOfRange(0, 32), bytes.copyOfRange(32, 64))
        }

        fun random() = of(ByteArray(64).also(SecureRandom()::nextBytes))
    }
}

/**
 * Bitwarden's encryption, as its security whitepaper describes it. Values are "EncStrings":
 * `2.iv|data|mac` is AES-256-CBC with HMAC-SHA256, `4.data` is RSA-OAEP with SHA-1.
 */
object Crypto {
    private val b64 = Base64.getEncoder()
    private fun unb64(s: String) = try {
        Base64.getDecoder().decode(s)
    } catch (e: IllegalArgumentException) {
        throw CryptoException("A damaged value", e)
    }

    fun masterKey(password: String, email: String, kdf: Kdf): ByteArray {
        val secret = password.toByteArray()
        val salt = email.trim().lowercase().toByteArray()
        try {
            if (!kdf.argon2) return pbkdf2(secret, salt, kdf.iterations)
            val out = ByteArray(32)
            Argon2BytesGenerator().apply {
                init(
                    Argon2Parameters.Builder(Argon2Parameters.ARGON2_id).withVersion(Argon2Parameters.ARGON2_VERSION_13)
                        .withIterations(kdf.iterations).withMemoryAsKB(kdf.memory * 1024).withParallelism(kdf.parallelism)
                        .withSalt(MessageDigest.getInstance("SHA-256").digest(salt)).build(),
                )
            }.generateBytes(secret, out)
            return out
        } finally {
            secret.fill(0)
        }
    }

    /** What proves the master password to the server: it can check this, but not decrypt with it. */
    fun loginHash(masterKey: ByteArray, password: String): String = b64.encodeToString(pbkdf2(masterKey, password.toByteArray(), 1))

    /** The key that wraps the user key, stretched from the master key. */
    fun stretch(masterKey: ByteArray) = SymKey(expand(masterKey, "enc"), expand(masterKey, "mac"))

    private fun pbkdf2(secret: ByteArray, salt: ByteArray, iterations: Int): ByteArray =
        PKCS5S2ParametersGenerator(SHA256Digest()).run {
            init(secret, salt, iterations)
            (generateDerivedMacParameters(256) as KeyParameter).key
        }

    /** HKDF-Expand for one block. */
    private fun expand(key: ByteArray, info: String) = hmac(key, info.toByteArray() + 1)

    private fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        parts.forEach(::update)
        doFinal()
    }

    fun encrypt(plain: ByteArray, key: SymKey): String {
        val iv = ByteArray(16).also(SecureRandom()::nextBytes)
        val data = Cipher.getInstance("AES/CBC/PKCS5Padding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key.enc, "AES"), IvParameterSpec(iv))
            doFinal(plain)
        }
        return "2." + listOf(iv, data, hmac(key.mac, iv, data)).joinToString("|", transform = b64::encodeToString)
    }

    fun encrypt(plain: String, key: SymKey) = encrypt(plain.toByteArray(), key)

    fun decrypt(value: String, key: SymKey): ByteArray {
        // Types without a MAC (0) are not accepted: nothing would tell a changed value from a good one
        val parts = value.takeIf { it.startsWith("2.") }?.drop(2)?.split('|')
        if (parts?.size != 3) throw CryptoException("Encryption type ${value.substringBefore('.').take(2)} is not supported")
        val (iv, data, mac) = parts.map(::unb64)
        if (!MessageDigest.isEqual(mac, hmac(key.mac, iv, data))) throw CryptoException("The key does not fit")
        try {
            return Cipher.getInstance("AES/CBC/PKCS5Padding").run {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(key.enc, "AES"), IvParameterSpec(iv))
                doFinal(data)
            }
        } catch (e: GeneralSecurityException) {
            throw CryptoException("A damaged value", e)
        }
    }

    /** The size of a file of [plain] bytes once [encryptFile] is done with it. */
    fun sealedSize(plain: Long) = 1 + 16 + 32 + (plain / 16 + 1) * 16

    /** Encrypts a file as Bitwarden does: a byte for the type, then IV, MAC and data. */
    fun encryptFile(from: InputStream, to: File, key: SymKey) {
        val iv = ByteArray(16).also(SecureRandom()::nextBytes)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key.enc, "AES"), IvParameterSpec(iv)) }
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key.mac, "HmacSHA256")); update(iv) }
        RandomAccessFile(to, "rw").use { out ->
            out.setLength(0)
            out.write(byteArrayOf(2) + iv + ByteArray(32))
            fun add(data: ByteArray?) = data?.let { mac.update(it); out.write(it) }
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = from.read(buffer)
                if (n < 0) break
                add(cipher.update(buffer, 0, n))
            }
            add(cipher.doFinal())
            out.seek(17)
            out.write(mac.doFinal())
        }
    }

    /** Checks the whole file before a byte of it is written to [to]. */
    fun decryptFile(from: File, to: OutputStream, key: SymKey) {
        val head = ByteArray(49)
        fun open() = from.inputStream().buffered().also { if (it.readNBytes(head, 0, 49) != 49 || head[0] != 2.toByte()) throw CryptoException("A damaged file, or encrypted in a way that Coffret does not know") }
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key.mac, "HmacSHA256")) }
        val buffer = ByteArray(1 shl 16)
        fun each(use: (Int) -> Unit) = open().use { s ->
            while (true) {
                val n = s.read(buffer)
                if (n < 0) break
                use(n)
            }
        }
        open().close()
        mac.update(head, 1, 16)
        each { mac.update(buffer, 0, it) }
        if (!MessageDigest.isEqual(mac.doFinal(), head.copyOfRange(17, 49))) throw CryptoException("The file was changed, or its key does not fit")
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(key.enc, "AES"), IvParameterSpec(head, 1, 16)) }
        each { n -> cipher.update(buffer, 0, n)?.let(to::write) }
        to.write(cipher.doFinal())
    }

    fun decryptText(value: String, key: SymKey) = decrypt(value, key).decodeToString()

    fun privateKey(pkcs8: ByteArray): PrivateKey = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(pkcs8))

    /** An organisation's key, encrypted to the user's RSA key. */
    fun unwrap(value: String, key: PrivateKey): SymKey {
        val hash = when (value.substringBefore('.')) {
            "3", "5" -> "SHA-256"
            "4", "6" -> "SHA-1"
            else -> throw CryptoException("Encryption type ${value.take(2)} is not supported")
        }
        try {
            return SymKey.of(Cipher.getInstance("RSA/ECB/OAEPPadding").run {
                init(Cipher.DECRYPT_MODE, key, OAEPParameterSpec(hash, "MGF1", MGF1ParameterSpec(hash), PSource.PSpecified.DEFAULT))
                doFinal(unb64(value.substringAfter('.').substringBefore('|')))
            })
        } catch (e: GeneralSecurityException) {
            throw CryptoException("The organisation's key does not fit", e)
        }
    }

    /** Checked by Bitwarden's apps, which drop a URI without it from an item that has a key of its own. */
    fun uriChecksum(uri: String): String = b64.encodeToString(MessageDigest.getInstance("SHA-256").digest(uri.toByteArray()))
}
