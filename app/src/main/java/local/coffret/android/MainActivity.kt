package local.coffret.android

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import local.coffret.core.Draft
import local.coffret.core.Item
import local.coffret.core.Kind
import local.escale.theme.EscaleTheme

class MainActivity : ComponentActivity() {
    /** What another app asked for, kept until the vault is open. */
    private val asked = mutableStateOf<Screen?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        keepPrivate()
        Hub.init(this)
        if (savedInstanceState == null) read(intent)
        setContent { EscaleTheme { Root(asked) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        read(intent)
    }

    private fun read(intent: Intent) {
        when (intent.action) {
            ACTION_OPEN -> asked.value = intent.getStringExtra("id")?.let { Screen.Show(it) }
            ACTION_SAVE -> FillService.pendingSave?.let { asked.value = Screen.Edit(it, null) }
        }
    }

    override fun onStart() {
        super.onStart()
        Hub.lockIfIdle()
        Hub.syncIfOld()
    }

    override fun onStop() {
        super.onStop()
        Hub.left()
    }

    override fun onUserInteraction() = Hub.touch()

    companion object {
        /** Opens the item in the extra `id`. */
        const val ACTION_OPEN = "local.coffret.action.OPEN"
        const val ACTION_SAVE = "local.coffret.action.SAVE"
    }
}

/**
 * Keeps the phone's autofill service from learning the master password, and allows no screenshots, nor a preview
 * in the list of recent apps. The debug build has only made-up vaults to show.
 */
fun ComponentActivity.keepPrivate() {
    window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
    if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
}

sealed interface Screen {
    data class Show(val id: String) : Screen

    /** Edits [item], or adds [draft] as a new one. */
    class Edit(val draft: Draft, val item: Item?) : Screen
    data object Settings : Screen
    data object Folders : Screen
    data object Login : Screen
}

/** Where the screens go, and how they tell what happened. */
class Nav(private val scope: CoroutineScope, val snack: SnackbarHostState) {
    val stack = mutableStateListOf<Screen>()

    fun go(screen: Screen) {
        stack += screen
    }

    fun back() {
        stack.removeLastOrNull()
    }

    fun say(text: String) {
        scope.launch {
            snack.currentSnackbarData?.dismiss()
            snack.showSnackbar(text)
        }
    }

    /** Runs a change and tells when it failed. */
    fun run(done: String? = null, block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
                done?.let(::say)
            } catch (e: Exception) {
                say(Hub.reason(e))
            }
        }
    }
}

val LocalNav = staticCompositionLocalOf<Nav> { error("No navigation") }

@Composable
private fun Root(asked: MutableState<Screen?>) {
    val state by Hub.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val nav = remember { Nav(scope, SnackbarHostState()) }
    val filter = remember { mutableStateOf<Filter>(Filter.All) }
    val query = remember { mutableStateOf("") }

    // Behind the lock nothing of the vault may wait: no open item, no search
    LaunchedEffect(state.phase) {
        if (state.phase != Phase.Open) {
            nav.stack.clear()
            filter.value = Filter.All
            query.value = ""
        }
    }
    LaunchedEffect(state.phase, asked.value) {
        val screen = asked.value ?: return@LaunchedEffect
        val vault = state.vault ?: return@LaunchedEffect
        asked.value = null
        nav.stack.clear()
        nav.go(if (screen is Screen.Edit) overKnown(vault, screen.draft).also { FillService.pendingSave = null } else screen)
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        CompositionLocalProvider(LocalNav provides nav) {
            val vault = state.vault
            when {
                state.phase == Phase.LoggedOut -> LoginPage()
                vault == null -> UnlockPage(state)
                else -> {
                    // The list stays underneath, where it was scrolled to
                    ListScreen(state, vault, filter, query)
                    val top = nav.stack.lastOrNull()
                    if (top != null) Box(Modifier.fillMaxSize()) {
                        BackHandler { nav.back() }
                        when (top) {
                            is Screen.Show -> ItemScreen(vault, top.id)
                            is Screen.Edit -> EditScreen(vault, top)
                            Screen.Settings -> SettingsScreen(state)
                            Screen.Folders -> FoldersScreen(vault)
                            Screen.Login -> Surface(Modifier.fillMaxSize()) { LoginPage(state, nav::back) }
                        }
                    }
                }
            }
        }
    }
}

/** A login typed elsewhere changes the one already saved for that site and user, when there is one. */
private fun overKnown(vault: local.coffret.core.Vault, draft: Draft): Screen.Edit {
    val target = draft.addresses.first().uri
    val known = vault.items.find { i -> i.kind == Kind.Login && i.editable && !i.deleted && i.user == draft.values["username"] && i.addresses.any { Hub.sites.matches(it.uri, it.match, target) } }
        ?: return Screen.Edit(draft, null)
    return Screen.Edit(vault.draft(known).let { it.copy(values = it.values + ("password" to draft.values.getValue("password"))) }, known)
}
