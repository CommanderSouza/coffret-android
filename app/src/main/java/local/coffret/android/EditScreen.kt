package local.coffret.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import local.coffret.core.Address
import local.coffret.core.Custom
import local.coffret.core.Draft
import local.coffret.core.Input
import local.coffret.core.Kind
import local.coffret.core.SshKeys
import local.coffret.core.Vault

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditScreen(vault: Vault, screen: Screen.Edit) {
    val nav = LocalNav.current
    val item = screen.item
    val start = remember(screen) { if (item == null) screen.draft else vault[item.id]?.let(vault::draft) ?: screen.draft }
    var draft by remember(screen) { mutableStateOf(screen.draft) }
    var saving by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    /** Takes what the generator makes, while its sheet is open. */
    var generating by remember { mutableStateOf<((String) -> Unit)?>(null) }

    fun set(key: String, value: String) {
        draft = draft.copy(values = draft.values + (key to value))
    }

    fun leave() {
        if (saving) return
        if (draft == start || item == null && draft == screen.draft && draft.name.isEmpty()) nav.back() else leaving = true
    }

    fun save() {
        saving = true
        nav.run {
            try {
                // Over the copy the form was opened from, so the server can refuse when another device was faster
                val id = Hub.save(draft.copy(name = draft.name.trim()), item)
                nav.back()
                if (item == null) nav.go(Screen.Show(id))
                nav.say("Saved")
            } finally {
                saving = false
            }
        }
    }
    BackHandler { leave() }

    Scaffold(
        containerColor = ScreenColor,
        topBar = {
            TopAppBar(
                colors = barColors(),
                title = { Text(if (item == null) "New ${draft.kind.label.replaceFirstChar { if (draft.kind == Kind.SshKey) it else it.lowercaseChar() }}" else "Edit") },
                navigationIcon = { SymButton(R.drawable.sym_close, "Cancel") { leave() } },
                actions = {
                    if (saving) CircularProgressIndicator(Modifier.padding(end = 20.dp).size(24.dp), strokeWidth = 2.dp)
                    else SymButton(R.drawable.sym_check, "Save", draft.name.isNotBlank(), MaterialTheme.colorScheme.primary) { save() }
                },
            )
        },
        snackbarHost = { SnackbarHost(nav.snack) },
    ) { padding ->
        Column(
            Modifier.padding(padding).imePadding().fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Entry(draft.name, { draft = draft.copy(name = it) }, "Name")
            for (s in draft.kind.specs) {
                val value = draft.values[s.key].orEmpty()
                // A pair of keys is made whole: its three values have to fit each other
                if (draft.kind == Kind.SshKey) {
                    if (!s.secret) Line(s.label, value)
                } else Entry(
                    value, { set(s.key, it) }, s.label, secret = s.secret,
                    keyboard = when (s.input) {
                        Input.Email -> KeyboardType.Email
                        Input.Number -> KeyboardType.Number
                        Input.Phone -> KeyboardType.Phone
                        else -> KeyboardType.Text
                    },
                    end = { if (s.key == "password") SymButton(R.drawable.sym_casino, "Generate") { generating = { set(s.key, it) } } },
                )
            }
            if (draft.kind == Kind.SshKey && item == null) Action(R.drawable.sym_refresh, "Make another key") { draft = draft.copy(values = SshKeys.generate()) }
            if (draft.kind == Kind.Login) {
                draft.addresses.forEachIndexed { i, a ->
                    fun change(new: Address?) {
                        draft = draft.copy(addresses = draft.addresses.toMutableList().apply { if (new == null) removeAt(i) else set(i, new) })
                    }
                    Entry(a.uri, { change(a.copy(uri = it)) }, "Website", keyboard = KeyboardType.Uri, end = { Remove("Remove this website") { change(null) } })
                    Choice("Offer it", MATCHES.first { it.first == a.match }.second, MATCHES) { change(a.copy(match = it)) }
                }
                Action(R.drawable.sym_add, "Add a website") { draft = draft.copy(addresses = draft.addresses + Address("")) }
            }
            draft.fields.forEachIndexed { i, f ->
                fun change(new: Custom?) {
                    draft = draft.copy(fields = draft.fields.toMutableList().apply { if (new == null) removeAt(i) else set(i, new) })
                }
                Entry(f.name, { change(f.copy(name = it)) }, "Field name", end = { Remove("Remove this field") { change(null) } })
                when (f.type) {
                    2 -> SwitchLine(f.name.ifEmpty { "Yes or no" }, null, f.value == "true") { change(f.copy(value = "$it")) }
                    3 -> Line("Linked to another value")
                    else -> Entry(f.value, { change(f.copy(value = it)) }, f.name.ifEmpty { "Value" }, secret = f.type == 1)
                }
            }
            AddField { draft = draft.copy(fields = draft.fields + Custom("", if (it == 2) "false" else "", it)) }
            Entry(draft.notes, { draft = draft.copy(notes = it) }, "Notes", lines = 3)
            Choice("Folder", vault.folders.find { it.id == draft.folderId }?.name ?: "None", listOf(null to "None") + vault.folders.map { it.id to it.name }) { draft = draft.copy(folderId = it) }
            SwitchLine("Favorite", null, draft.favorite) { draft = draft.copy(favorite = it) }
            SwitchLine("Ask for the master password", "Before its secrets are shown, copied or filled", draft.guarded) { draft = draft.copy(guarded = it) }
        }
    }
    generating?.let { use -> GeneratorSheet({ generating = null }, use) }
    if (leaving) Confirm("Discard the changes?", "They have not been saved.", "Discard", { leaving = false }) { nav.back() }
}

private val MATCHES = listOf(
    null to "On the whole domain (default)", 0 to "On the whole domain", 1 to "On this host only", 2 to "Where the address starts like this",
    3 to "On this exact address", 4 to "Where it fits as a regular expression", 5 to "Never",
)

@Composable
private fun Remove(what: String, onClick: () -> Unit) = SymButton(R.drawable.sym_close, what, onClick = onClick)

@Composable
private fun Action(icon: Int, text: String, onClick: () -> Unit) = TextButton(onClick) {
    Sym(icon, null, Modifier.padding(end = 8.dp).size(20.dp))
    Text(text)
}

@Composable
private fun <T> Choice(title: String, value: String, options: List<Pair<T, String>>, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().clickable { open = true }) {
        Line(title, value)
        DropdownMenu(open, { open = false }) { for ((option, label) in options) DropdownMenuItem({ Text(label) }, { open = false; onPick(option) }) }
    }
}

@Composable
private fun AddField(onAdd: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Action(R.drawable.sym_add, "Add a field") { open = true }
        DropdownMenu(open, { open = false }) { listOf("Text", "Hidden", "Yes or no").forEachIndexed { type, label -> DropdownMenuItem({ Text(label) }, { open = false; onAdd(type) }) } }
    }
}
