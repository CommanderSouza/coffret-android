package local.coffret.android

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.credentials.CreatePublicKeyCredentialRequest
import androidx.credentials.CreatePublicKeyCredentialResponse
import androidx.credentials.GetCredentialResponse
import androidx.credentials.GetPublicKeyCredentialOption
import androidx.credentials.PublicKeyCredential
import androidx.credentials.exceptions.CreateCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.domerrors.DomError
import androidx.credentials.exceptions.domerrors.InvalidStateError
import androidx.credentials.exceptions.domerrors.NotAllowedError
import androidx.credentials.exceptions.domerrors.NotSupportedError
import androidx.credentials.exceptions.domerrors.SecurityError
import androidx.credentials.exceptions.publickeycredential.CreatePublicKeyCredentialDomException
import androidx.credentials.exceptions.publickeycredential.GetPublicKeyCredentialDomException
import androidx.credentials.provider.CallingAppInfo
import androidx.credentials.provider.PendingIntentHandler
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import local.coffret.core.Address
import local.coffret.core.Draft
import local.coffret.core.Item
import local.coffret.core.Kind
import local.coffret.core.Passkey
import local.coffret.core.PasskeyException
import local.coffret.core.Vault
import local.coffret.core.WebAuthn
import local.escale.theme.EscaleTheme
import java.security.MessageDigest

