package local.coffret.android

import android.app.Activity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.launch
import local.coffret.core.SecondFactorException

/** The page before the vault: a title, a line about it, and what to type. */
@Composable
private fun Page(title: String, text: String, content: @Composable () -> Unit) = Column(
    Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(32.dp),
    verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
) {
    Column(Modifier.widthIn(max = 480.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Sym(R.drawable.sym_encrypted, null, Modifier.size(64.dp), MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(24.dp))
        Text(title, style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(8.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        Spacer(Modifier.height(24.dp))
        content()
    }
}

@Composable
private fun Go(label: String, busy: Boolean, enabled: Boolean, onClick: () -> Unit) = Button(onClick, Modifier.fillMaxWidth().padding(top = 16.dp), enabled = enabled && !busy) {
    if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Text(label)
}

/** Logs in; [again] keeps the account and asks only for the password, after the server ended the session. */
@Composable
fun LoginPage(again: State? = null, onDone: () -> Unit = {}) {
    var server by remember { mutableStateOf(again?.server.orEmpty()) }
    var email by remember { mutableStateOf(again?.email.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var methods by remember { mutableStateOf<List<Int>?>(null) }
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        problem = null
        scope.launch {
            try {
                block()
            } catch (e: SecondFactorException) {
                methods = e.methods
            } catch (e: Exception) {
                problem = Hub.reason(e)
            }
            busy = false
        }
    }

    val known = methods?.let { m -> listOf(AUTHENTICATOR, EMAIL, YUBIKEY).firstOrNull { it in m } }
    fun login() = run {
        Hub.login(server, email, password, known.takeIf { methods != null }, code.trim().takeIf { methods != null })
        password = ""
        onDone()
    }

    if (methods == null) Page(if (again == null) "Coffret" else "Log in again", if (again == null) "Your Vaultwarden or Bitwarden vault" else "The server ended the session. Your vault is still here; the password is needed to sync it.") {
        if (again == null) {
            Entry(server, { server = it }, "Server address", keyboard = KeyboardType.Uri, enabled = !busy)
            Entry(email, { email = it }, "Email", Modifier.padding(top = 8.dp), keyboard = KeyboardType.Email, enabled = !busy)
        }
        Entry(password, { password = it }, "Master password", Modifier.padding(top = 8.dp), secret = true, action = ImeAction.Go, enabled = !busy, error = problem, onDone = ::login)
        Go("Log in", busy, server.isNotBlank() && email.isNotBlank() && password.isNotEmpty(), ::login)
        if (again != null) TextButton(onDone, Modifier.padding(top = 8.dp)) { Text("Not now") }
    } else Page("Second step", when (known) {
        AUTHENTICATOR -> "Type the code from your authenticator app."
        EMAIL -> "Type the code that the server sent to ${email.trim()}."
        YUBIKEY -> "Touch your YubiKey."
        else -> "This account asks for a second step that Coffret cannot do. An authenticator app, email or a YubiKey's code works."
    }) {
        if (known != null) {
            Entry(code, { code = it }, "Code", keyboard = if (known == YUBIKEY) KeyboardType.Password else KeyboardType.Number, action = ImeAction.Go, enabled = !busy, error = problem, onDone = ::login)
            Go("Continue", busy, code.isNotBlank(), ::login)
        }
        if (known == EMAIL) {
            fun send() = run { Hub.emailCode(server, email, password) }
            LaunchedEffect(Unit) { send() }
            TextButton(::send, Modifier.padding(top = 8.dp), enabled = !busy) { Text("Send it again") }
        }
        TextButton({ methods = null; code = ""; problem = null }, Modifier.padding(top = 8.dp)) { Text("Back") }
    }
}

private const val AUTHENTICATOR = 0
private const val EMAIL = 1
private const val YUBIKEY = 3

@Composable
fun UnlockPage(state: State) {
    val activity = LocalActivity.current as Activity
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        problem = null
        scope.launch {
            try {
                block()
            } catch (e: Exception) {
                problem = Hub.reason(e)
            }
            busy = false
        }
    }

    fun unlock() = run {
        if (!Hub.unlock(password)) problem = "Wrong master password"
        password = ""
    }

    fun finger() {
        val cipher = Hub.fingerprintCipher()
        if (cipher == null) {
            Hub.forgetFingerprint()
            problem = "The phone's fingerprints changed. Unlock with the password and turn it on again."
        } else Fingerprint.ask(activity, "Unlock Coffret", cipher) { open -> run { Hub.unlock(open) } }
    }
    // Every time the page comes to the front: leaving it has closed the question
    LifecycleResumeEffect(Unit) {
        // The vault may have been opened elsewhere while this page was away and not yet redrawn
        if (state.fingerprint && Hub.state.value.phase != Phase.Open) finger()
        onPauseOrDispose { }
    }

    Page("Locked", state.email) {
        Entry(password, { password = it; problem = null }, "Master password", secret = true, action = ImeAction.Go, enabled = !busy, error = problem, onDone = ::unlock)
        Go("Unlock", busy, password.isNotEmpty(), ::unlock)
        if (state.fingerprint) OutlinedButton(::finger, Modifier.fillMaxWidth().padding(top = 8.dp), enabled = !busy) {
            Sym(R.drawable.sym_fingerprint, null, Modifier.padding(end = 8.dp).size(20.dp))
            Text("Use the fingerprint")
        }
    }
}
