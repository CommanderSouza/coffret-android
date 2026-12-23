package local.coffret.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PasskeysTest {
    private val sync = JSONObject(File("../testdata/demo-vault.json").readText())
    private val key = SymKey.of(Base64.getDecoder().decode(File("../testdata/demo-key.txt").readText().trim()))
    private val sites = Sites(sequenceOf("com", "org", "co.uk"))
    private val create = WebAuthn.Create(
        """{"rp":{"id":"example.com","name":"Example"},"user":{"id":"AQID_w","name":"ada","displayName":"Ada"},"challenge":"Y2hhbA","pubKeyCredParams":[{"type":"public-key","alg":-7}],
        "authenticatorSelection":{"userVerification":"required"},"extensions":{"credProps":true}}""",
    )

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)
    private fun JSONObject.bytes(name: String) = Passkey.unb64(getString(name))

    @Test fun madeKeptAndUsed() {
        val made = create.passkey()
        val answer = JSONObject(WebAuthn.answer(create, made, "https://example.com", null, true))
        val response = answer.getJSONObject("response")
        val data = response.bytes("authenticatorData")
        assertContentEquals(sha("example.com".toByteArray()), data.copyOf(32))
        assertEquals(0x5d, data[32].toInt())
        assertContentEquals(made.id, data.copyOfRange(55, 71))
        assertTrue(answer.getJSONObject("clientExtensionResults").getJSONObject("credProps").getBoolean("rk"))
        // The attestation ends with the same data, after a head for its length
        assertContentEquals(data, response.bytes("attestationObject").let { it.copyOfRange(it.size - data.size, it.size) })
        val public = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(response.bytes("publicKey")))

        // Through the vault, in a login that was there before
        val vault = Vault(sync, key)
        val item = vault.items.single { it.name == "Forge" }
        val sent = vault.encode(vault.draft(item), item, made)
        assertTrue(sent.getJSONObject("login").getJSONArray("fido2Credentials").getJSONObject(0).getString("keyValue").startsWith("2."))
        sync.getJSONArray("ciphers").objects().single { it.getString("id") == item.id }.put("login", sent.getJSONObject("login"))
        val again = Vault(sync, key)
        val kept = again.passkeys(again[item.id]!!).single()
        assertContentEquals(made.id, kept.id)
        assertEquals("ada", kept.label)

        val get = WebAuthn.Get("""{"rpId":"example.com","challenge":"eHl6","userVerification":"required"}""")
        assertTrue(get.accepts(kept))
        val used = JSONObject(WebAuthn.answer(get, kept, "https://login.example.com", null, true, null)).getJSONObject("response")
        val client = used.bytes("clientDataJSON")
        assertEquals("""{"type":"webauthn.get","challenge":"eHl6","origin":"https://login.example.com","crossOrigin":false}""", client.decodeToString())
        fun verify(signed: JSONObject, hash: ByteArray) = Signature.getInstance("SHA256withECDSA").run { initVerify(public); update(signed.bytes("authenticatorData") + hash); verify(signed.bytes("signature")) }
        assertTrue(verify(used, sha(client)))
        assertContentEquals(byteArrayOf(1, 2, 3, -1), used.bytes("userHandle"))
        // A browser's own hash is what gets signed
        val hash = sha("the browser's".toByteArray())
        assertTrue(verify(JSONObject(WebAuthn.answer(get, kept, "https://example.com", null, false, hash)).getJSONObject("response"), hash))

        // A second one is added, the same one is replaced
        val other = create.passkey()
        assertEquals(2, again.encode(again.draft(again[item.id]!!), again[item.id], other).getJSONObject("login").getJSONArray("fido2Credentials").length())
        assertEquals(1, again.encode(again.draft(again[item.id]!!), again[item.id], kept).getJSONObject("login").getJSONArray("fido2Credentials").length())
    }

    @Test fun whichOnesASiteGets() {
        val p = create.passkey()
        fun get(ids: String) = WebAuthn.Get("""{"rpId":"example.com","challenge":"eA","allowCredentials":[$ids]}""")
        assertTrue(get("").accepts(p))
        assertTrue(get("""{"type":"public-key","id":"${Passkey.b64(p.id)}"}""").accepts(p))
        assertFalse(get("""{"type":"public-key","id":"AAAA"}""").accepts(p))
        assertFalse(WebAuthn.Get("""{"rpId":"other.com","challenge":"eA"}""").accepts(p))
        assertFalse(WebAuthn.Create("""{"rp":{"id":"a.com"},"user":{"id":"AA"},"challenge":"eA","pubKeyCredParams":[{"alg":-257}]}""").supported)
    }

    @Test fun onlyTheSiteItself() {
        WebAuthn.checkSite("example.com", "https://example.com", sites)
        WebAuthn.checkSite("example.com", "https://a.b.example.com:8443", sites)
        for ((rp, origin) in listOf("example.com" to "https://badexample.com", "example.com" to "http://example.com", "co.uk" to "https://shop.co.uk", "a.example.com" to "https://example.com", "example.com" to "android:apk-key-hash:x"))
            assertFailsWith<PasskeyException>("$rp from $origin") { WebAuthn.checkSite(rp, origin, sites) }
        val links = JSONArray().put(JSONObject().put("relation", JSONArray(listOf("delegate_permission/common.get_login_creds"))).put("target", JSONObject().put("namespace", "android_app").put("package_name", "com.app").put("sha256_cert_fingerprints", JSONArray(listOf("aa:bb"))))).toString()
        assertTrue(WebAuthn.linked(links, "com.app", setOf("AA:BB")))
        assertFalse(WebAuthn.linked(links, "com.app", setOf("AA:CC")))
        assertFalse(WebAuthn.linked(links, "com.other", setOf("AA:BB")))
        assertFalse(WebAuthn.linked(links.replace("get_login_creds", "handle_all_urls"), "com.app", setOf("AA:BB")))
    }

    @Test fun files() {
        val file = File.createTempFile("coffret", null)
        try {
            for (size in listOf(0, 1, 15, 16, 200_000)) {
                val plain = ByteArray(size) { it.toByte() }
                Crypto.encryptFile(plain.inputStream(), file, key)
                assertEquals(Crypto.sealedSize(size.toLong()), file.length())
                assertContentEquals(plain, ByteArrayOutputStream().also { Crypto.decryptFile(file, it, key) }.toByteArray())
            }
            val changed = file.readBytes().also { it[1000] = (it[1000] + 1).toByte() }
            file.writeBytes(changed)
            val out = ByteArrayOutputStream()
            assertFailsWith<CryptoException> { Crypto.decryptFile(file, out, key) }
            assertEquals(0, out.size())
        } finally {
            file.delete()
        }
    }
}