/** Unlocks, checks who asks and who is holding the phone, then uses a passkey or makes one. */
class PasskeyActivity : ComponentActivity() {
    /** The vault was opened on this page just now, which proves who is holding the phone. */
    private var unlocked = false
    private var problem by mutableStateOf<String?>(null)
    private var busy by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        keepPrivate()
        Hub.init(this)
        Hub.lockIfIdle()
        unlocked = Hub.state.value.phase != Phase.Open
        // A closed page is a no, unless something better is set
        refuse(null)
        setContent { EscaleTheme { Content() } }
    }

    @Composable
    private fun Content() {
        val state by Hub.state.collectAsStateWithLifecycle()
        val vault = state.vault
        val wrong = problem
        when {
            wrong != null -> AlertDialog(::finish, confirmButton = { TextButton(::finish) { Text("Close") } }, title = { Text("The passkey was not used") }, text = { Text(wrong) })
            state.phase == Phase.LoggedOut -> LaunchedEffect(Unit) { finish() }
            vault == null -> Surface(Modifier.fillMaxSize()) { UnlockPage(state) }
            else -> when (intent.action) {
                UNLOCK -> LaunchedEffect(Unit) { listAgain() }
                GET -> Get(vault)
                CREATE -> Create(vault)
                else -> LaunchedEffect(Unit) { finish() }
            }
        }
    }

    private fun listAgain() {
        val request = PendingIntentHandler.retrieveBeginGetCredentialRequest(intent) ?: return finish()
        val out = Intent()
        PendingIntentHandler.setBeginGetCredentialResponse(out, PasskeyService.offers(this, request))
        done(out)
    }

    // ---- Using one ----

    @Composable
    private fun Get(vault: Vault) {
        val item = remember { intent.getStringExtra(ITEM)?.let(vault::get) }
        val request = remember { PendingIntentHandler.retrieveProviderGetCredentialRequest(intent) }
        val option = remember { request?.credentialOptions?.filterIsInstance<GetPublicKeyCredentialOption>()?.firstOrNull() }
        if (item == null || request == null || option == null) return LaunchedEffect(Unit) { finish() }
        Asked(item, true, ::finish) {
            run {
                val asked = WebAuthn.Get(option.requestJson)
                val id = intent.getByteArrayExtra(PASSKEY)
                var passkey = vault.passkeys(item).firstOrNull { it.id.contentEquals(id) && asked.accepts(it) } ?: throw PasskeyException(PasskeyException.Kind.NotAllowed, "This passkey is not in the vault any more")
                val origin = origin(asked.rpId, request.callingAppInfo)
                val verified = verified(asked.verification, item, "Log in to ${asked.rpId}") ?: return@run finish()
                // One that counts its uses has to count on, on every device
                if (passkey.counter > 0) {
                    passkey = passkey.used()
                    Hub.save(vault.draft(item), item, passkey)
                }
                val app = request.callingAppInfo.packageName.takeIf { !origin.startsWith("https://") }
                val answer = withContext(Dispatchers.Default) { WebAuthn.answer(asked, passkey, origin, app, verified, option.clientDataHash) }
                val out = Intent()
                PendingIntentHandler.setGetCredentialResponse(out, GetCredentialResponse(PublicKeyCredential(answer)))
                done(out)
            }
        }
    }

    // ---- Making one ----

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Create(vault: Vault) {
        val request = remember { PendingIntentHandler.retrieveProviderCreateCredentialRequest(intent) }
        val call = request?.callingRequest as? CreatePublicKeyCredentialRequest ?: return LaunchedEffect(Unit) { finish() }
        val asked = remember { runCatching { WebAuthn.Create(call.requestJson) }.getOrNull() } ?: return LaunchedEffect(Unit) { finish() }
        val site = "https://${asked.rpId}"
        // Bitwarden's apps show one passkey to a login, so a login that has one is left alone
        val logins = remember {
            vault.items.filter { i -> i.kind == Kind.Login && i.editable && !i.deleted && !i.archived && i.passkeys == 0 && i.addresses.any { Hub.sites.matches(it.uri, it.match, site) } }
                .sortedByDescending { it.user.equals(asked.userName, true) }
        }
        var chosen by remember { mutableStateOf<Item?>(null) }

        fun make(item: Item?) = run {
            if (PasskeyService.usable(vault) { p -> p.rpId.equals(asked.rpId, true) && asked.excluded.any { it.contentEquals(p.id) } }.isNotEmpty())
                throw PasskeyException(PasskeyException.Kind.InvalidState, "The vault already has a passkey for this account")
            if (!asked.supported) throw PasskeyException(PasskeyException.Kind.NotSupported, "The site wants a kind of passkey that Coffret cannot make")
            val origin = origin(asked.rpId, request.callingAppInfo)
            val verified = verified(asked.verification, item, "Make a passkey for ${asked.rpId}") ?: return@run
            val passkey = asked.passkey()
            val draft = if (item != null) vault.draft(item).run { if (values["username"].isNullOrEmpty()) copy(values = values + ("username" to asked.userName)) else this }
            else Draft(Kind.Login, asked.rpName.ifEmpty { asked.rpId }, mapOf("username" to asked.userName), listOf(Address(site)))
            Hub.save(draft, item, passkey)
            val app = request.callingAppInfo.packageName.takeIf { !origin.startsWith("https://") }
            val out = Intent()
            PendingIntentHandler.setCreateCredentialResponse(out, CreatePublicKeyCredentialResponse(WebAuthn.answer(asked, passkey, origin, app, verified)))
            done(out)
        }

        Scaffold(containerColor = ScreenColor, topBar = { TopAppBar({ Text("New passkey", maxLines = 1) }, colors = barColors(), navigationIcon = { SymButton(R.drawable.sym_close, "Close", onClick = ::finish) }) }) { padding ->
            Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())) {
                Text("For ${asked.userName.ifEmpty { asked.displayName }} at ${asked.rpId}", Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (busy) CircularProgressIndicator(Modifier.padding(24.dp)) else {
                    Section { Line("Save as a new login", asked.rpName.ifEmpty { asked.rpId }, R.drawable.sym_add, onClick = { make(null) }) }
                    if (logins.isNotEmpty()) Section("Or add it to") { for (i in logins) ItemRow(i, { if (i.guarded) chosen = i else make(i) }) }
                }
            }
        }
        chosen?.let { item -> AskPassword({ chosen = null }) { unlocked = true; make(item) } }
    }

    // ---- Both ----

    private fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        lifecycleScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                refuse(e)
                problem = Hub.reason(e)
            }
            busy = false
        }
    }

    /**
     * Who asks, in the words that the site will check. A browser on the list tells its page's address. Any other
     * app only speaks for the sites whose own `assetlinks.json` names it.
     */
    private suspend fun origin(rpId: String, caller: CallingAppInfo): String {
        val browsers = resources.openRawResource(R.raw.browsers).bufferedReader().use { it.readText() }
        val page = try {
            caller.getOrigin(browsers)
        } catch (_: IllegalStateException) {
            throw PasskeyException(PasskeyException.Kind.Security, "Coffret does not know the browser ${caller.packageName}, so it cannot trust which site it shows")
        }
        if (page != null) {
            WebAuthn.checkSite(rpId, page, Hub.sites)
            return page.trimEnd('/')
        }
        val signing = caller.signingInfoCompat
        val certificates = (if (signing.hasMultipleSigners) signing.apkContentsSigners else signing.signingCertificateHistory).map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()) }
        val links = Hub.assetLinks(rpId)
        val names = certificates.map { c -> c.joinToString(":") { "%02X".format(it) } }.toSet()
        if (links == null || !runCatching { WebAuthn.linked(links, caller.packageName, names) }.getOrDefault(false))
            throw PasskeyException(PasskeyException.Kind.Security, "$rpId does not name ${caller.packageName} as one of its apps")
        // The newest certificate is the one that signs now
        return "android:apk-key-hash:" + Passkey.b64(certificates.last())
    }

    /** Whether it is surely the owner who asks. Null when the question was turned down. */
    private suspend fun verified(wanted: String, item: Item?, title: String): Boolean? {
        if (unlocked || item?.guarded == true) return true
        if (wanted == "discouraged") return false
        return when (Fingerprint.confirm(this, title)) {
            true -> true
            false -> null
            null -> if (wanted == "required") throw PasskeyException(PasskeyException.Kind.NotAllowed, "The site wants to be sure it is you: give the phone a screen lock first") else false
        }
    }

    private fun refuse(e: Exception?) {
        val failure: DomError = when ((e as? PasskeyException)?.kind) {
            PasskeyException.Kind.InvalidState -> InvalidStateError()
            PasskeyException.Kind.NotSupported -> NotSupportedError()
            PasskeyException.Kind.Security -> SecurityError()
            else -> NotAllowedError()
        }
        val out = Intent()
        when (intent.action) {
            CREATE -> PendingIntentHandler.setCreateCredentialException(out, if (e == null) CreateCredentialCancellationException() else CreatePublicKeyCredentialDomException(failure, e.message))
            GET -> PendingIntentHandler.setGetCredentialException(out, if (e == null) GetCredentialCancellationException() else GetPublicKeyCredentialDomException(failure, e.message))
            else -> return
        }
        setResult(RESULT_OK, out)
    }

    private fun done(out: Intent) {
        Hub.touch()
        setResult(RESULT_OK, out)
        finish()
    }

    override fun onUserInteraction() = Hub.touch()

    override fun onStop() {
        super.onStop()
        // The phone's own question for a PIN covers this page
        if (busy && !isFinishing) return
        Hub.left()
        if (!isFinishing) finish()
    }

    companion object {
        const val UNLOCK = "unlock"
        const val GET = "get"
        const val CREATE = "create"
        const val ITEM = "item"
        const val PASSKEY = "passkey"
    }
}
