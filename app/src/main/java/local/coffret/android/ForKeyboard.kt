package local.coffret.android

import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import local.coffret.core.Item
import local.coffret.core.Kind
import local.coffret.core.Vault
import local.escale.theme.EscaleTheme

/**
 * The Coffret key of Keyboard, for the fields autofill does not know: `pick`, with the app being typed in as arg,
 * answers with a way to open [PickActivity]. Keyboard is told nothing else, and is known by its signing certificate,
 * because a page that any app could open would let it take passwords by the clipboard.
 */
class ForKeyboard : ContentProvider() {
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val context = context ?: return null
        if (!isKeyboard(context, callingPackage)) throw SecurityException("Only Keyboard may ask")
        if (method != "pick") return null
        val identity = Binder.clearCallingIdentity()
        try {
            val page = Intent(context, PickActivity::class.java).setData(Uri.fromParts("androidapp", arg.orEmpty(), null))
            val open = PendingIntent.getActivity(context, 0, page, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_CANCEL_CURRENT)
            return Bundle().apply { putParcelable("open", open) }
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    /** [caller] comes from the system, which has checked that it belongs to the calling process. */
    private fun isKeyboard(context: Context, caller: String?): Boolean {
        val packages = context.packageManager
        val debug = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        return when (caller) {
            KEYBOARD -> packages.hasSigningCertificate(KEYBOARD, CERTIFICATE.hexToByteArray(), PackageManager.CERT_INPUT_SHA256)
            "$KEYBOARD.debug" -> debug && packages.checkSignatures(context.packageName, caller) == PackageManager.SIGNATURE_MATCH
            else -> false
        }
    }

    override fun onCreate() = true
    override fun getType(uri: Uri) = null
    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0

    private companion object {
        const val KEYBOARD = "local.keyboard.android"
        const val CERTIFICATE = "142e9d13e87775e3ea5aee6280c4afabd2a667468e739973a9a6b9c15f36969b"
    }
}

/** Finds a login and copies its password, user name or code; the keyboard then offers it for the field. */
class PickActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        keepPrivate()
        Hub.init(this)
        Hub.lockIfIdle()
        val app = intent.data?.schemeSpecificPart.orEmpty()
        setContent {
            EscaleTheme {
                val state by Hub.state.collectAsStateWithLifecycle()
                val vault = state.vault
                when {
                    state.phase == Phase.LoggedOut -> LaunchedEffect(Unit) {
                        Toast.makeText(this@PickActivity, "Log in to Coffret first", Toast.LENGTH_SHORT).show()
                        finish()
                    }
                    vault == null -> Surface(Modifier.fillMaxSize()) { UnlockPage(state) }
                    else -> Pick(vault, app, ::finish, ::copy)
                }
            }
        }
    }

    private fun copy(vault: Vault, item: Item, what: Int) {
        val value = ShareWithEscale.secret(vault, item, what)
        if (value != null) Clip.copy(this, value) else Toast.makeText(this, "Nothing to copy", Toast.LENGTH_SHORT).show()
        Hub.touch()
        finish()
    }

    override fun onUserInteraction() = Hub.touch()

    override fun onStop() {
        super.onStop()
        Hub.left()
        if (!isFinishing) finish()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Pick(vault: Vault, app: String, onClose: () -> Unit, onCopy: (Vault, Item, Int) -> Unit) {
    var query by remember { mutableStateOf("") }
    var asking by remember { mutableStateOf<Pair<Item, Int>?>(null) }
    val logins = remember(vault) { vault.items.filter { it.kind == Kind.Login && it.name != null && !it.deleted && !it.archived } }
    val shown = remember(query, logins) {
        if (query.isBlank()) logins.filter { i -> i.addresses.any { Hub.sites.matches(it.uri, it.match, "androidapp://$app") } }
        else query.trim().split(Regex("\\s+")).let { words -> logins.filter { it.has(words) } }
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    fun pick(item: Item, what: Int) {
        if (item.guarded && what != ShareWithEscale.USER) asking = item to what else onCopy(vault, item, what)
    }

    Scaffold(topBar = { TopAppBar({ Text("Copy a login", maxLines = 1) }, navigationIcon = { SymButton(R.drawable.sym_close, "Close", onClick = onClose) }) }) { padding ->
        Column(Modifier.padding(padding)) {
            Entry(query, { query = it }, "Search", Modifier.padding(horizontal = 16.dp, vertical = 8.dp).focusRequester(focus))
            if (shown.isEmpty()) Text(
                if (query.isBlank()) "A tap copies the password, and the buttons the user name or the code. The keyboard then offers it, for 30 seconds." else "Nothing found",
                Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            LazyColumn(Modifier.fillMaxWidth()) {
                items(shown, { it.id }) { item ->
                    val offers = remember(item) { ShareWithEscale.offers(vault, item) }
                    ItemRow(item, { pick(item, if (offers and ShareWithEscale.PASSWORD != 0) ShareWithEscale.PASSWORD else ShareWithEscale.USER) }) {
                        if (offers and ShareWithEscale.USER != 0) SymButton(R.drawable.sym_person, "Copy the user name") { pick(item, ShareWithEscale.USER) }
                        if (offers and ShareWithEscale.CODE != 0) SymButton(R.drawable.sym_history, "Copy the code") { pick(item, ShareWithEscale.CODE) }
                    }
                }
            }
        }
    }
    asking?.let { (item, what) -> AskPassword({ asking = null }) { onCopy(vault, item, what) } }
}
