package local.coffret.core

import org.json.JSONArray
import org.json.JSONObject
import java.security.PrivateKey
import java.text.Collator
import java.time.Instant

/** The kinds of item, with Bitwarden's number and the name of their part of an item's JSON. */
enum class Kind(val number: Int, val part: String, val label: String, val plural: String, val specs: List<Spec>) {
    Login(1, "login", "Login", "Logins", listOf(Spec("username", "Username", input = Input.Email), Spec("password", "Password", secret = true), Spec("totp", "One-time code secret", secret = true))),
    Card(3, "card", "Card", "Cards", listOf(
        Spec("cardholderName", "Name on the card", input = Input.Name), Spec("number", "Number", secret = true, input = Input.Number), Spec("brand", "Brand"),
        Spec("expMonth", "Expires, month", input = Input.Number), Spec("expYear", "Expires, year", input = Input.Number), Spec("code", "Security code", secret = true, input = Input.Number),
    )),
    Identity(4, "identity", "Identity", "Identities", listOf(
        Spec("title", "Title"), Spec("firstName", "First name", input = Input.Name), Spec("middleName", "Middle name", input = Input.Name), Spec("lastName", "Last name", input = Input.Name),
        Spec("username", "Username"), Spec("company", "Company"), Spec("ssn", "Social security number", secret = true), Spec("passportNumber", "Passport number", secret = true),
        Spec("licenseNumber", "Licence number", secret = true), Spec("email", "Email", input = Input.Email), Spec("phone", "Phone", input = Input.Phone),
        Spec("address1", "Address"), Spec("address2", "Address, line 2"), Spec("address3", "Address, line 3"), Spec("city", "City"),
        Spec("state", "State"), Spec("postalCode", "Postal code"), Spec("country", "Country"),
    )),
    Note(2, "secureNote", "Secure note", "Secure notes", emptyList()),
    SshKey(5, "sshKey", "SSH key", "SSH keys", listOf(Spec("publicKey", "Public key"), Spec("keyFingerprint", "Fingerprint"), Spec("privateKey", "Private key", secret = true)));

    companion object {
        fun of(number: Int) = entries.find { it.number == number }
    }
}

enum class Input { Text, Name, Email, Number, Phone }

/** One of a kind's own values: its name in the JSON and what to call it. */
class Spec(val key: String, val label: String, val secret: Boolean = false, val input: Input = Input.Text)

data class Address(val uri: String, val match: Int? = null)

/** [type] is Bitwarden's: 0 text, 1 hidden, 2 yes or no, 3 linked to another value. */
data class Custom(val name: String, val value: String, val type: Int, val linkedId: Int? = null)

data class Folder(val id: String, val name: String)

/**
 * An item as the list needs it. Its secrets stay encrypted in [raw] until [Vault.open] is asked for them.
 * A null [name] means the item could not be decrypted.
 */
class Item internal constructor(internal val raw: JSONObject, val name: String?, val user: String, val addresses: List<Address>) {
    val id: String = raw.getString("id")
    val kind = Kind.of(raw.optInt("type"))
    val folderId = raw.text("folderId")
    val shared = raw.text("organizationId") != null
    val favorite = raw.optBoolean("favorite")
    val deleted = raw.text("deletedDate") != null
    val archived = raw.text("archivedDate") != null
    /** The master password is asked for again before its secrets show. */
    val guarded = raw.optInt("reprompt") == 1
    val seesSecrets = raw.optBoolean("viewPassword", true)
    /** What Coffret cannot read, it does not write. */
    val editable = name != null && kind != null && seesSecrets && raw.optBoolean("edit", true)
    val hasOtp = kind == Kind.Login && raw.optJSONObject("login")?.text("totp") != null
    val passkeys = raw.optJSONObject("login")?.optJSONArray("fido2Credentials")?.length() ?: 0
    val host = addresses.firstNotNullOfOrNull { Sites.iconHost(it.uri) }

    /** Days, as the server keeps them, in UTC. */
    val changed = raw.text("revisionDate").orEmpty().take(10)
    val added = raw.text("creationDate").orEmpty().take(10)

    fun has(words: List<String>) = words.all { w -> name.orEmpty().contains(w, true) || user.contains(w, true) || addresses.any { it.uri.contains(w, true) } }
}

/** Everything in an item, decrypted. */
class Contents(
    val values: Map<String, String>,
    val notes: String,
    val fields: List<Custom>,
    /** Earlier passwords with the day they were replaced, newest first. */
    val history: List<Pair<String, String>>,
    val attachments: List<Attachment>,
)

/** A file kept with an item. [size] is the server's text for it. */
class Attachment(val id: String, val name: String, val size: String, internal val key: String?)

/** An attachment ready to go: what to tell the server, and the key to encrypt the file with. */
class NewAttachment(val request: JSONObject, val fileName: String, val key: SymKey)

/** An item being added or changed. */
data class Draft(
    val kind: Kind,
    val name: String = "",
    val values: Map<String, String> = emptyMap(),
    val addresses: List<Address> = emptyList(),
    val fields: List<Custom> = emptyList(),
    val notes: String = "",
    val folderId: String? = null,
    val favorite: Boolean = false,
    val guarded: Boolean = false,
)

