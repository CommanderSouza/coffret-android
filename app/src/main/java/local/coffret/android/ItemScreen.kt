package local.coffret.android

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import local.coffret.core.Item
import local.coffret.core.Kind
import local.coffret.core.Otp
import local.coffret.core.Sites
import local.coffret.core.Vault

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ItemScreen(vault: Vault, id: String) {
    val nav = LocalNav.current
    val item = vault[id]
    if (item == null) { // deleted here or on another device
        LaunchedEffect(Unit) { nav.back() }
        return
    }
    val contents = remember(item) { runCatching { vault.open(item) }.getOrNull() }
    val passkeys = remember(item) { vault.passkeys(item) }
    var allowed by remember(id) { mutableStateOf(!item.guarded) }
    var asking by remember { mutableStateOf<(() -> Unit)?>(null) }
    var deleting by remember { mutableStateOf(false) }

    /** Runs [action] once the master password was given, if this item asks for it. */
    fun guarded(action: () -> Unit) {
        if (allowed) action() else asking = action
    }

    Scaffold(
        containerColor = ScreenColor,
        topBar = {
            TopAppBar(
                { Text(item.name ?: "Cannot be read", maxLines = 1) }, colors = barColors(),
                navigationIcon = { SymButton(R.drawable.sym_arrow_back, "Back") { nav.back() } },
                actions = {
                    if (item.deleted) {
                        if (item.editable) SymButton(R.drawable.sym_restore_from_trash, "Restore") { nav.run("Restored") { Hub.restore(item) } }
                        if (item.editable) SymButton(R.drawable.sym_delete_forever, "Delete forever") { deleting = true }
                    } else {
                        SymButton(if (item.favorite) R.drawable.sym_star_fill1 else R.drawable.sym_star, if (item.favorite) "Remove from favorites" else "Add to favorites", tint = MaterialTheme.colorScheme.primary) { nav.run { Hub.favorite(item, !item.favorite) } }
                        if (item.editable && contents != null) SymButton(R.drawable.sym_edit, "Edit") { guarded { nav.go(Screen.Edit(vault.draft(item), item)) } }
                        if (item.editable) More { deleting = true }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(nav.snack) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())) {
            if (contents == null) {
                Text("Coffret could not decrypt this item. It is unchanged on the server.", Modifier.padding(24.dp))
                return@Column
            }
            val specs = item.kind?.specs.orEmpty().filter { contents.values[it.key]?.isNotEmpty() == true }
            if (specs.isNotEmpty() || item.passkeys > 0) Section {
                for (s in specs) {
                    val value = contents.values.getValue(s.key)
                    if (s.key == "totp") Code(item, value, ::guarded) else Value(s.label, value, s.secret, item.seesSecrets, ::guarded)
                }
                for (p in passkeys) Line("Passkey", listOf(p.userName, p.rpId).filter { it.isNotEmpty() }.joinToString(" · "), R.drawable.sym_passkey)
                if (passkeys.size < item.passkeys) Line("Passkey", "Kept, but of a kind that Coffret cannot use", R.drawable.sym_passkey)
            }
            if (item.addresses.isNotEmpty()) Section(if (item.addresses.size == 1) "Website" else "Websites") { for (a in item.addresses) WebAddress(a.uri) }
            if (contents.fields.isNotEmpty()) Section("Fields") {
                for (f in contents.fields) when (f.type) {
                    2 -> Line(f.name, if (f.value == "true") "Yes" else "No")
                    3 -> Line(f.name, "Linked to another value")
                    else -> Value(f.name, f.value, f.type == 1, item.seesSecrets, ::guarded)
                }
            }
            if (contents.notes.isNotEmpty()) Section("Notes") { Value(null, contents.notes, item.guarded, true, ::guarded) }
            Attachments(item, contents.attachments, ::guarded)
            if (contents.history.isNotEmpty()) Section("Earlier passwords") { for ((password, day) in contents.history) Value("Until $day", password, true, item.seesSecrets, ::guarded) }
            val about = listOfNotNull(
                vault.folders.find { it.id == item.folderId }?.let { "In ${it.name}" }, "Shared by an organization".takeIf { item.shared }, "Archived".takeIf { item.archived },
                "Changed ${item.changed}", "Added ${item.added}",
            )
            Text(about.joinToString("\n"), Modifier.padding(horizontal = 24.dp, vertical = 12.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    asking?.let { action -> AskPassword({ asking = null }) { allowed = true; action() } }
    if (deleting) {
        if (item.deleted) Confirm("Delete forever?", "${item.name} cannot be brought back.", "Delete", { deleting = false }) { nav.run("Deleted") { Hub.delete(item); nav.back() } }
        else Confirm("Move to the trash?", "The server empties it of old items by itself.", "Move", { deleting = false }) { nav.run("Moved to the trash") { Hub.trash(item); nav.back() } }
    }
}

@Composable
private fun More(onDelete: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        SymButton(R.drawable.sym_more_vert, "More") { open = true }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text("Move to the trash") }, { open = false; onDelete() }, leadingIcon = { Sym(R.drawable.sym_delete) })
        }
    }
}

/** A value that a tap copies. A [secret] one is hidden until asked for. */
@Composable
private fun Value(label: String?, value: String, secret: Boolean, visible: Boolean, guarded: (() -> Unit) -> Unit) {
    val context = LocalContext.current
    val nav = LocalNav.current
    var shown by remember(value) { mutableStateOf(false) }
    fun copy() {
        Clip.copy(context, value)
        nav.say("Copied for 30 seconds")
    }
    Row(
        Modifier.fillMaxWidth().clickable(visible || !secret, onClickLabel = "Copy") {
            if (secret) guarded(::copy) else copy()
        }.heightIn(min = 60.dp).padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            if (label != null) Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!secret || shown) Text(value, style = if (secret) LocalMono else MaterialTheme.typography.bodyLarge) else Text("••••••••", style = LocalMono)
        }
        if (secret && visible) SymButton(if (shown) R.drawable.sym_visibility_off else R.drawable.sym_visibility, if (shown) "Hide" else "Show") { if (shown) shown = false else guarded { shown = true } }
    }
}

