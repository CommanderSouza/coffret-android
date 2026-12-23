package local.coffret.core

import org.json.JSONObject
import org.junit.Assume.assumeTrue
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.security.KeyPairGenerator
import java.util.Base64
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Against a throwaway server, never a real account:
 * `COFFRET_TEST_SERVER=http://127.0.0.1:18085 mise exec -- gradle testDebugUnitTest`.
 * Skipped without that variable. The server has to allow sign-ups.
 */
class LiveTest {
    private val address = System.getenv("COFFRET_TEST_SERVER").orEmpty()

    /** Signs up and logs in, as the web vault does. */
    private fun account(kdf: Kdf, email: String = "test-${UUID.randomUUID()}@example.com", password: String = "correct horse ü"): Triple<Server, SymKey, String> {
        val key = SymKey.random()
        val rsa = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val master = Crypto.masterKey(password, email, kdf)
        val hash = Crypto.loginHash(master, password)
        val body = kdf.toJson().put("email", email).put("masterPasswordHash", hash).put("key", Crypto.encrypt(key.bytes(), Crypto.stretch(master)))
            .put("keys", JSONObject().put("publicKey", Base64.getEncoder().encodeToString(rsa.public.encoded)).put("encryptedPrivateKey", Crypto.encrypt(rsa.private.encoded, key)))
        val token = post("send-verification-email", JSONObject().put("email", email).put("name", "Test"))
        post("finish", body.put("userSymmetricKey", body.remove("key")).put("userAsymmetricKeys", body.remove("keys")).put("emailVerificationToken", token))
        return Triple(Server(address, UUID.randomUUID().toString(), "test"), key, email)
    }

    private fun post(path: String, body: JSONObject): String {
        val c = URI("$address/identity/accounts/register/$path").toURL().openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        assertEquals(200, c.responseCode, c.errorStream?.readBytes()?.decodeToString())
        return c.inputStream.readBytes().decodeToString()
    }

    @Test fun aVaultFromSignUpToTrash() {
        assumeTrue(address.isNotEmpty())
        for (kdf in listOf(Kdf(false, 600_000), Kdf(true, 3, 64, 4))) {
            val password = "correct horse ü"
            val (server, _, email) = account(kdf, password = password)
            assertEquals(kdf, server.kdf(email))
            val master = Crypto.masterKey(password, " ${email.uppercase()} ", server.kdf(email))
            assertFailsWith<ServerException> { server.login(email, Crypto.loginHash(master, "wrong")) }
            val answer = server.login(email, Crypto.loginHash(master, password)).answer
            val key = SymKey.of(Crypto.decrypt(answer.getString("Key"), Crypto.stretch(master)))

            fun vault() = Vault(server.sync(), key)
            val folder = server.addFolder(vault().folderName("Família")).getString("id")
            val login = Draft(
                Kind.Login, "Example", mapOf("username" to "me", "password" to "first", "totp" to "GEZDGNBVGY3TQOJQ"),
                listOf(Address("https://example.com"), Address("androidapp://com.example", Sites.EXACT)),
                listOf(Custom("PIN", "1234", 1), Custom("On", "true", 2)), "notes\nhere", folder, favorite = true, guarded = true,
            )
            val id = server.create(vault().encode(login, null)).getString("id")
            for (kind in Kind.entries - Kind.Login) {
                val values = if (kind == Kind.SshKey) SshKeys.generate() else kind.specs.associate { it.key to it.label }
                val draft = Draft(kind, "A ${kind.label}", values, notes = "n")
                val made = server.create(vault().encode(draft, null)).getString("id")
                vault().run { assertEquals(draft, draft(this[made]!!)) }
            }
            var vault = vault()
            assertEquals(Kind.entries.size, vault.items.size)
            assertEquals("Família", vault.folders.single().name)
            assertEquals(login, vault.draft(vault[id]!!))

            // A change keeps what Coffret does not know, and remembers the old password
            val changed = login.copy(values = login.values + ("password" to "second"), favorite = false)
            val stale = vault[id]!!
            server.change(id, vault.encode(changed, stale))
            vault = vault()
            assertEquals(changed, vault.draft(vault[id]!!))
            assertEquals("first", vault.open(vault[id]!!).history.single().first)
            Thread.sleep(2100) // Vaultwarden overlooks a difference of a second
            server.change(id, vault.encode(changed.copy(name = "Newer"), vault[id]))
            assertFailsWith<ServerException>("an old copy must not win") { server.change(id, vault.encode(changed, stale)) }

            // A passkey, and a file to there and back
            val passkey = Passkey.generate("example.com", "Example", byteArrayOf(1), "me", "Me")
            vault().run { server.change(id, encode(draft(this[id]!!), this[id], passkey)) }
            vault().run { assertEquals("me", passkeys(this[id]!!).single().userName) }
            val file = File.createTempFile("coffret", null)
            val bytes = ByteArray(100_000) { it.toByte() }
            vault().run {
                val new = attach(this[id]!!, "scan ü.pdf", bytes.size.toLong())
                Crypto.encryptFile(bytes.inputStream(), file, new.key)
                server.attach(id, new, file)
            }
            vault().run {
                val attachment = open(this[id]!!).attachments.single()
                assertEquals("scan ü.pdf", attachment.name)
                server.attachment(id, attachment.id, file)
                assertContentEquals(bytes, ByteArrayOutputStream().also { Crypto.decryptFile(file, it, attachmentKey(this[id]!!, attachment)) }.toByteArray())
                server.deleteAttachment(id, attachment.id)
            }
            assertTrue(vault().run { open(this[id]!!).attachments.isEmpty() })
            file.delete()

            server.place(id, null, true)
            vault().run { assertNull(this[id]!!.folderId); assertTrue(this[id]!!.favorite) }
            server.trash(id)
            assertTrue(vault()[id]!!.deleted)
            server.restore(id)
            assertTrue(!vault()[id]!!.deleted)
            server.delete(id)
            assertNull(vault()[id])
            server.deleteFolder(folder)
            assertTrue(vault().folders.isEmpty())

            // A new process has only the refresh token
            val later = Server(address, UUID.randomUUID().toString(), "test").apply { refresh = server.refresh }
            assertEquals(Kind.entries.size - 1, Vault(later.sync(), key).items.size)
            later.refresh = "nonsense"
            assertFailsWith<LoggedOutException> { Server(address, "x", "test").apply { refresh = "nonsense" }.sync() }
        }
    }

    /** Makes the account that other tests and the emulator use. */
    @Test fun demoAccount() {
        val email = System.getenv("COFFRET_DEMO_EMAIL").orEmpty()
        assumeTrue(address.isNotEmpty() && email.isNotEmpty())
        account(Kdf(false, 600_000), email, "demo demo demo")
    }
}
