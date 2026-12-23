package local.coffret.core

import org.bouncycastle.crypto.params.ECPrivateKeyParameters
import org.bouncycastle.crypto.util.PrivateKeyFactory
import org.bouncycastle.util.BigIntegers
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.UUID

/** What a passkey request cannot be answered with, named as WebAuthn names it. */
class PasskeyException(val kind: Kind, message: String) : Exception(message) {
    enum class Kind { NotAllowed, NotSupported, Security, InvalidState }
}

/** A passkey as Bitwarden keeps it in a login: [id] is the credential's, [key] its PKCS#8 private key. */
class Passkey(
    val id: ByteArray, val rpId: String, val rpName: String, val userHandle: ByteArray, val userName: String, val displayName: String,
    val counter: Long, val discoverable: Boolean, private val key: ByteArray,
) {
    val label get() = userName.ifEmpty { displayName.ifEmpty { rpId } }

    /** After one more use, for one that counts them. */
    fun used() = Passkey(id, rpId, rpName, userHandle, userName, displayName, counter + 1, discoverable, key)

    /** The values of its JSON, in the clear, by Bitwarden's names. */
    internal fun values() = mapOf(
        "credentialId" to idText(id), "keyType" to "public-key", "keyAlgorithm" to "ECDSA", "keyCurve" to "P-256", "keyValue" to b64(key), "rpId" to rpId,
        "rpName" to rpName, "userHandle" to b64(userHandle), "userName" to userName, "userDisplayName" to displayName, "counter" to "$counter", "discoverable" to "$discoverable",
    )

    internal fun sign(data: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run {
        initSign(KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(key)))
        update(data)
        sign()
    }

    /** The public point's two numbers, made from the private key. */
    internal fun point(): Pair<ByteArray, ByteArray> {
        val private = PrivateKeyFactory.createKey(key) as ECPrivateKeyParameters
        val q = private.parameters.g.multiply(private.d).normalize()
        return BigIntegers.asUnsignedByteArray(32, q.affineXCoord.toBigInteger()) to BigIntegers.asUnsignedByteArray(32, q.affineYCoord.toBigInteger())
    }

    companion object {
        private val encoder = Base64.getUrlEncoder().withoutPadding()
        fun b64(bytes: ByteArray): String = encoder.encodeToString(bytes)
        fun unb64(text: String): ByteArray = Base64.getUrlDecoder().decode(text.trimEnd('='))

        fun of(value: (String) -> String?): Passkey {
            if (value("keyAlgorithm") != "ECDSA" || value("keyCurve") != "P-256") throw CryptoException("A kind of passkey that Coffret does not know")
            return Passkey(
                idOf(value("credentialId")!!), value("rpId")!!, value("rpName").orEmpty(), value("userHandle")?.let(::unb64) ?: ByteArray(0), value("userName").orEmpty(),
                value("userDisplayName").orEmpty(), value("counter")?.toLongOrNull() ?: 0, value("discoverable") == "true", unb64(value("keyValue")!!),
            )
        }

        /** Bitwarden writes the 16 bytes of its own IDs as a UUID, and any other ID after `b64.`. */
        private fun idOf(text: String): ByteArray = if (text.startsWith("b64.")) unb64(text.drop(4)) else UUID.fromString(text).let { ByteBuffer.allocate(16).putLong(it.mostSignificantBits).putLong(it.leastSignificantBits).array() }
        private fun idText(id: ByteArray) = if (id.size == 16) ByteBuffer.wrap(id).let { UUID(it.getLong(), it.getLong()).toString() } else "b64." + b64(id)

        fun generate(rpId: String, rpName: String, userHandle: ByteArray, userName: String, displayName: String): Passkey {
            val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
            return Passkey(idOf(UUID.randomUUID().toString()), rpId, rpName, userHandle, userName, displayName, 0, true, pair.private.encoded)
        }
    }
}

/**
 * WebAuthn's requests and answers as JSON, which is how Android hands them over. [origin] is who asks: a website
 * as its browser tells it, or an app as `android:apk-key-hash:...`. A browser gives the hash of its own client data.
 */
object WebAuthn {
    class Get(json: String) {
        private val o = JSONObject(json)
        val rpId: String = o.getString("rpId").lowercase()
        val challenge: String = o.getString("challenge")
        val allowed: List<ByteArray> = o.optJSONArray("allowCredentials").objects().map { Passkey.unb64(it.getString("id")) }
        val verification: String = o.text("userVerification") ?: "preferred"

        /** A site that names no credentials only gets the ones made to be found without a name. */
        fun accepts(p: Passkey) = p.rpId.equals(rpId, true) && if (allowed.isEmpty()) p.discoverable else allowed.any { it.contentEquals(p.id) }
    }

    class Create(json: String) {
        private val o = JSONObject(json)
        val rpId: String = o.getJSONObject("rp").getString("id").lowercase()
        val rpName: String = o.getJSONObject("rp").text("name").orEmpty()
        val userHandle: ByteArray = Passkey.unb64(o.getJSONObject("user").getString("id"))
        val userName: String = o.getJSONObject("user").text("name").orEmpty()
        val displayName: String = o.getJSONObject("user").text("displayName").orEmpty()
        val challenge: String = o.getString("challenge")
        val excluded: List<ByteArray> = o.optJSONArray("excludeCredentials").objects().map { Passkey.unb64(it.getString("id")) }
        val verification: String = o.optJSONObject("authenticatorSelection")?.text("userVerification") ?: "preferred"
        val wantsProperties = o.optJSONObject("extensions")?.optBoolean("credProps") == true

