package local.coffret.android

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import local.coffret.core.Draft
import local.coffret.core.Item
import local.coffret.core.Kind
import local.coffret.core.Vault
import local.escale.theme.rounded

sealed interface Filter {
    data object All : Filter
    data object Favorites : Filter
    data class Of(val kind: Kind) : Filter
    /** A null [id] holds what is in no folder. */
    data class In(val id: String?) : Filter
    data object Archive : Filter
    data object Trash : Filter

    fun keeps(item: Item) = when (this) {
        Trash -> item.deleted
        Archive -> item.archived && !item.deleted
        else -> !item.deleted && !item.archived && when (this) {
            Favorites -> item.favorite
            is Of -> item.kind == kind
            is In -> item.folderId == id
            else -> true
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ListScreen(state: State, vault: Vault, filter: MutableState<Filter>, query: MutableState<String>) {
    val nav = LocalNav.current
    val context = LocalContext.current
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    var generating by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf<Item?>(null) }
    val shown = remember(vault, filter.value, query.value) {
        val words = query.value.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        vault.items.filter { filter.value.keeps(it) && it.has(words) }
    }
    LaunchedEffect(filter.value, query.value) { list.scrollToItem(0) }
    BackHandler(nav.stack.isEmpty() && (drawer.isOpen || query.value.isNotEmpty() || filter.value != Filter.All)) {
        when {
            drawer.isOpen -> scope.launch { drawer.close() }
            query.value.isNotEmpty() -> query.value = ""
            else -> filter.value = Filter.All
        }
    }

    fun copyPassword(item: Item) = nav.run("Password copied for 30 seconds") { Clip.copy(context, vault.password(item).orEmpty()) }

    ModalNavigationDrawer(
        drawerState = drawer, gesturesEnabled = nav.stack.isEmpty(),
        drawerContent = {
            Drawer(vault, filter.value) { action ->
                scope.launch { drawer.close() }
                when (action) {
                    is Filter -> filter.value = action
                    Generate -> generating = true
                    is Screen -> nav.go(action)
                }
            }
        },
    ) {
        Scaffold(
            topBar = {
                SearchBar(query.value, { query.value = it }, titleOf(filter.value, vault), onMenu = { scope.launch { drawer.open() } })
            },
            floatingActionButton = { if (filter.value != Filter.Trash) AddButton(filter.value) },
            snackbarHost = { SnackbarHost(nav.snack) },
        ) { padding ->
            PullToRefreshBox(state.syncing, Hub::sync, Modifier.padding(top = padding.calculateTopPadding()).fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(bottom = padding.calculateBottomPadding() + 88.dp)) {
                    if (state.loggedOut) item { Notice(R.drawable.sym_sync_problem, "The server ended the session. Tap to log in again.") { nav.go(Screen.Login) } }
                    else if (state.problem != null) item { Notice(R.drawable.sym_sync_problem, "Not synced: ${state.problem}", Hub::sync) }
                    items(shown, { it.id }) { item ->
                        ItemRow(item, { nav.go(Screen.Show(item.id)) }) {
                            if (item.kind == Kind.Login && item.seesSecrets && !item.deleted) SymButton(R.drawable.sym_key, "Copy the password of ${item.name}", tint = MaterialTheme.colorScheme.onSurfaceVariant) {
                                if (item.guarded) asking = item else copyPassword(item)
                            }
                        }
                    }
                    if (shown.isEmpty()) item {
                        Text(
                            if (query.value.isNotBlank()) "Nothing found" else if (filter.value == Filter.Trash) "The trash is empty" else "Nothing here yet",
                            Modifier.fillMaxWidth().padding(48.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
    if (generating) GeneratorSheet({ generating = false })
    asking?.let { item -> AskPassword({ asking = null }) { copyPassword(item) } }
}

@Composable
private fun SearchBar(query: String, onQuery: (String) -> Unit, title: String, onMenu: () -> Unit) = Row(
    Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
) {
    TextField(
        query, onQuery, Modifier.weight(1f), singleLine = true, shape = rounded(28.dp),
        placeholder = { Text(if (title == ALL) "Search" else "Search in $title", maxLines = 1) },
        leadingIcon = { SymButton(R.drawable.sym_menu, "Menu", onClick = onMenu) },
        trailingIcon = { if (query.isEmpty()) SymButton(R.drawable.sym_lock, "Lock", onClick = Hub::lock) else SymButton(R.drawable.sym_close, "Clear") { onQuery("") } },
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

private const val ALL = "All items"

private fun titleOf(filter: Filter, vault: Vault) = when (filter) {
    Filter.All -> ALL
    Filter.Favorites -> "Favorites"
    is Filter.Of -> filter.kind.plural
    is Filter.In -> vault.folders.find { it.id == filter.id }?.name ?: "No folder"
    Filter.Archive -> "Archive"
    Filter.Trash -> "Trash"
}

private object Generate

@Composable
private fun Drawer(vault: Vault, current: Filter, onPick: (Any) -> Unit) = ModalDrawerSheet {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        @Composable
        fun entry(filter: Filter, @DrawableRes icon: Int) = NavigationDrawerItem(
            { Text(titleOf(filter, vault), maxLines = 1) }, filter == current, { onPick(filter) }, icon = { Sym(icon) },
            badge = { Text(vault.items.count(filter::keeps).toString()) },
        )

        @Composable
        fun line() = HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        entry(Filter.All, R.drawable.sym_inventory_2)
        entry(Filter.Favorites, R.drawable.sym_star)
        for (kind in Kind.entries) if (vault.items.any { it.kind == kind }) entry(Filter.Of(kind), kind.icon)
        line()
        for (folder in vault.folders) entry(Filter.In(folder.id), R.drawable.sym_folder)
        if (vault.folders.isNotEmpty()) entry(Filter.In(null), R.drawable.sym_folder_off)
        if (vault.items.any(Filter.Archive::keeps)) entry(Filter.Archive, R.drawable.sym_archive)
        entry(Filter.Trash, R.drawable.sym_delete)
        line()
        NavigationDrawerItem({ Text("Generator") }, false, { onPick(Generate) }, icon = { Sym(R.drawable.sym_casino) })
        NavigationDrawerItem({ Text("Edit folders") }, false, { onPick(Screen.Folders) }, icon = { Sym(R.drawable.sym_create_new_folder) })
        NavigationDrawerItem({ Text("Settings") }, false, { onPick(Screen.Settings) }, icon = { Sym(R.drawable.sym_settings) })
    }
}

@Composable
private fun AddButton(filter: Filter) {
    val nav = LocalNav.current
    var open by remember { mutableStateOf(false) }
    FloatingActionButton({ open = true }) {
        Sym(R.drawable.sym_add, "Add")
        DropdownMenu(open, { open = false }) {
            for (kind in Kind.entries) DropdownMenuItem({ Text(kind.label) }, {
                open = false
                nav.go(Screen.Edit(Draft(kind, folderId = (filter as? Filter.In)?.id, favorite = filter == Filter.Favorites, values = if (kind == Kind.SshKey) local.coffret.core.SshKeys.generate() else emptyMap()), null))
            }, leadingIcon = { Sym(kind.icon) })
        }
    }
}

@Composable
private fun Notice(@DrawableRes icon: Int, text: String, onClick: () -> Unit) = Surface(
    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clickable(onClick = onClick), rounded(16.dp), MaterialTheme.colorScheme.errorContainer,
) {
    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Sym(icon)
        Text(text, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyMedium)
    }
}
