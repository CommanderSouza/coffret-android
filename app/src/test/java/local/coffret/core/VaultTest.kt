package local.coffret.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyPairGenerator
import java.security.spec.MGF1ParameterSpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** testdata/ holds a made-up vault that Bitwarden's own command line tool filled. */
class VaultTest {
    private val sync = JSONObject(File("../testdata/demo-vault.json").readText())
    private val key = SymKey.of(Base64.getDecoder().decode(File("../testdata/demo-key.txt").readText().trim()))
    private val vault = Vault(sync, key)
    private fun Vault.named(name: String) = items.single { it.name == name }

    /** JSON that compares by value. */
    private fun plain(json: Any?): Any? = when (json) {
        is JSONObject -> json.keys().asSequence().associateWith { plain(json.get(it)) }
        is JSONArray -> (0 until json.length()).map { plain(json.get(it)) }
        JSONObject.NULL -> null
        else -> json
    }

    @Test fun readsWhatBitwardenWrote() {
        assertEquals(14, vault.items.size)
        assertEquals(listOf("Home", "Shopping", "Work"), vault.folders.map { it.name })
        assertEquals("Bakery orders", vault.items.first().name)
        val bank = vault.named("Bank")
        assertTrue(bank.guarded && bank.favorite && bank.editable)
        assertEquals("very-secret-9", vault.password(bank))
        assertEquals("bank.example.com", bank.host)
        assertEquals(6, vault.otp(vault.named("Forge"))!!.code(59).length)
        assertEquals(listOf(Custom("Branch", "Centre", 0), Custom("PIN", "4711", 1), Custom("Newsletter", "true", 2)), vault.open(vault.named("Library card")).fields)
        assertEquals(listOf("Train tickets"), vault.items.filter { it.has(listOf("rail", "SAM")) }.map { it.name })
    }

    @Test fun anUnchangedItemIsSentBackAsItCame() {
        for (item in vault.items) {
            val sent = vault.encode(vault.draft(item), item)
            assertEquals(plain(item.raw.getJSONObject(item.kind!!.part)), plain(sent.getJSONObject(item.kind!!.part)), item.name!!)
            for (name in listOf("name", "notes", "fields", "folderId", "favorite", "reprompt")) assertEquals(item.raw.opt(name).toString(), sent.opt(name).toString(), name)
        }
    }

    @Test fun whatCoffretDoesNotShowSurvivesAChange() {
        val raw = sync.getJSONArray("ciphers").objects().first { it.getString("id") == vault.named("Forge").id }
        val passkeys = JSONArray().put(JSONObject().put("credentialId", "2.x"))
        raw.getJSONObject("login").put("fido2Credentials", passkeys).put("somethingNew", 7)
        val changed = Vault(sync, key).run {
            assertEquals(1, named("Forge").passkeys)
            encode(draft(named("Forge")).let { it.copy(values = it.values + ("password" to "new")) }, named("Forge"))
        }
        assertEquals(plain(passkeys), plain(changed.getJSONObject("login").getJSONArray("fido2Credentials")))
        assertEquals(7, changed.getJSONObject("login").getInt("somethingNew"))
        assertEquals("tr0ub4dor&3", Crypto.decryptText(changed.getJSONArray("passwordHistory").getJSONObject(0).getString("password"), key))
    }

    @Test fun sharedItemsAndItemsWithTheirOwnKey() {
        val rsa = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val organisation = SymKey.random()
        val own = SymKey.random()
        val wrapped = Cipher.getInstance("RSA/ECB/OAEPPadding").run {
            init(Cipher.ENCRYPT_MODE, rsa.public, OAEPParameterSpec("SHA-1", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT))
            Base64.getEncoder().encodeToString(doFinal(organisation.bytes()))
        }
        sync.getJSONObject("profile").put("privateKey", Crypto.encrypt(rsa.private.encoded, key))
            .put("organizations", JSONArray().put(JSONObject().put("id", "org").put("key", "4.$wrapped")))
        fun item(id: String) = JSONObject().put("id", id).put("type", 1).put("organizationId", "org").put("revisionDate", "x")
        sync.getJSONArray("ciphers")
            .put(item("a").put("name", Crypto.encrypt("Shared", own)).put("key", Crypto.encrypt(own.bytes(), organisation)).put("login", JSONObject().put("password", Crypto.encrypt("p", own))))
            .put(item("b").put("name", Crypto.encrypt("Lost", SymKey.random())))
            .put(item("c").put("name", Crypto.encrypt("Hidden", organisation)).put("viewPassword", false))
        val vault = Vault(sync, key)
        assertEquals(17, vault.items.size)
        assertEquals("p", vault.password(vault["a"]!!))
        val sent = vault.encode(vault.draft(vault["a"]!!).copy(name = "New"), vault["a"])
        assertEquals("New", Crypto.decryptText(sent.getString("name"), own))
        assertEquals("org", sent.getString("organizationId"))
        assertNull(vault["b"]!!.name)
        assertFalse(vault["b"]!!.editable)
        assertFalse(vault["c"]!!.editable)
    }
}