        /** Only ES256, which every site takes. */
        val supported = o.optJSONArray("pubKeyCredParams").objects().let { all -> all.isEmpty() || all.any { it.optInt("alg") == ES256 } }

        fun passkey() = Passkey.generate(rpId, rpName, userHandle, userName, displayName)
    }

    /**
     * Refuses a site that asks for another one's passkeys: [rpId] has to be the host of [origin] or a domain above
     * it, and one that somebody can own.
     */
    fun checkSite(rpId: String, origin: String, sites: Sites) {
        val host = origin.takeIf { it.startsWith("https://") }?.let(Sites::hostOf)
        if (host == null || host != rpId && !host.endsWith(".$rpId") || sites.domainOf(rpId) == null)
            throw PasskeyException(PasskeyException.Kind.Security, "$origin may not use the passkeys of $rpId")
    }

    /** True when the site's own `assetlinks.json` names the app, by its package and one of its certificates. */
    fun linked(assetLinks: String, app: String, certificates: Set<String>): Boolean = JSONArray(assetLinks).objects().any { link ->
        val relations = link.optJSONArray("relation") ?: return@any false
        val target = link.optJSONObject("target") ?: return@any false
        (0 until relations.length()).any { relations.optString(it) == "delegate_permission/common.get_login_creds" } &&
            target.optString("namespace") == "android_app" && target.optString("package_name") == app &&
            target.optJSONArray("sha256_cert_fingerprints").let { f -> (0 until (f?.length() ?: 0)).any { f!!.optString(it).uppercase() in certificates } }
    }

    fun answer(request: Get, p: Passkey, origin: String, app: String?, verified: Boolean, clientDataHash: ByteArray?): String {
        val client = clientData("webauthn.get", request.challenge, origin, app)
        val data = authenticatorData(p, verified, null)
        return response(p, JSONObject().put("clientDataJSON", Passkey.b64(client)).put("authenticatorData", Passkey.b64(data))
            .put("signature", Passkey.b64(p.sign(data + (clientDataHash ?: sha256(client))))).put("userHandle", Passkey.b64(p.userHandle)), JSONObject())
    }

    fun answer(request: Create, p: Passkey, origin: String, app: String?, verified: Boolean): String {
        val client = clientData("webauthn.create", request.challenge, origin, app)
        val (x, y) = p.point()
        val data = authenticatorData(p, verified, coseKey(x, y))
        val attestation = Cbor().map(3).text("fmt").text("none").text("attStmt").map(0).text("authData").bytes(data).done()
        return response(
            p,
            JSONObject().put("clientDataJSON", Passkey.b64(client)).put("attestationObject", Passkey.b64(attestation)).put("authenticatorData", Passkey.b64(data))
                .put("transports", JSONArray(listOf("internal", "hybrid"))).put("publicKeyAlgorithm", ES256).put("publicKey", Passkey.b64(SPKI + x + y)),
            JSONObject().apply { if (request.wantsProperties) put("credProps", JSONObject().put("rk", true)) },
        )
    }

    private fun response(p: Passkey, response: JSONObject, extensions: JSONObject) = JSONObject().put("id", Passkey.b64(p.id)).put("rawId", Passkey.b64(p.id))
        .put("type", "public-key").put("authenticatorAttachment", "platform").put("response", response).put("clientExtensionResults", extensions).toString()

    /** Written by hand, as the order of its parts is fixed. */
    private fun clientData(type: String, challenge: String, origin: String, app: String?): ByteArray {
        fun quote(s: String) = JSONObject.quote(s).replace("\\/", "/")
        return ("{\"type\":\"$type\",\"challenge\":${quote(challenge)},\"origin\":${quote(origin)},\"crossOrigin\":false" + (app?.let { ",\"androidPackageName\":${quote(it)}" } ?: "") + "}").toByteArray()
    }

    private fun authenticatorData(p: Passkey, verified: Boolean, coseKey: ByteArray?): ByteArray {
        // Present, and backed up as the vault is
        val flags = 0x01 or 0x08 or 0x10 or (if (verified) 0x04 else 0) or if (coseKey != null) 0x40 else 0
        val head = ByteBuffer.allocate(37).put(sha256(p.rpId.toByteArray())).put(flags.toByte()).putInt(p.counter.toInt()).array()
        if (coseKey == null) return head
        // No model number (AAGUID): Coffret does not pass for another password manager
        return head + ByteArray(16) + ByteBuffer.allocate(2).putShort(p.id.size.toShort()).array() + p.id + coseKey
    }

    private fun coseKey(x: ByteArray, y: ByteArray) = Cbor().map(5).number(1).number(2).number(3).number(ES256).number(-1).number(1).number(-2).bytes(x).number(-3).bytes(y).done()

    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    private const val ES256 = -7

    /** What comes before the two numbers of a P-256 key in its usual (SubjectPublicKeyInfo) form. */
    private val SPKI = "3059301306072a8648ce3d020106082a8648ce3d03010703420004".chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    /** The few kinds of CBOR that an answer needs. */
    private class Cbor {
        private val out = ByteArrayOutputStream()
        private fun head(type: Int, n: Int) = apply {
            val t = type shl 5
            when {
                n < 24 -> out.write(t or n)
                n < 256 -> { out.write(t or 24); out.write(n) }
                else -> { out.write(t or 25); out.write(n shr 8); out.write(n) }
            }
        }

        fun map(size: Int) = head(5, size)
        fun number(n: Int) = if (n >= 0) head(0, n) else head(1, -1 - n)
        fun bytes(b: ByteArray) = head(2, b.size).apply { out.write(b) }
        fun text(s: String) = s.toByteArray().let { head(3, it.size).apply { out.write(it) } }
        fun done(): ByteArray = out.toByteArray()
    }
}
