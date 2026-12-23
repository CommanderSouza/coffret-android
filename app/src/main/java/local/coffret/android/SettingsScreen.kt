package local.coffret.android

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.credentials.CredentialManager
import android.net.Uri
import android.provider.Settings
import android.text.format.DateUtils
import android.view.autofill.AutofillManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import local.coffret.core.Folder
import local.coffret.core.Vault

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Page(title: String, actions: @Composable () -> Unit = {}, content: @Composable () -> Unit) {
    val nav = LocalNav.current
    Scaffold(
        containerColor = ScreenColor,
        topBar = { TopAppBar({ Text(title) }, colors = barColors(), navigationIcon = { SymButton(R.drawable.sym_arrow_back, "Back") { nav.back() } }, actions = { actions() }) },
        snackbarHost = { SnackbarHost(nav.snack) },
    ) { padding -> Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) { content() } }
}

@Composable
fun SettingsScreen(state: State) {
    val nav = LocalNav.current
    val activity = LocalActivity.current as Activity
    val settings = Hub.settings
    val autofill = remember { activity.getSystemService(AutofillManager::class.java) }
    var fills by remember { mutableStateOf(false) }
    var passkeys by remember { mutableStateOf(false) }
    var minutes by remember { mutableStateOf(settings.lockMinutes) }
    var choosing by remember { mutableStateOf(false) }
    var copyCode by remember { mutableStateOf(settings.copyCode) }
    var icons by remember { mutableStateOf(settings.icons) }
    var names by remember { mutableStateOf(settings.shareNames) }
    var leaving by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        fills = autofill?.hasEnabledAutofillServices() == true
        passkeys = activity.getSystemService(CredentialManager::class.java)?.isEnabledCredentialProviderService(ComponentName(activity, PasskeyService::class.java)) == true
        onPauseOrDispose {}
    }

    Page("Settings") {
        Section("Account") {
            Line(state.email, state.server, R.drawable.sym_person)
            val when_ = if (state.synced == 0L) "Never" else DateUtils.getRelativeTimeSpanString(state.synced, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
            Line("Sync now", if (state.syncing) "Syncing" else state.problem ?: "Last synced: $when_", R.drawable.sym_sync, !state.syncing, Hub::sync)
            Line("Log out", "Removes the vault from this phone", R.drawable.sym_logout, onClick = { leaving = true })
        }
        Section("Locking") {
            val can = remember { Fingerprint.available(activity) }
            SwitchLine("Unlock with the fingerprint", if (can) null else "Set one up in Android's settings first", state.fingerprint, R.drawable.sym_fingerprint, can) { on ->
                if (!on) Hub.forgetFingerprint() else nav.run { Fingerprint.ask(activity, "Unlock Coffret with the fingerprint", Store.Fingerprint.closing(), Hub::keepFingerprint) }
            }
            Box {
                Line("Lock", lockLabel(minutes), R.drawable.sym_timer, onClick = { choosing = true })
                DropdownMenu(choosing, { choosing = false }) {
                    for (m in listOf(0, 1, 5, 10, 30, 60)) DropdownMenuItem({ Text(lockLabel(m)) }, { choosing = false; minutes = m; settings.lockMinutes = m })
                }
            }
        }
        Section("Filling in other apps") {
            SwitchLine("Autofill", "Offer logins and cards in apps and websites", fills, R.drawable.sym_password) { on ->
                if (on) try {
                    activity.startActivity(Intent(Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE, Uri.parse("package:${activity.packageName}")))
                } catch (_: ActivityNotFoundException) {
                    nav.say("Choose Coffret in Android's settings, under Passwords")
                } else {
                    autofill?.disableAutofillServices()
                    fills = false
                }
            }
            SwitchLine("Passkeys", "Use and make them in apps and websites", passkeys, R.drawable.sym_passkey) {
                try {
                    activity.startActivity(Intent(Settings.ACTION_CREDENTIAL_PROVIDER, Uri.parse("package:${activity.packageName}")))
                } catch (_: ActivityNotFoundException) {
                    nav.say("Choose Coffret in Android's settings, under Passwords")
                }
            }
            SwitchLine("Copy the one-time code", "After a login that has one is filled", copyCode, R.drawable.sym_content_copy) { copyCode = it; settings.copyCode = it }
        }
        Section("Showing") {
            SwitchLine("Website icons", "Your server fetches them, and so learns which sites you have", icons, R.drawable.sym_language) { icons = it; settings.icons = it }
            SwitchLine("Names in Escale while locked", "Item names and their websites stay readable on this phone for the launcher's search. Never a user name or a password.", names, R.drawable.sym_search) {
                names = it
                settings.shareNames = it
                Hub.shareNames()
            }
        }
        val version = remember { activity.packageManager.getPackageInfo(activity.packageName, 0).versionName }
        Text("Coffret $version", Modifier.padding(24.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (leaving) Confirm("Log out?", "The vault stays on the server. To open it here again you need the master password and the connection.", "Log out", { leaving = false }, Hub::logout)
}

private fun lockLabel(minutes: Int) = when (minutes) {
    0 -> "When I leave Coffret"
    1 -> "After 1 minute without use"
    60 -> "After an hour without use"
    else -> "After $minutes minutes without use"
}

@Composable
fun FoldersScreen(vault: Vault) {
    val nav = LocalNav.current
    var naming by remember { mutableStateOf<Folder?>(null) }
    var deleting by remember { mutableStateOf<Folder?>(null) }
    Page("Folders", { SymButton(R.drawable.sym_create_new_folder, "New folder") { naming = Folder("", "") } }) {
        if (vault.folders.isEmpty()) Text("No folders yet", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        else Section {
            for (folder in vault.folders) Line(folder.name, "${vault.items.count { it.folderId == folder.id && !it.deleted }} items", R.drawable.sym_folder, onClick = { naming = folder }) {
                SymButton(R.drawable.sym_delete, "Delete ${folder.name}") { deleting = folder }
            }
        }
    }
    naming?.let { folder ->
        var name by remember { mutableStateOf(folder.name) }
        fun save() {
            if (name.isBlank()) return
            naming = null
            nav.run { Hub.saveFolder(folder.id.ifEmpty { null }, name.trim()) }
        }
        AlertDialog(
            { naming = null },
            confirmButton = { TextButton(::save, enabled = name.isNotBlank()) { Text("Save") } },
            dismissButton = { TextButton({ naming = null }) { Text("Cancel") } },
            title = { Text(if (folder.id.isEmpty()) "New folder" else "Rename folder") },
            text = { Entry(name, { name = it }, "Name", action = ImeAction.Done, onDone = ::save) },
        )
    }
    deleting?.let { folder -> Confirm("Delete ${folder.name}?", "Its items stay, in no folder.", "Delete", { deleting = null }) { nav.run { Hub.deleteFolder(folder.id) } } }
}
