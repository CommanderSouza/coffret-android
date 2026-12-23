package local.coffret.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.util.UUID

/** The server answered with an error. [message] is its own. */
class ServerException(val status: Int, message: String) : Exception(message)

/** The refresh token no longer works: the password changed, or the session was ended elsewhere. */
class LoggedOutException : Exception("Log in again to sync")

/** The server wants a second factor: Bitwarden's numbers for the methods it accepts. */
class SecondFactorException(val methods: List<Int>) : Exception("The server asks for a second factor")

class Tokens(val access: String, val refresh: String?, val answer: JSONObject)

/**
 * Bitwarden's web API, as Vaultwarden and self-hosted Bitwarden serve it under one address.
 * Calls block; [device] tells this phone apart from the account's other devices.
 */
class Server(address: String, private val device: String, private val deviceName: String) {
    val address = tidy(address)
    private var access: String? = null

    /** Tells the refresh token to keep, whenever it changes. */
    var onRefresh: (String) -> Unit = {}
    var refresh: String? = null

    fun kdf(email: String) = Kdf.from(send("POST", "/identity/accounts/prelogin", JSONObject().put("email", email)))

    /** [code] answers a [SecondFactorException] with the method it is for. */
    fun login(email: String, hash: String, method: Int? = null, code: String? = null): Tokens {
        val form = mutableMapOf(
            "grant_type" to "password", "username" to email, "password" to hash, "scope" to "api offline_access", "client_id" to "mobile",
            "deviceType" to ANDROID, "deviceIdentifier" to device, "deviceName" to deviceName,
        )
        if (method != null && code != null) form += mapOf("twoFactorProvider" to "$method", "twoFactorToken" to code, "twoFactorRemember" to "0")
        return accept(token(form))
    }

    fun emailCode(email: String, hash: String) {
        send("POST", "/api/two-factor/send-email-login", JSONObject().put("email", email).put("masterPasswordHash", hash).put("deviceIdentifier", device))
    }

    private fun accept(answer: JSONObject): Tokens {
        val tokens = Tokens(answer.getString("access_token"), answer.text("refresh_token"), answer)
        access = tokens.access
        tokens.refresh?.let {
            refresh = it
            onRefresh(it)
        }
        return tokens
    }

    @Synchronized
    private fun renew(old: String?) {
        if (access != null && access != old) return // another call has just done it
        val token = refresh ?: throw LoggedOutException()
        try {
            accept(token(mapOf("grant_type" to "refresh_token", "client_id" to "mobile", "refresh_token" to token)))
        } catch (e: ServerException) {
            if (e.status in 400..403) throw LoggedOutException() else throw e
        }
    }

