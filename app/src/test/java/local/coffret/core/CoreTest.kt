package local.coffret.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CoreTest {
    private val sites = Sites(File("src/main/res/raw/suffixes.txt").readLines().asSequence())

    @Test fun aChangedValueOrWrongKeyIsRefused() {
        val key = SymKey.random()
        val value = Crypto.encrypt("pässword", key)
        assertEquals("pässword", Crypto.decryptText(value, key))
        assertNotEquals(value, Crypto.encrypt("pässword", key))
        assertFailsWith<CryptoException> { Crypto.decrypt(value, SymKey.random()) }
        val at = value.indexOf('|') + 1
        assertFailsWith<CryptoException> { Crypto.decrypt(value.replaceRange(at, at + 1, if (value[at] == 'A') "B" else "A"), key) }
        // Without its MAC a value proves nothing
        assertFailsWith<CryptoException> { Crypto.decrypt("0." + value.drop(2).substringBeforeLast('|'), key) }
    }

    @Test fun weakKeySettingsAreRefused() {
        assertFailsWith<CryptoException> { Kdf.from(org.json.JSONObject("""{"kdf":0,"kdfIterations":1}""")) }
        assertFailsWith<CryptoException> { Kdf.from(org.json.JSONObject("""{"kdf":1,"kdfIterations":3,"kdfMemory":1,"kdfParallelism":4}""")) }
        assertEquals(Kdf(false, 600_000), Kdf.from(org.json.JSONObject("""{"kdf":0,"kdfIterations":600000,"kdfMemory":null,"kdfParallelism":null}""")))
    }

    // RFC 6238's secret and moments
    @Test fun oneTimeCodes() {
        val secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
        assertEquals("287082", Otp.of(secret)!!.code(59))
        assertEquals("94287082", Otp.of("otpauth://totp/x:y?secret=$secret&digits=8")!!.code(59))
        assertEquals("65353130", Otp.of("otpauth://totp/x?digits=8&secret=$secret")!!.code(20000000000))
        assertEquals("46119246", Otp.of("otpauth://totp/x?digits=8&algorithm=SHA256&secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQGEZA%3D%3D%3D%3D")!!.code(59))
        assertEquals(Otp.of(secret)!!.code(59), Otp.of("gezd gnbv-gy3t qojq gezd gnbv gy3t qojq=")!!.code(59))
        assertEquals(5, Otp.of("steam://$secret")!!.code(59).length)
        assertEquals(1, Otp.of(secret)!!.secondsLeft(59))
        for (bad in listOf("", "otpauth://totp/x", "otpauth://totp/x?secret=$secret&digits=99", "otpauth://totp/x?secret=$secret&period=0")) assertNull(Otp.of(bad), bad)
    }

    @Test fun registeredDomains() {
        assertEquals("example.com", sites.domainOf("www.example.com"))
        assertEquals("example.com.br", sites.domainOf("a.b.example.com.br"))
        assertEquals("ricardo.github.io", sites.domainOf("ricardo.github.io"))
        assertNull(sites.domainOf("github.io"))
        assertNull(sites.domainOf("com.br"))
        assertEquals("www.ck", sites.domainOf("www.ck"))         // an exception to *.ck
        assertEquals("a.b.ck", sites.domainOf("x.a.b.ck"))
        assertEquals("nas", sites.domainOf("nas"))
        assertEquals("192.168.1.10", sites.domainOf("192.168.1.10"))
    }

    @Test fun loginsAreOfferedOnlyWhereTheyBelong() {
        fun ok(saved: String, target: String, match: Int? = null) = assertTrue(sites.matches(saved, match, target), "$saved at $target")
        fun no(saved: String, target: String, match: Int? = null) = assertFalse(sites.matches(saved, match, target), "$saved at $target")
        ok("https://example.com/login", "https://accounts.example.com")
        ok("example.com", "https://example.com")
        no("https://example.com", "https://example.com.evil.net")
        no("https://example.com", "https://notexample.com")
        no("https://evil.net\\@example.com", "https://example.com")
        no("https://example.com@evil.net", "https://example.com")
        no("https://me.github.io", "https://you.github.io")
        no("https://192.168.1.10", "https://192.168.1.11")
        ok("https://bücher.example", "https://xn--bcher-kva.example")
        ok("https://example.com:8443/x", "https://example.com:8443", Sites.HOST)
        no("https://example.com:8443", "https://example.com", Sites.HOST)
        no("https://www.example.com", "https://example.com", Sites.HOST)
        ok("https://example.com/app", "https://example.com/app/login", Sites.STARTS_WITH)
        no("https://example.com", "https://example.com/", Sites.EXACT)
        ok("^https://[a-z]+\\.example\\.com", "https://shop.example.com", Sites.REGEX)
        no("[", "https://example.com", Sites.REGEX)
        no("https://example.com", "https://example.com", Sites.NEVER)
        ok("androidapp://com.example.app", "androidapp://com.example.app")
        no("androidapp://com.example.app", "androidapp://com.example.app2")
        no("https://example.com", "androidapp://example.com")
        no("", "https://example.com")
    }

    @Test fun generatedPasswords() {
        val generator = Generator { File("src/main/res/raw/words.txt").readLines() }
        repeat(200) {
            val p = generator.make(Recipe(length = 8))
            assertEquals(8, p.length)
            assertTrue(p.any { it.isUpperCase() } && p.any { it.isLowerCase() } && p.any { it.isDigit() } && p.any { !it.isLetterOrDigit() }, p)
        }
        assertTrue(generator.make(Recipe(upper = false, lower = false, symbols = false, length = 12)).all { it.isDigit() })
        assertTrue(Regex("([A-Z][a-z]+[0-9]?_){3}[A-Z][a-z]+[0-9]?").matches(generator.make(Recipe(words = true, wordCount = 4, separator = "_", capitals = true, number = true)).replace("-", "")))
    }
}