/** The one-time code with the time it has left. */
@Composable
private fun Code(item: Item, secret: String, guarded: (() -> Unit) -> Unit) {
    val context = LocalContext.current
    val nav = LocalNav.current
    val otp = remember(secret) { Otp.of(secret) } ?: return Line("One-time code", "Its secret cannot be read", R.drawable.sym_timer)
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var shown by remember { mutableStateOf(!item.guarded) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1000 - now % 1000)
        }
    }
    val code = otp.code(now / 1000)
    val left = otp.secondsLeft(now / 1000)
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = "Copy") { guarded { shown = true; Clip.copy(context, otp.code(System.currentTimeMillis() / 1000)); nav.say("Copied for 30 seconds") } }
            .heightIn(min = 60.dp).padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("One-time code", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(if (!shown) "••• •••" else if (code.length == 6) code.take(3) + " " + code.drop(3) else code, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary)
        }
        if (shown) Box(contentAlignment = Alignment.Center) {
            CircularProgressIndicator({ left / otp.period.toFloat() }, Modifier.size(36.dp), color = if (left <= 5) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary, strokeWidth = 3.dp)
            Text("$left", style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun WebAddress(uri: String) {
    val context = LocalContext.current
    val nav = LocalNav.current
    // Only web pages open: a vault item must not be able to start anything else
    val web = Sites.hostOf(uri)?.let { if ("://" in uri) uri else "https://$uri" }
    Line(uri, onClick = { Clip.copy(context, uri); nav.say("Copied for 30 seconds") }) {
        if (web != null) SymButton(R.drawable.sym_open_in_new, "Open") {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(web)).addCategory(Intent.CATEGORY_BROWSABLE))
            } catch (_: ActivityNotFoundException) {
                nav.say("No browser found")
            }
        }
    }
}