    private fun token(form: Map<String, String>): JSONObject {
        val body = form.entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }.toByteArray()
        return JSONObject(request("POST", "/identity/connect/token", body, "application/x-www-form-urlencoded", null).decodeToString())
    }

    fun sync() = call("GET", "/api/sync?excludeDomains=true")
    fun create(item: JSONObject) = call("POST", "/api/ciphers", item)
    fun change(id: String, item: JSONObject) = call("PUT", "/api/ciphers/$id", item)
    /** Folder and star are the user's own, also on an item that an organisation shares read-only. */
    fun place(id: String, folder: String?, favorite: Boolean) = call("PUT", "/api/ciphers/$id/partial", JSONObject().put("folderId", folder ?: JSONObject.NULL).put("favorite", favorite))
    fun trash(id: String) = call("PUT", "/api/ciphers/$id/delete")
    fun restore(id: String) = call("PUT", "/api/ciphers/$id/restore")
    fun delete(id: String) = call("DELETE", "/api/ciphers/$id")
    fun deleteAttachment(id: String, attachment: String) = call("DELETE", "/api/ciphers/$id/attachment/$attachment")

    /** Fetches an attachment, still encrypted, into [to]. */
    fun attachment(id: String, attachment: String, to: File) {
        val url = call("GET", "/api/ciphers/$id/attachment/$attachment").getString("url")
        // The address holds its own pass, so the login token is not sent along
        if (!url.startsWith("https://") && !url.startsWith("$address/")) throw IOException("The server gives an unsafe address for the file")
        val c = open("GET", url, null)
        try {
            if (c.responseCode !in 200..299) throw ServerException(c.responseCode, "The server answered with error ${c.responseCode}")
            c.inputStream.use { from -> to.outputStream().use { from.copyTo(it) } }
        } finally {
            c.disconnect()
        }
    }

    /** Sends [file], which is already encrypted. */
    fun attach(id: String, new: NewAttachment, file: File) {
        val slot = call("POST", "/api/ciphers/$id/attachment/v2", new.request)
        val attachment = slot.getString("attachmentId")
        try {
            if (slot.optInt("fileUploadType") != 0) throw IOException("The server wants the file sent to another place, which Coffret cannot do")
            val mark = "coffret-" + UUID.randomUUID()
            val head = "--$mark\r\nContent-Disposition: form-data; name=\"data\"; filename=\"${new.fileName}\"\r\nContent-Type: application/octet-stream\r\n\r\n".toByteArray()
            val tail = "\r\n--$mark--\r\n".toByteArray()
            val c = open("POST", "$address/api/ciphers/$id/attachment/$attachment", access)
            try {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$mark")
                c.setFixedLengthStreamingMode(head.size + file.length() + tail.size)
                c.outputStream.use { out ->
                    out.write(head)
                    file.inputStream().use { it.copyTo(out) }
                    out.write(tail)
                }
                if (c.responseCode !in 200..299) throw failure(c.responseCode, c.errorStream?.use { it.read(1 shl 20) }?.decodeToString().orEmpty())
            } finally {
                c.disconnect()
            }
        } catch (e: Exception) {
            // Else the item would show a file that is not there
            runCatching { deleteAttachment(id, attachment) }
            throw e
        }
    }

    fun addFolder(name: String) = call("POST", "/api/folders", JSONObject().put("name", name))
    fun renameFolder(id: String, name: String) = call("PUT", "/api/folders/$id", JSONObject().put("name", name))
    fun deleteFolder(id: String) = call("DELETE", "/api/folders/$id")

    /** The apps that a website says are its own, straight from the site. Null when it does not say. */
    fun assetLinks(host: String): String? {
        val c = open("GET", "https://$host/.well-known/assetlinks.json", null)
        return try {
            if (c.responseCode == 200) c.inputStream.use { it.read(4 shl 20) }.decodeToString() else null
        } finally {
            c.disconnect()
        }
    }

    /** A website's icon from the server's icon service, or null. */
    fun icon(host: String): ByteArray? = try {
        request("GET", "/icons/$host/icon.png", null, null, null, limit = 1 shl 20)
    } catch (_: ServerException) {
        null
    }

    private fun call(method: String, path: String, body: JSONObject? = null): JSONObject {
        if (access == null) renew(null)
        val used = access
        return try {
            send(method, path, body, used)
        } catch (e: ServerException) {
            if (e.status != 401) throw e
            renew(used)
            send(method, path, body, access)
        }
    }

    private fun send(method: String, path: String, body: JSONObject?, token: String? = null): JSONObject {
        val answer = request(method, path, body?.toString()?.toByteArray() ?: ByteArray(0).takeIf { method != "GET" }, "application/json", token).decodeToString()
        return if (answer.isBlank()) JSONObject() else try {
            JSONObject(answer)
        } catch (e: JSONException) {
            throw ServerException(200, "This address does not answer like a Bitwarden or Vaultwarden server")
        }
    }

    private fun request(method: String, path: String, body: ByteArray?, type: String?, token: String?, limit: Int = 64 shl 20): ByteArray {
        val c = open(method, address + path, token)
        try {
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", type)
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
            }
            val status = c.responseCode
            if (status in 200..299) return c.inputStream.use { it.read(limit) }
            throw failure(status, c.errorStream?.use { it.read(1 shl 20) }?.decodeToString().orEmpty())
        } finally {
            c.disconnect()
        }
    }

    private fun open(method: String, url: String, token: String?) = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
        requestMethod = method
        connectTimeout = 15_000
        readTimeout = 60_000
        instanceFollowRedirects = false // a password never follows to another address
        useCaches = false
        setRequestProperty("Accept", "application/json")
        if (url.startsWith("$address/")) {
            setRequestProperty("Device-Type", ANDROID)
            setRequestProperty("Bitwarden-Client-Name", "mobile")
            setRequestProperty("Bitwarden-Client-Version", API_VERSION)
        }
        token?.let { setRequestProperty("Authorization", "Bearer $it") }
    }

    private fun InputStream.read(limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16384)
        while (true) {
            val n = read(buffer)
            if (n < 0) return out.toByteArray()
            out.write(buffer, 0, n)
            if (out.size() > limit) throw IOException("The answer is too large")
        }
    }

    private fun failure(status: Int, body: String): Exception {
        val json = runCatching { JSONObject(body) }.getOrNull()
        if (json != null && !json.isNull("TwoFactorProviders2")) return SecondFactorException(json.getJSONObject("TwoFactorProviders2").keys().asSequence().mapNotNull { it.toIntOrNull() }.toList())
        val message = json?.let {
            (it.optJSONObject("ErrorModel") ?: it.optJSONObject("errorModel"))?.run { text("Message") ?: text("message") }
                ?: it.optJSONObject("validationErrors")?.run { keys().asSequence().mapNotNull { k -> (opt(k) as? JSONArray)?.optString(0) }.firstOrNull() }
                ?: it.text("message") ?: it.text("error_description")
        }
        return ServerException(status, message ?: if (status in 300..399) "The server sends this address elsewhere: use the address it ends at" else "The server answered with error $status")
    }

    companion object {
        private const val ANDROID = "0" // Bitwarden's number for this type of device

        /**
         * The version of Bitwarden's API that Coffret speaks. Servers leave out SSH keys below 2024.12, and from
         * 2026.10.1 on they would let in accounts with the "V2" encryption, which Coffret cannot read.
         */
        private const val API_VERSION = "2026.9.0"

        /** An https address without a slash at its end. */
        fun tidy(address: String): String {
            val a = address.trim().trimEnd('/')
            return if ("://" in a) a else "https://$a"
        }
    }
}
