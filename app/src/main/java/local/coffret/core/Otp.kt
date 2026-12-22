package local.coffret.core

import java.net.URLDecoder
import java.nio.ByteBuffer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** One-time codes (RFC 6238) from a stored secret, an `otpauth://` address or a `steam://` secret. */
class Otp private constructor(
    private val secret: ByteArray,
    private val digits: Int = 6,
    val period: Int = 30,
    private val algorithm: String = "SHA1",
    private val steam: Boolean = false,
) {
    fun code(unix: Long): String {
        val hash = Mac.getInstance("Hmac$algorithm").run {
            init(SecretKeySpec(secret, algorithm))
            doFinal(ByteBuffer.allocate(8).putLong(unix / period).array())
        }
        var number = ByteBuffer.wrap(hash, hash.last().toInt() and 15, 4).int and Int.MAX_VALUE
        if (steam) return buildString {
            repeat(digits) {
                append(STEAM[number % STEAM.length])
                number /= STEAM.length
            }
        }
        var modulus = 1L
        repeat(digits) { modulus *= 10 }
        return (number % modulus).toString().padStart(digits, '0')
    }

    fun secondsLeft(unix: Long) = (period - unix % period).toInt()

    companion object {
        private const val STEAM = "23456789BCDFGHJKMNPQRTVWXY"

        /** Null when [stored] is no usable secret. */
        fun of(stored: String): Otp? {
            val s = stored.trim()
            if (s.startsWith("steam://", true)) return base32(s.drop(8))?.let { Otp(it, digits = 5, steam = true) }
            if (!s.startsWith("otpauth://", true)) return base32(s)?.let { Otp(it) }
            val query = s.substringAfter('?', "").substringBefore('#').split('&').associate {
                it.substringBefore('=').lowercase() to runCatching { URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }.getOrDefault("")
            }
            val algorithm = (query["algorithm"] ?: "SHA1").trim().uppercase().replace("-", "")
            val digits = query["digits"]?.toIntOrNull() ?: 6
            val period = query["period"]?.toIntOrNull() ?: 30
            if (algorithm !in setOf("SHA1", "SHA256", "SHA512") || digits !in 1..10 || period < 1) return null
            return base32(query["secret"].orEmpty())?.let { Otp(it, digits, period, algorithm) }
        }

        /** Lenient like Bitwarden's: anything outside the alphabet is skipped. */
        private fun base32(s: String): ByteArray? {
            var bits = 0
            var count = 0
            val out = ArrayList<Byte>()
            for (c in s.uppercase()) {
                val v = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(c)
                if (v < 0) continue
                bits = (bits shl 5) or v
                count += 5
                if (count >= 8) {
                    count -= 8
                    out += (bits shr count).toByte()
                    bits = bits and ((1 shl count) - 1)
                }
            }
            return out.toByteArray().takeIf { it.isNotEmpty() }
        }
    }
}