/** The decrypted view of what the server's sync sent. Names are read at once, secrets when asked for. */
class Vault(sync: JSONObject, private val userKey: SymKey) {
    private val userId = sync.getJSONObject("profile").text("id")
    private val organisations = organisationKeys(sync.getJSONObject("profile"))

    val folders: List<Folder> = sync.optJSONArray("folders").objects()
        .map { Folder(it.getString("id"), quietly { Crypto.decryptText(it.getString("name"), userKey) } ?: "?") }.sortedWith(compareBy(collator) { it.name })
    val items: List<Item> = sync.optJSONArray("ciphers").objects().map(::read).sortedWith(compareBy(collator) { it.name.orEmpty() })

    operator fun get(id: String) = items.find { it.id == id }

    private fun organisationKeys(profile: JSONObject): Map<String, SymKey> {
        val all = profile.optJSONArray("organizations").objects()
        if (all.isEmpty()) return emptyMap()
        val key: PrivateKey = quietly { Crypto.privateKey(Crypto.decrypt(profile.getString("privateKey"), userKey)) } ?: return emptyMap()
        return all.mapNotNull { o -> quietly { Crypto.unwrap(o.getString("key"), key) }?.let { o.getString("id") to it } }.toMap()
    }

    private fun read(raw: JSONObject): Item {
        val key = quietly { keyOf(raw) }
        val name = key?.let { quietly { Crypto.decryptText(raw.getString("name"), it) } } ?: return Item(raw, null, "", emptyList())
        val kind = Kind.of(raw.optInt("type"))
        val part = kind?.let { raw.optJSONObject(it.part) }
        fun value(name: String) = part?.text(name)?.let { quietly { Crypto.decryptText(it, key) } }.orEmpty()
        return Item(
            raw, name,
            user = when (kind) {
                Kind.Login -> value("username")
                Kind.Card -> value("brand")
                Kind.Identity -> "${value("firstName")} ${value("lastName")}".trim()
                else -> ""
            },
            addresses = if (kind != Kind.Login) emptyList() else part?.optJSONArray("uris").objects().mapNotNull { u ->
                quietly { Crypto.decryptText(u.getString("uri"), key) }?.let { Address(it, u.number("match")) }
            },
        )
    }

    /** An item's own key when it has one, else its organisation's or the user's. */
    private fun keyOf(raw: JSONObject): SymKey {
        val organisation = raw.text("organizationId")
        val owner = if (organisation == null) userKey else organisations[organisation] ?: throw CryptoException("No key for this organisation")
        return raw.text("key")?.let { SymKey.of(Crypto.decrypt(it, owner)) } ?: owner
    }

    fun open(item: Item): Contents {
        val key = keyOf(item.raw)
        fun JSONObject.plain(name: String) = text(name)?.let { Crypto.decryptText(it, key) }
        val part = item.kind?.let { item.raw.optJSONObject(it.part) }
        return Contents(
            values = item.kind?.specs.orEmpty().mapNotNull { s -> part?.plain(s.key)?.let { s.key to it } }.toMap(),
            notes = item.raw.plain("notes").orEmpty(),
            fields = item.raw.optJSONArray("fields").objects().map { Custom(it.plain("name").orEmpty(), it.plain("value").orEmpty(), it.optInt("type"), it.number("linkedId")) },
            history = item.raw.optJSONArray("passwordHistory").objects().mapNotNull { h -> h.plain("password")?.let { it to h.text("lastUsedDate").orEmpty().take(10) } },
            attachments = item.raw.optJSONArray("attachments").objects().map { Attachment(it.getString("id"), quietly { it.plain("fileName") } ?: "?", it.text("sizeName").orEmpty(), it.text("key")) },
        )
    }

    fun draft(item: Item): Draft {
        val c = open(item)
        return Draft(item.kind!!, item.name!!, c.values, item.addresses, c.fields, c.notes, item.folderId, item.favorite, item.guarded)
    }

    /** Only the password, for filling a form. */
    fun password(item: Item) = secret(item, "password")

    /** Old attachments have no key of their own and are encrypted like the item. */
    fun attachmentKey(item: Item, attachment: Attachment): SymKey = keyOf(item.raw).let { key -> attachment.key?.let { SymKey.of(Crypto.decrypt(it, key)) } ?: key }

    fun attach(item: Item, name: String, size: Long): NewAttachment {
        val key = keyOf(item.raw)
        val own = SymKey.random()
        val fileName = Crypto.encrypt(name, key)
        return NewAttachment(
            JSONObject().put("key", Crypto.encrypt(own.bytes(), key)).put("fileName", fileName).put("fileSize", Crypto.sealedSize(size)).put("adminRequest", false)
                .put("lastKnownRevisionDate", item.raw.get("revisionDate")),
            fileName, own,
        )
    }

