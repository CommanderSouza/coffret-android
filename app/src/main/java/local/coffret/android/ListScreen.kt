package local.coffret.android

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import local.coffret.core.Draft
import local.coffret.core.Item
import local.coffret.core.Kind
import local.coffret.core.Vault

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
    val list = rememberLazyListState()
    var generating by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf<Item?>(null) }
    val shown = remember(vault, filter.value, query.value) {
        val words = query.value.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        vault.items.filter { filter.value.keeps(it) && it.has(words) }
    }
    LaunchedEffect(filter.value, query.value) { list.scrollToItem(0) }
    BackHandler(nav.stack.isEmpty() && (query.value.isNotEmpty() || filter.value != Filter.All)) {
        when {
            query.value.isNotEmpty() -> query.value = ""
            else -> filter.value = Filter.All
        }
    }

    fun copyPassword(item: Item) = nav.run("Password copied for 30 seconds") { Clip.copy(context, vault.password(item).orEmpty()) }

    Scaffold(
        containerColor = ScreenColor,
        topBar = {
            SearchBar(query.value, { query.value = it }, vault, filter.value, { filter.value = it }) { action ->
                when (action) {
                    Generate -> generating = true
                    is Screen -> nav.go(action)
                }
            }
        },
        floatingActionButton = { if (filter.value != Filter.Trash) AddButton(filter.value) },
        snackbarHost = { SnackbarHost(nav.snack) },
    ) { padding ->
        PullToRefreshBox(state.syncing, Hub::sync, Modifier.padding(top = padding.calculateTopPadding()).fillMaxSize()) {
            LazyColumn(
                Modifier.fillMaxSize(), list, PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = padding.calculateBottomPadding() + 88.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (state.loggedOut) item { Notice(R.drawable.sym_sync_problem, "The server ended the session. Tap to log in again.") { nav.go(Screen.Login) } }
                else if (state.problem != null) item { Notice(R.drawable.sym_sync_problem, "Not synced: ${state.problem}", Hub::sync) }
                itemsIndexed(shown, { _, it -> it.id }) { i, item ->
                    // One Escale group: rows on surfaceBright, the group's ends rounded.
                    Box(Modifier.clip(groupShape(i, shown.size)).background(MaterialTheme.colorScheme.surfaceBright)) {
                        ItemRow(item, { nav.go(Screen.Show(item.id)) }) {
                            if (item.kind == Kind.Login && item.seesSecrets && !item.deleted) SymButton(R.drawable.sym_key, "Copy the password of ${item.name}", tint = MaterialTheme.colorScheme.onSurfaceVariant) {
                                if (item.guarded) asking = item else copyPassword(item)
                            }
                        }
                    }
                }
                if (shown.isEmpty()) item {
                    Column(Modifier.fillMaxWidth().padding(top = 96.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Sym(if (query.value.isNotBlank()) R.drawable.sym_search else filterIcon(filter.value), null, Modifier.size(64.dp), MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            if (query.value.isNotBlank()) "Nothing found" else if (filter.value == Filter.Trash) "The trash is empty" else "Nothing here yet",
                            Modifier.padding(top = 24.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
    if (generating) GeneratorSheet({ generating = false })
    asking?.let { item -> AskPassword({ asking = null }) { copyPassword(item) } }
}

/**
 * Escale's search field in the top bar, with the height and spacing of Carnet's note filter. What it
 * searches (all items, a kind, a folder, the trash) is a chip inside it; the rare actions are in its
 * ⋮ menu. No drawer.
 */
@Composable
private fun SearchBar(query: String, onQuery: (String) -> Unit, vault: Vault, filter: Filter, onFilter: (Filter) -> Unit, onAction: (Any) -> Unit) = Surface(
    Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp).height(48.dp),
    shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Sym(R.drawable.sym_search, null, Modifier.padding(horizontal = 12.dp), MaterialTheme.colorScheme.onSurfaceVariant)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            val style = MaterialTheme.typography.bodyLarge
            val title = titleOf(filter, vault)
            if (query.isEmpty()) Text(if (title == ALL) "Search" else "Search in $title", style = style, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            BasicTextField(
                query, onQuery, Modifier.fillMaxWidth(), singleLine = true, textStyle = style.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            )
        }
        if (query.isNotEmpty()) SymButton(R.drawable.sym_close, "Clear") { onQuery("") }
        FilterChooser(vault, filter, onFilter)
        Overflow(onAction)
    }
}

/** The chip inside the search field: what the list shows, with the count of each choice. */
@Composable
private fun FilterChooser(vault: Vault, current: Filter, onPick: (Filter) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Surface({ open = true }, Modifier.height(36.dp), shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.secondaryContainer) {
            Row(Modifier.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Sym(filterIcon(current), null, Modifier.size(18.dp))
                if (current != Filter.All) Text(titleOf(current, vault), Modifier.padding(start = 6.dp).widthIn(max = 96.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Sym(R.drawable.sym_expand_more, "Show", Modifier.size(18.dp))
            }
        }
        DropdownMenu(open, { open = false }, shape = MaterialTheme.shapes.medium) {
            @Composable
            fun entry(filter: Filter) = DropdownMenuItem(
                { Text(titleOf(filter, vault), maxLines = 1, fontWeight = if (filter == current) FontWeight.SemiBold else null) },
                { open = false; onPick(filter) },
                leadingIcon = { Sym(filterIcon(filter), null, tint = if (filter == current) MaterialTheme.colorScheme.primary else LocalContentColor.current) },
                trailingIcon = { Text(vault.items.count(filter::keeps).toString(), style = MaterialTheme.typography.labelLarge) },
            )
            entry(Filter.All)
            entry(Filter.Favorites)
            for (kind in Kind.entries) if (vault.items.any { it.kind == kind }) entry(Filter.Of(kind))
            HorizontalDivider()
            for (folder in vault.folders) entry(Filter.In(folder.id))
            if (vault.folders.isNotEmpty()) entry(Filter.In(null))
            if (vault.items.any(Filter.Archive::keeps)) entry(Filter.Archive)
            entry(Filter.Trash)
        }
    }
}

private fun filterIcon(filter: Filter) = when (filter) {
    Filter.All -> R.drawable.sym_inventory_2
    Filter.Favorites -> R.drawable.sym_star
    is Filter.Of -> filter.kind.icon
    is Filter.In -> if (filter.id == null) R.drawable.sym_folder_off else R.drawable.sym_folder
    Filter.Archive -> R.drawable.sym_archive
    Filter.Trash -> R.drawable.sym_delete
}

/** Lock, then the ⋮ menu: the generator, folders and settings. */
@Composable
private fun Overflow(onAction: (Any) -> Unit) {
    var open by remember { mutableStateOf(false) }
    SymButton(R.drawable.sym_lock, "Lock", onClick = Hub::lock)
    Box(Modifier.padding(end = 4.dp)) {
        SymButton(R.drawable.sym_more_vert, "More") { open = true }
        DropdownMenu(open, { open = false }, shape = MaterialTheme.shapes.medium) {
            DropdownMenuItem({ Text("Generator") }, { open = false; onAction(Generate) }, leadingIcon = { Sym(R.drawable.sym_casino) })
            DropdownMenuItem({ Text("Edit folders") }, { open = false; onAction(Screen.Folders) }, leadingIcon = { Sym(R.drawable.sym_create_new_folder) })
            DropdownMenuItem({ Text("Settings") }, { open = false; onAction(Screen.Settings) }, leadingIcon = { Sym(R.drawable.sym_settings) })
        }
    }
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
    Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(MaterialTheme.shapes.medium).clickable(onClick = onClick), MaterialTheme.shapes.medium, MaterialTheme.colorScheme.errorContainer,
) {
    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Sym(icon)
        Text(text, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyMedium)
    }
}
