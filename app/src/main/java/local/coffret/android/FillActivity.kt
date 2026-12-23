package local.coffret.android

import android.app.assist.AssistStructure
import android.content.Intent
import android.os.Bundle
import android.view.autofill.AutofillManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import local.coffret.core.Address
import local.coffret.core.Item
import local.coffret.core.Kind
import local.coffret.core.Role
import local.coffret.core.Vault
import local.escale.theme.EscaleTheme

/**
 * Comes up when a suggestion is chosen: unlocks, asks for the master password when the item wants it, or lets
 * an item be searched for, and hands the values to Android for the form.
 */
class FillActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        keepPrivate()
        Hub.init(this)
        Hub.lockIfIdle()
        val form = intent.getParcelableExtra(AutofillManager.EXTRA_ASSIST_STRUCTURE, AssistStructure::class.java)?.let(Form::of) ?: return finish()
        setContent { EscaleTheme { Fill(form, intent.getStringExtra(ITEM), ::finish, ::fill) } }
    }

    private fun fill(form: Form, item: Item) {
        val data = FillService.dataset(form, item) ?: return finish()
        if (Hub.settings.copyCode && form.fields.none { it.role == Role.Code }) {
            Hub.state.value.vault?.otp(item)?.let { Clip.copy(this, it.code(System.currentTimeMillis() / 1000)) }
        }
        Hub.touch()
        setResult(RESULT_OK, Intent().putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, data))
        finish()
    }

    override fun onUserInteraction() = Hub.touch()

    override fun onStop() {
        super.onStop()
        Hub.left()
        // A search left open would fill a form that is long gone
        if (!isFinishing) finish()
    }

    companion object {
        /** The id of the chosen item; without it, one is searched for. */
        const val ITEM = "item"
    }
}

@Composable
private fun Fill(form: Form, id: String?, onCancel: () -> Unit, onFill: (Form, Item) -> Unit) {
    val state by Hub.state.collectAsStateWithLifecycle()
    val vault = state.vault
    val unlocking = remember { vault == null }
    val item = id?.let { vault?.get(it) }
    when {
        vault == null -> Surface(Modifier.fillMaxSize()) { UnlockPage(state) }
        item != null -> Asked(item, true, onCancel) { onFill(form, item) }
        else -> {
            val matches = remember { FillService.itemsFor(vault.items, form) }
            // Opened to unlock: with a single login for this place there is nothing left to choose
            if (unlocking && matches.size == 1 && !form.pays) Asked(matches.single(), true, onCancel) { onFill(form, matches.single()) } else Pick(vault, form, matches, onFill)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Pick(vault: Vault, form: Form, matches: List<Item>, onFill: (Form, Item) -> Unit) {
    val place = form.target.substringAfter("://")
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var asking by remember { mutableStateOf<Item?>(null) }
    var other by remember { mutableStateOf<Item?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }

    fun fill(item: Item) {
        if (item.guarded) asking = item else onFill(form, item)
    }

    val shown = if (query.isBlank()) matches else query.trim().split(Regex("\\s+")).let { words ->
        vault.items.filter { FillService.usable(it, if (form.pays) Kind.Card else Kind.Login) && it.has(words) }
    }
    val activity = androidx.activity.compose.LocalActivity.current
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Scaffold(containerColor = ScreenColor, topBar = { TopAppBar({ Text("Fill in $place", maxLines = 1) }, colors = barColors(), navigationIcon = { SymButton(R.drawable.sym_close, "Close") { activity?.finish() } }) }) { padding ->
        Column(Modifier.padding(padding)) {
            Entry(query, { query = it }, "Search", Modifier.padding(horizontal = 16.dp, vertical = 8.dp).focusRequester(focus))
            if (shown.isEmpty()) Text(if (query.isBlank() && form.pays) "The vault has no cards" else if (query.isBlank()) "No login is saved for this place. Search for one, and check that you trust the place before you fill it." else "Nothing found", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(Modifier.fillMaxWidth()) { items(shown, { it.id }) { item -> ItemRow(item, { if (item in matches) fill(item) else other = item }) } }
        }
    }
    asking?.let { item -> AskPassword({ asking = null }) { onFill(form, item) } }
    other?.let { item ->
        AlertDialog(
            { other = null },
            title = { Text("Fill ${item.name} in $place?") },
            text = { Text(problem ?: "It is not saved for this place. If a message or a link brought you here, someone may be after this password.") },
            confirmButton = {
                Column {
                    if (item.editable && !item.guarded) TextButton({
                        scope.launch {
                            try {
                                Hub.save(vault.draft(item).run { copy(addresses = addresses + Address(form.target)) }, item)
                                other = null
                                onFill(form, item)
                            } catch (e: Exception) {
                                problem = "Not saved: ${Hub.reason(e)}"
                            }
                        }
                    }) { Text("Fill and remember") }
                    TextButton({ other = null; fill(item) }) { Text("Fill once") }
                    TextButton({ other = null }) { Text("Cancel") }
                }
            },
        )
    }
}
