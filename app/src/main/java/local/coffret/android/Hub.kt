package local.coffret.android

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import local.coffret.core.Attachment
import local.coffret.core.Crypto
import local.coffret.core.CryptoException
import local.coffret.core.Draft
import local.coffret.core.Generator
import local.coffret.core.Item
import local.coffret.core.Kdf
import local.coffret.core.LoggedOutException
import local.coffret.core.Passkey
import local.coffret.core.Server
import local.coffret.core.Sites
import local.coffret.core.SymKey
import local.coffret.core.Vault
import local.escale.integration.EscaleProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import javax.crypto.Cipher

enum class Phase { LoggedOut, Locked, Open }

data class State(
    val phase: Phase = Phase.LoggedOut,
    val email: String = "",
    val server: String = "",
    /** Only while open. */
    val vault: Vault? = null,
    val syncing: Boolean = false,
    /** When the vault last came from the server, in ms. */
    val synced: Long = 0,
    val problem: String? = null,
    /** The server ended the session: the password is needed once more to sync. */
    val loggedOut: Boolean = false,
    val fingerprint: Boolean = false,
)

/** The account, the open vault and everything that changes them. The keys live only here, and only while open. */
object Hub {
    private lateinit var app: Context
    private lateinit var store: Store
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val work = Mutex()

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var account: JSONObject? = null
    private var server: Server? = null
    private var key: SymKey? = null

    lateinit var settings: Settings private set
    val generator = Generator { words.value }
    private val words = lazy { app.resources.openRawResource(R.raw.words).bufferedReader().readLines() }
    val sites by lazy { app.resources.openRawResource(R.raw.suffixes).bufferedReader().useLines { Sites(it) } }