    /** The passkeys in [item] that Coffret can use. */
    fun passkeys(item: Item): List<Passkey> {
        if (item.passkeys == 0 || item.name == null || !item.seesSecrets) return emptyList()
        val key = quietly { keyOf(item.raw) } ?: return emptyList()
        return item.raw.getJSONObject("login").optJSONArray("fido2Credentials").objects().mapNotNull { p -> quietly { Passkey.of { name -> p.text(name)?.let { Crypto.decryptText(it, key) } } } }
    }

    fun otp(item: Item) = secret(item, "totp")?.let(Otp::of)

    private fun secret(item: Item, name: String) = item.raw.optJSONObject("login")?.text(name)?.let { Crypto.decryptText(it, keyOf(item.raw)) }

    /**
     * The request that saves [draft], over [item] or as a new item. What did not change is sent back as it was
     * received, so what Coffret does not show (newer kinds of value) survives. [passkey] is added to the login, or
     * takes the place of the one with its ID.
     */
    fun encode(draft: Draft, item: Item?, passkey: Passkey? = null, now: Instant = Instant.now()): JSONObject {
        val key = item?.let { keyOf(it.raw) } ?: userKey
        val old = item?.let(::open)
        fun seal(text: String): Any = if (text.isEmpty()) JSONObject.NULL else Crypto.encrypt(text, key)
        val part = item?.raw?.optJSONObject(draft.kind.part)?.copy() ?: JSONObject()
        for (s in draft.kind.specs) {
            val new = draft.values[s.key].orEmpty()
            if (item == null || new != old?.values?.get(s.key).orEmpty()) part.put(s.key, seal(new))
        }
        if (draft.kind == Kind.Note) part.put("type", 0)
        if (draft.kind == Kind.Login && (item == null || draft.addresses != item.addresses)) {
            part.remove("uri") // the first address again, for old apps; the server fills it in
            part.put("uris", JSONArray(draft.addresses.filter { it.uri.isNotBlank() }.map {
                JSONObject().put("uri", seal(it.uri.trim())).put("uriChecksum", seal(Crypto.uriChecksum(it.uri.trim()))).put("match", it.match ?: JSONObject.NULL)
            }))
        }
        if (passkey != null) {
            val old = part.optJSONArray("fido2Credentials").objects()
            val at = item?.let(::passkeys).orEmpty().indexOfFirst { it.id.contentEquals(passkey.id) }.takeIf { old.size == item?.let(::passkeys)?.size } ?: -1
            val new = JSONObject().put("creationDate", old.getOrNull(at)?.text("creationDate") ?: now.toString())
            for ((name, value) in passkey.values()) new.put(name, if (value.isEmpty() && name !in setOf("userHandle", "counter")) JSONObject.NULL else Crypto.encrypt(value, key))
            part.put("fido2Credentials", JSONArray(if (at < 0) old + new else old.toMutableList().apply { set(at, new) }))
        }
        val out = JSONObject().put("type", draft.kind.number).put(draft.kind.part, part)
            .put("name", if (item != null && draft.name == item.name) item.raw.get("name") else seal(draft.name))
            .put("notes", if (item != null && draft.notes == old?.notes) item.raw.opt("notes") ?: JSONObject.NULL else seal(draft.notes))
            .put("folderId", draft.folderId ?: JSONObject.NULL).put("favorite", draft.favorite).put("reprompt", if (draft.guarded) 1 else 0)
            .put("fields", if (item != null && draft.fields == old?.fields) item.raw.opt("fields") ?: JSONObject.NULL else JSONArray(draft.fields.map {
                JSONObject().put("type", it.type).put("name", seal(it.name)).put("value", if (it.type == 3) JSONObject.NULL else seal(it.value)).put("linkedId", it.linkedId ?: JSONObject.NULL)
            }))
        userId?.let { out.put("encryptedFor", it) }
        if (item != null) {
            for (name in listOf("organizationId", "key", "passwordHistory")) item.raw.opt(name)?.let { out.put(name, it) }
            // Lets the server refuse a change made over an old copy
            out.put("lastKnownRevisionDate", item.raw.get("revisionDate"))
            val before = old?.values?.get("password").orEmpty()
            if (draft.kind == Kind.Login && draft.values["password"].orEmpty() != before) {
                part.put("passwordRevisionDate", now.toString())
                if (before.isNotEmpty()) {
                    val entry = JSONObject().put("password", item.raw.getJSONObject("login").get("password")).put("lastUsedDate", now.toString())
                    out.put("passwordHistory", JSONArray((listOf(entry) + item.raw.optJSONArray("passwordHistory").objects()).take(5)))
                }
            }
        }
        return out
    }

    fun folderName(name: String) = Crypto.encrypt(name, userKey)

    private companion object {
        val collator: Comparator<in String> = Collator.getInstance().apply { strength = Collator.SECONDARY }

        /** One item that cannot be read must not hide the others. */
        fun <T> quietly(block: () -> T): T? = try {
            block()
        } catch (_: Exception) {
            null
        }
    }
}

internal fun JSONObject.text(name: String): String? = if (isNull(name)) null else optString(name).ifEmpty { null }
private fun JSONObject.number(name: String): Int? = if (isNull(name)) null else optInt(name)
private fun JSONObject.copy() = JSONObject(toString())
internal fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)