    @Synchronized
    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        store = Store(app)
        // Left when Android ended Coffret with the vault open
        opened.deleteRecursively()
        settings = Settings(app.getSharedPreferences("settings", Context.MODE_PRIVATE))
        account = try {
            store.read(ACCOUNT)
        } catch (e: Exception) {
            // The phone's key store lost the key: the vault itself is safe on the server
            Log.e("Coffret", "The kept account cannot be read", e)
            null
        }
        closed()
    }

    private fun closed() = _state.update {
        val a = account ?: return@update State()
        State(Phase.Locked, a.getString("email"), a.getString("server"), synced = a.optLong("synced"), loggedOut = a.optBoolean("loggedOut"), fingerprint = a.has("finger"))
    }

    // ---- Opening and locking ----

    /**
     * Logs in, or in again after the server ended the session. Throws [local.coffret.core.SecondFactorException]
     * when a code is needed: call again with it.
     */
    suspend fun login(address: String, email: String, password: String, method: Int? = null, code: String? = null) = withContext(Dispatchers.Default) {
        val mail = email.trim()
        val device = account?.optString("device")?.ifEmpty { null } ?: device()
        val connection = connect(address, device)
        val kdf = net { connection.kdf(mail) }
        val master = Crypto.masterKey(password, mail, kdf)
        val answer = net { connection.login(mail, Crypto.loginHash(master, password), method, code) }.answer
        val wrapped = answer.optString("Key")
        if (!wrapped.startsWith("2.")) throw CryptoException("This account uses an encryption that Coffret does not know yet")
        val user = SymKey.of(Crypto.decrypt(wrapped, Crypto.stretch(master)))
        val sync = net { connection.sync() }
        val vault = Vault(sync, user)
        withContext(Dispatchers.Main) {
            if (account?.optString("email") != mail) Store.Fingerprint.forget()
            val finger = account?.optJSONObject("finger")?.takeIf { account?.optString("email") == mail && account?.optString("key") == wrapped }
            account = JSONObject().put("server", connection.address).put("email", mail).put("kdf", kdf.toJson()).put("key", wrapped)
                .put("refresh", connection.refresh).put("device", device).putOpt("finger", finger)
            keep(sync)
            open(user, vault, connection)
        }
    }

    suspend fun emailCode(address: String, email: String, password: String) = withContext(Dispatchers.Default) {
        val connection = connect(address, device())
        val hash = Crypto.loginHash(Crypto.masterKey(password, email.trim(), net { connection.kdf(email.trim()) }), password)
        net { connection.emailCode(email.trim(), hash) }
    }

    private fun device() = settings.device ?: UUID.randomUUID().toString().also { settings.device = it }

    private fun connect(address: String, device: String) = Server(address, device, Build.MODEL ?: "Android").apply {
        require(this.address.startsWith("https://")) { "The address has to start with https://" }
    }

    /** False when the password is wrong. */
    suspend fun unlock(password: String): Boolean {
        val user = withContext(Dispatchers.Default) { unwrap(password) } ?: return false
        openKept(user)
        return true
    }

    /** The user key, or null when [password] does not fit. */
    private fun unwrap(password: String): SymKey? {
        val a = account ?: return null
        return try {
            SymKey.of(Crypto.decrypt(a.getString("key"), Crypto.stretch(Crypto.masterKey(password, a.getString("email"), Kdf.from(a.getJSONObject("kdf"))))))
        } catch (_: CryptoException) {
            null
        }
    }

    /** For items that ask for the master password again. */
    suspend fun check(password: String) = withContext(Dispatchers.Default) { unwrap(password)?.wipe() != null }

    private suspend fun openKept(user: SymKey) {
        val vault = withContext(Dispatchers.Default) { store.read(VAULT)?.let { Vault(it, user) } }
        val a = account ?: return
        val connection = connect(a.getString("server"), a.getString("device")).apply {
            refresh = a.optString("refresh").ifEmpty { null }
        }
        open(user, vault ?: Vault(JSONObject().put("profile", JSONObject()), user), connection)
        sync()
    }

    private fun open(user: SymKey, vault: Vault, connection: Server) {
        connection.onRefresh = { token ->
            scope.launch {
                account?.put("refresh", token)
                saveAccount()
            }
        }
        key = user
        server = connection
        Icons.clear()
        closed()
        _state.update { it.copy(phase = Phase.Open, vault = vault) }
        shareNames()
        touch()
        EscaleProvider.changed(app)
    }

    fun lock() {
        idle?.cancel()
        key?.wipe()
        key = null
        server = null
        Icons.clear()
        opened.deleteRecursively()
        closed()
        EscaleProvider.changed(app)
    }

    /** Forgets the account on this phone. The vault on the server stays as it is. */
    fun logout() {
        account = null
        for (name in listOf(ACCOUNT, VAULT, NAMES)) store.delete(name)
        iconDir.deleteRecursively()
        Store.Fingerprint.forget()
        lock()
    }

    // ---- The idle lock ----

    private var idle: Job? = null
    private var lastUse = 0L

    /** Someone is using Coffret. */
    fun touch() {
        if (state.value.phase != Phase.Open) return
        val fresh = idle?.isActive == true
        lastUse = SystemClock.elapsedRealtime()
        if (!fresh) idle = scope.launch {
            while (true) {
                val left = lastUse + settings.lockMinutes.coerceAtLeast(1) * 60_000L - SystemClock.elapsedRealtime()
                if (left <= 0) break
                delay(left)
            }
            lock()
        }
    }

    /** Android stops the clock of an app in the background: called before anything of the vault is shown. */
    fun lockIfIdle() {
        if (state.value.phase == Phase.Open && SystemClock.elapsedRealtime() - lastUse > settings.lockMinutes.coerceAtLeast(1) * 60_000L) lock()
    }

    /** Coffret itself opened another app's window, to choose or show a file: that is not leaving. */
    fun elsewhere() {
        away = true
    }

    private var away = false

    /** Coffret's window went away. */
    fun left() {
        if (settings.lockMinutes == 0 && !away) lock()
        away = false
    }

    // ---- The fingerprint ----

    /** Keeps the user key behind [cipher], which the fingerprint has just allowed. */
    fun keepFingerprint(cipher: Cipher) {
        val user = key ?: return
        account?.put("finger", JSONObject().put("iv", encode(cipher.iv)).put("key", encode(cipher.doFinal(user.bytes()))))
        scope.launch { saveAccount() }
        _state.update { it.copy(fingerprint = true) }
    }

    fun forgetFingerprint() {
        Store.Fingerprint.forget()
        account?.remove("finger")
        scope.launch { saveAccount() }
        _state.update { it.copy(fingerprint = false) }
    }

    /** Null when the phone's fingerprints changed, or none is kept. */
    fun fingerprintCipher(): Cipher? = account?.optJSONObject("finger")?.let { Store.Fingerprint.opening(decode(it.getString("iv"))) }

    suspend fun unlock(cipher: Cipher) {
        val kept = account?.optJSONObject("finger") ?: return
        openKept(SymKey.of(cipher.doFinal(decode(kept.getString("key")))))
    }

    private fun encode(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun decode(text: String) = Base64.decode(text, Base64.NO_WRAP)

    // ---- Syncing and changing ----

    fun sync() {
        scope.launch { work.withLock { pull() } }
    }

    /** Opens the newest copy when the last one is some minutes old. */
    fun syncIfOld() {
        if (state.value.phase == Phase.Open && System.currentTimeMillis() - state.value.synced > 5 * 60_000) sync()
    }

    private suspend fun pull() {
        val connection = server ?: return
        val user = key ?: return
        _state.update { it.copy(syncing = true) }
        try {
            val sync = net { connection.sync() }
            val vault = withContext(Dispatchers.Default) { Vault(sync, user) }
            if (key !== user) return // locked meanwhile
            keep(sync)
            _state.update { it.copy(vault = vault, synced = account?.optLong("synced") ?: 0, problem = null, loggedOut = false) }
            shareNames()
            EscaleProvider.changed(app)
        } catch (e: LoggedOutException) {
            account?.put("loggedOut", true)
            saveAccount()
            _state.update { it.copy(loggedOut = true, problem = null) }
        } catch (e: Exception) {
            if (key === user) _state.update { it.copy(problem = reason(e)) }
        } finally {
            _state.update { it.copy(syncing = false) }
        }
    }

    /** Sends one change, then reads the vault again. Throws with a [reason] when the change did not reach the server. */
    private suspend fun change(send: (Server, Vault) -> Unit) = work.withLock {
        val connection = server ?: throw LoggedOutException()
        val vault = state.value.vault ?: throw LoggedOutException()
        touch()
        net { send(connection, vault) }
        pull()
    }

    suspend fun save(draft: Draft, item: Item?, passkey: Passkey? = null): String {
        var id = item?.id
        change { s, v ->
            val body = v.encode(draft, item, passkey)
            if (item == null) id = s.create(body).getString("id") else s.change(item.id, body)
        }
        return id!!
    }

    suspend fun favorite(item: Item, on: Boolean) = change { s, _ -> s.place(item.id, item.folderId, on) }
    suspend fun trash(item: Item) = change { s, _ -> s.trash(item.id) }
    suspend fun restore(item: Item) = change { s, _ -> s.restore(item.id) }
    suspend fun delete(item: Item) = change { s, _ -> s.delete(item.id) }
    suspend fun saveFolder(id: String?, name: String) = change { s, v -> v.folderName(name).let { if (id == null) s.addFolder(it) else s.renameFolder(id, it) } }
    suspend fun deleteFolder(id: String) = change { s, _ -> s.deleteFolder(id) }

    // ---- Attachments ----

    /** Decrypted, for another app to show. Gone when the vault locks. */
    suspend fun openAttachment(item: Item, attachment: Attachment): File {
        val file = File(opened, "${attachment.id}/${attachment.name.replace(Regex("[/\\x00-\\x1f]"), "_").trimStart('.').takeLast(100).ifEmpty { "file" }}")
        file.parentFile!!.mkdirs()
        fetch(item, attachment) { sealed, key -> file.outputStream().use { Crypto.decryptFile(sealed, it, key) } }
        // Locked while it came down
        if (state.value.phase != Phase.Open) opened.deleteRecursively()
        return file
    }

    suspend fun saveAttachment(item: Item, attachment: Attachment, to: Uri) =
        fetch(item, attachment) { sealed, key -> (app.contentResolver.openOutputStream(to, "wt") ?: throw IOException()).use { Crypto.decryptFile(sealed, it, key) } }

    private suspend fun fetch(item: Item, attachment: Attachment, use: (File, SymKey) -> Unit) {
        val connection = server ?: throw LoggedOutException()
        val vault = state.value.vault ?: throw LoggedOutException()
        touch()
        net {
            sealed { file ->
                connection.attachment(item.id, attachment.id, file)
                use(file, vault.attachmentKey(item, attachment))
            }
        }
    }

    suspend fun attach(item: Item, from: Uri) = change { s, v ->
        sealed { file ->
            // The size is told to the server first and has to be right, so the file is read to its end before
            val size = (app.contentResolver.openInputStream(from) ?: throw IOException()).use { it.copyTo(OutputStream.nullOutputStream()) }
            val new = v.attach(v[item.id] ?: throw CryptoException("The item is gone"), describe(app, from), size)
            app.contentResolver.openInputStream(from)!!.use { Crypto.encryptFile(it, file, new.key) }
            if (file.length() != Crypto.sealedSize(size)) throw IOException()
            s.attach(item.id, new, file)
        }
    }

    suspend fun deleteAttachment(item: Item, attachment: Attachment) = change { s, _ -> s.deleteAttachment(item.id, attachment.id) }

    /** A scratch file that only ever holds what is encrypted. */
    private fun sealed(use: (File) -> Unit) {
        val file = File.createTempFile("sealed", null, app.cacheDir)
        try {
            use(file)
        } finally {
            file.delete()
        }
    }

    private val opened get() = File(app.cacheDir, "open")

    suspend fun assetLinks(host: String): String? = server?.let { s -> net { s.assetLinks(host) } }

    /** Websites' icons, kept sealed with the vault's key: see [Icons]. */
    val iconDir get() = File(app.noBackupFilesDir, "icons")

    /** The vault's key while it is open, for [Icons]. */
    fun iconKey(): SymKey? = key

    suspend fun icon(host: String): ByteArray? = server?.let { s ->
        try {
            net { s.icon(host) }
        } catch (_: IOException) {
            null
        }
    }

    private suspend fun <T> net(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    /** What to tell when something failed. */
    fun reason(e: Throwable): String = when (e) {
        is java.net.UnknownHostException, is java.net.ConnectException, is java.net.SocketTimeoutException, is java.net.NoRouteToHostException -> "The server cannot be reached"
        is javax.net.ssl.SSLException -> "The connection is not secure: ${e.message}"
        is IOException -> "The connection was cut"
        else -> e.message ?: e.javaClass.simpleName
    }

    private suspend fun keep(sync: JSONObject) {
        account?.put("synced", System.currentTimeMillis())?.remove("loggedOut")
        withContext(Dispatchers.IO) { store.write(VAULT, sync) }
        saveAccount()
    }

    private suspend fun saveAccount() {
        val text = account?.toString() ?: return
        withContext(Dispatchers.IO) { store.write(ACCOUNT, JSONObject(text)) }
    }

    // ---- Names for Escale ----

    /** When the setting allows it, the names stay readable for Escale while the vault is locked. */
    fun shareNames() {
        if (!settings.shareNames) return store.delete(NAMES)
        val items = state.value.vault?.items ?: return
        val names = JSONArray(items.filter { it.name != null && !it.deleted && !it.archived }.map {
            JSONObject().put("id", it.id).put("name", it.name).put("host", it.host.orEmpty()).put("kind", it.raw.optInt("type"))
        })
        scope.launch(Dispatchers.IO) { store.write(NAMES, JSONObject().put("items", names)) }
    }

    fun sharedNames(): JSONArray? = if (settings.shareNames) runCatching { store.read(NAMES) }.getOrNull()?.optJSONArray("items") else null

    private const val ACCOUNT = "account"
    private const val VAULT = "vault"
    private const val NAMES = "names"
}

/** Nothing here is secret. */
class Settings(private val prefs: SharedPreferences) {
    /** 0 locks whenever Coffret is left. */
    var lockMinutes: Int
        get() = prefs.getInt("lock", 10)
        set(value) = prefs.edit().putInt("lock", value).apply()
    var icons: Boolean
        get() = prefs.getBoolean("icons", true)
        set(value) = prefs.edit().putBoolean("icons", value).apply()
    var copyCode: Boolean
        get() = prefs.getBoolean("copy_code", true)
        set(value) = prefs.edit().putBoolean("copy_code", value).apply()
    var shareNames: Boolean
        get() = prefs.getBoolean("share_names", false)
        set(value) = prefs.edit().putBoolean("share_names", value).apply()
    var device: String?
        get() = prefs.getString("device", null)
        set(value) = prefs.edit().putString("device", value).apply()
}
